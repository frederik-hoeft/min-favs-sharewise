#!/usr/bin/env bash
# Idempotent host bootstrap, run with sudo from the tooling checkout.
#   os:  OS packages and security updates; no accounts, SSH, firewall or network changes.
#   app: GitLab credential, host configuration, assets, volumes and signing keys.
# Every step verifies existing state instead of replacing it.
set -euo pipefail

usage() {
    cat >&2 <<'EOF'
Usage: bootstrap-host.sh os
       bootstrap-host.sh app --installation <production|rehearsal> --public-host <host>
                             --bind-address <ipv4> [--http-port <port>] [--https-port <port>]
                             [--replace-token]
EOF
    exit 2
}

deploy_dir="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
source "$deploy_dir/host/lib-host.sh"
source "$deploy_dir/scripts/lib-hostname.sh"

os_release_file="${SHAREWISE_OS_RELEASE_FILE:-/etc/os-release}"
apt_conf_dir="${SHAREWISE_APT_CONF_DIR:-/etc/apt/apt.conf.d}"

run_os_stage() {
    require_root
    [[ -f "$os_release_file" ]] && grep -qx 'ID=ubuntu' "$os_release_file" ||
        fail 'the os stage supports Ubuntu hosts only'
    local missing=() tool
    for tool in git curl openssl python3; do
        command -v "$tool" >/dev/null || missing+=("$tool")
    done
    command -v unattended-upgrade >/dev/null || missing+=(unattended-upgrades)
    # Current package lists also let unattended-upgrade see pending security updates.
    apt-get update
    if (( ${#missing[@]} > 0 )); then
        DEBIAN_FRONTEND=noninteractive apt-get install -y --no-install-recommends "${missing[@]}"
    fi
    local periodic="$apt_conf_dir/20auto-upgrades"
    local wanted=$'APT::Periodic::Update-Package-Lists "1";\nAPT::Periodic::Unattended-Upgrade "1";'
    if [[ ! -f "$periodic" || "$(<"$periodic")" != "$wanted" ]]; then
        printf '%s\n' "$wanted" > "$periodic"
        printf 'Enabled unattended upgrades in %s.\n' "$periodic"
    fi
    # Applies pending updates from the security origins configured by Ubuntu.
    unattended-upgrade
    printf 'OS stage complete.\n'
}

valid_ipv4() {
    local IFS=. part
    local -a parts
    [[ "$1" =~ ^[0-9]{1,3}(\.[0-9]{1,3}){3}$ ]] || return 1
    read -ra parts <<< "$1"
    for part in "${parts[@]}"; do
        [[ "$part" == 0 || "$part" != 0* ]] && (( part <= 255 )) || return 1
    done
}

valid_port() {
    [[ "$1" =~ ^[1-9][0-9]{0,4}$ ]] && (( $1 <= 65535 ))
}

render_configuration() {
    local project origin
    case "$installation" in
        production) project=sharewise ;;
        rehearsal) project=sharewise-rehearsal ;;
    esac
    origin="https://$public_host"
    [[ "$https_port" == 443 ]] || origin+=":$https_port"
    sed -e "s/@PROJECT_NAME@/$project/" -e "s/@PUBLIC_HOST@/$public_host/" \
        -e "s/@BIND_ADDRESS@/$bind_address/" -e "s/@HTTP_PORT@/$http_port/" \
        -e "s/@HTTPS_PORT@/$https_port/" -e "s/@INSTALLATION@/$installation/" \
        -e "s|@ORIGIN@|$origin|" "$deploy_dir/host/production.env.template"
}

# Prints the keys whose settings differ between two environment files. Plain awk,
# because diff's output format differs between GNU and BusyBox.
changed_keys() {
    awk -F= '
        /^#/ || !NF { next }
        FILENAME == ARGV[1] { old[$1] = $0; next }
        { new[$1] = $0 }
        END {
            for (key in old) if (!(key in new) || old[key] != new[key]) print key
            for (key in new) if (!(key in old)) print key
        }' "$1" "$2" | sort
}

# A changed hostname, project or key ID would strand the certificate, issuers or volumes.
install_configuration() {
    local rendered key
    rendered="$(mktemp "$host_root/config/.production.env.XXXXXX")"
    render_configuration > "$rendered"
    if [[ ! -e "$config_file" && ! -L "$config_file" ]]; then
        chmod 0600 "$rendered"
        mv "$rendered" "$config_file"
        printf 'Wrote host configuration %s.\n' "$config_file"
        return
    fi
    if [[ -f "$config_file" && ! -L "$config_file" ]] && cmp -s "$rendered" "$config_file"; then
        rm -f "$rendered"
        printf 'Keeping identical host configuration.\n'
        return
    fi
    if [[ -f "$config_file" && ! -L "$config_file" ]]; then
        printf 'Error: the existing host configuration %s differs in:\n' "$config_file" >&2
        changed_keys "$config_file" "$rendered" | sed 's/^/  /' >&2
    else
        printf 'Error: the existing host configuration %s is not a regular file.\n' "$config_file" >&2
    fi
    rm -f "$rendered"
    fail 'refusing to change it; changing these values needs a manual migration (deploy/host/README.md)'
}

install_token() {
    local token
    if [[ -e "$token_file" && "$replace_token" == false ]]; then
        read_stored_token
        verify_token "$stored_token"
        printf 'Verified the stored GitLab token.\n'
        return
    fi
    printf 'GitLab project access token (input hidden): ' >&2
    IFS= read -rs token || { printf '\n' >&2; fail 'no token entered'; }
    printf '\n' >&2
    valid_token "$token" || fail 'the token is empty or contains unexpected characters'
    verify_token "$token"
    local stored
    stored="$(umask 077 && mktemp "$host_root/credentials/.gitlab-token.XXXXXX")"
    printf '%s' "$token" > "$stored"
    chmod 0600 "$stored"
    mv -f "$stored" "$token_file"
    printf 'Verified and stored the GitLab token.\n'
}

# Keys are generated only before the first successful provisioning. Afterwards a
# lost key volume fails closed instead of silently creating a new identity (D9).
provision_keys() {
    local marker="$state_dir/keys-provisioned" authority
    if [[ ! -e "$marker" ]]; then
        SHAREWISE_CREDENTIAL_CA_MODE=generate-if-absent \
            "$deploy_dir/scripts/credential-ca.sh" init
        for authority in iam groups; do
            SHAREWISE_IAM_KEY_MODE=generate-if-absent SHAREWISE_GROUPS_KEY_MODE=generate-if-absent \
                "$deploy_dir/scripts/jwt-keys.sh" "$authority" init
        done
    fi
    if ! SHAREWISE_CREDENTIAL_CA_MODE=require-existing \
            "$deploy_dir/scripts/credential-ca.sh" init; then
        printf 'Existing installation is missing the retained Credential Signing CA.\n' >&2
        printf 'Explicit cutover: SHAREWISE_CREDENTIAL_CA_MODE=generate-if-absent %s/scripts/credential-ca.sh init\n' "$deploy_dir" >&2
        printf 'then SHAREWISE_IAM_KEY_MODE=reissue %s/scripts/jwt-keys.sh iam init\n' "$deploy_dir" >&2
        printf 'and SHAREWISE_GROUPS_KEY_MODE=reissue %s/scripts/jwt-keys.sh groups init.\n' "$deploy_dir" >&2
        return 1
    fi
    for authority in iam groups; do
        SHAREWISE_IAM_KEY_MODE=require-existing SHAREWISE_GROUPS_KEY_MODE=require-existing \
            "$deploy_dir/scripts/jwt-keys.sh" "$authority" init
    done
    if [[ ! -e "$marker" ]]; then
        date -u '+%Y-%m-%dT%H:%M:%SZ' > "$marker"
        printf 'Provisioned the Credential Signing CA and both signing leaves.\n'
    else
        printf 'Verified the Credential Signing CA and both signing leaves.\n'
    fi
}

run_app_stage() {
    require_root
    ensure_layout
    acquire_lock
    require_tools docker curl getent openssl python3 tar flock
    check_docker
    check_gitlab_access
    install_token
    install_configuration
    "$deploy_dir/scripts/generate-assets.sh" "$asset_dir" "$public_host" --context host

    export SHAREWISE_ENV_FILE="$config_file"
    (
        source "$deploy_dir/scripts/lib-compose.sh"
        "${compose[@]}" config -q
        "${compose[@]}" build iam-key-init groups-key-init
    )
    SHAREWISE_LOCAL_INPUT_DIR="$asset_dir" "$deploy_dir/scripts/import-assets.sh"
    provision_keys

    local fingerprint hosts_address="$bind_address"
    [[ "$bind_address" != 0.0.0.0 ]] || hosts_address=127.0.0.1
    fingerprint="$(openssl x509 -in "$asset_dir/tls/fullchain.pem" -noout -fingerprint -sha256)"
    printf '\nApplication stage complete.\n'
    printf 'TLS certificate SHA-256 fingerprint: %s\n' "${fingerprint#*=}"
    printf 'Team members add this hosts-file line: %s %s\n' "$hosts_address" "$public_host"
    printf 'Next: sudo %s/scripts/deploy.sh deploy <version>\n' "$deploy_dir"
}

[[ $# -ge 1 ]] || usage
stage="$1"
shift
case "$stage" in
    os)
        [[ $# -eq 0 ]] || usage
        run_os_stage
        ;;
    app)
        installation="" public_host="" bind_address="" http_port=80 https_port=443 replace_token=false
        while [[ $# -gt 0 ]]; do
            case "$1" in
                --installation) [[ $# -ge 2 ]] || usage; installation="$2"; shift 2 ;;
                --public-host) [[ $# -ge 2 ]] || usage; public_host="$2"; shift 2 ;;
                --bind-address) [[ $# -ge 2 ]] || usage; bind_address="$2"; shift 2 ;;
                --http-port) [[ $# -ge 2 ]] || usage; http_port="$2"; shift 2 ;;
                --https-port) [[ $# -ge 2 ]] || usage; https_port="$2"; shift 2 ;;
                --replace-token) replace_token=true; shift ;;
                *) usage ;;
            esac
        done
        [[ "$installation" == production || "$installation" == rehearsal ]] ||
            fail '--installation must be production or rehearsal'
        valid_public_host "$public_host" || fail "invalid --public-host: $public_host"
        valid_ipv4 "$bind_address" || fail "invalid --bind-address: $bind_address"
        valid_port "$http_port" || fail "invalid --http-port: $http_port"
        valid_port "$https_port" || fail "invalid --https-port: $https_port"
        [[ "$http_port" != "$https_port" ]] || fail 'the HTTP and HTTPS ports must differ'
        run_app_stage
        ;;
    *)
        usage
        ;;
esac

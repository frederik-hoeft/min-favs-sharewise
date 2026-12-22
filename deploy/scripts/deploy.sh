#!/usr/bin/env bash
# Deploy, roll back and back up ShareWise releases on a host prepared by
# deploy/host/bootstrap-host.sh. Run with sudo from the tooling checkout.
#
# A deployment first prepares everything without touching the running stack:
# descriptor, release export, Compose check, image pull, auxiliary builds and
# backup. Only then does it switch, verify with the smoke check, and fall back to
# the previous release if the check fails.
set -euo pipefail

usage() {
    cat >&2 <<'EOF'
Usage: deploy.sh deploy <version> [--preview] [--operator <name>]
       deploy.sh rollback [--operator <name>]
       deploy.sh status
       deploy.sh backup [--operator <name>]
       deploy.sh verify-backup <file>
EOF
    exit 2
}

deploy_dir="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
source "$deploy_dir/host/lib-host.sh"

descriptor_tool="$deploy_dir/scripts/release-descriptor.py"
releases_dir="$host_root/releases"
backups_dir="$host_root/backups"
repo_dir="$host_root/repo.git"
log_file="$state_dir/deployments.log"
keep_backups=5
smoke_timeout=300
postgres_image=postgres:18-trixie

note() {
    printf '==> %s\n' "$*"
}

# --- Release directories and links ---------------------------------------

link_version() {
    local link="$host_root/$1"
    [[ -L "$link" ]] || return 0
    basename "$(readlink "$link")"
}

set_link() {
    local name="$1" version="$2"
    ln -sfn "releases/$version" "$host_root/.$name.new"
    python3 -c 'import os, sys; os.replace(sys.argv[1], sys.argv[2])' \
        "$host_root/.$name.new" "$host_root/$name"
}

release_compose() {
    local version="$1"
    shift
    (cd "$releases_dir/$version/deploy" && docker compose "$@")
}

descriptor_field() {
    python3 "$descriptor_tool" get --file "$releases_dir/$1/release.json" "$2"
}

# The generated .env joins the host configuration with the release's digests,
# so manual Compose commands in a release directory run the same images.
write_release_env() {
    local version="$1" env_file="$releases_dir/$1/deploy/.env"
    {
        cat "$config_file"
        printf 'SHAREWISE_BACKEND_IMAGE=%s\n' "$(descriptor_field "$version" backend)"
        printf 'SHAREWISE_FRONTEND_IMAGE=%s\n' "$(descriptor_field "$version" frontend)"
    } > "$env_file.new"
    chmod 0600 "$env_file.new"
    mv -f "$env_file.new" "$env_file"
    release_compose "$version" config --format json |
        python3 "$descriptor_tool" check-compose --file "$releases_dir/$version/release.json" --env-file "$env_file"
}

fetch_release() {
    local version="$1" descriptor="$2" commit partial target="$releases_dir/$1"
    if [[ -e "$target/.complete" ]]; then
        cmp -s "$descriptor" "$target/release.json" ||
            fail "$target holds a different descriptor than GitLab for $version; move it aside and retry"
        note "Reusing the exported release $version"
        return
    fi
    commit="$(python3 "$descriptor_tool" get --file "$descriptor" commit)"
    [[ -d "$repo_dir" ]] || git init --quiet --bare "$repo_dir"
    note "Fetching commit $commit"
    # The helper reads the token file itself; only its path appears in arguments.
    GIT_TERMINAL_PROMPT=0 git -C "$repo_dir" \
        -c credential.helper= \
        -c "credential.helper=!f() { test \"\$1\" = get || exit 0; echo username=$registry_username; printf 'password='; cat '$token_file'; echo; }; f" \
        fetch --quiet --depth 1 "$gitlab_url/min-favs/sharewise.git" "$commit" ||
        fail "cannot fetch commit $commit from GitLab; check the token's read_repository scope"
    git -C "$repo_dir" cat-file -e "$commit^{commit}" || fail "commit $commit is missing after the fetch"
    partial="$releases_dir/.$version.partial"
    rm -rf "$partial"
    mkdir -p "$partial"
    git -C "$repo_dir" archive "$commit" deploy | tar -x -C "$partial"
    [[ -f "$partial/deploy/compose.yaml" ]] || fail "release $version contains no deploy/compose.yaml"
    install -m 0644 "$descriptor" "$partial/release.json"
    touch "$partial/.complete"
    rm -rf "$target"
    mv "$partial" "$target"
}

# --- Images ---------------------------------------------------------------

pull_images() {
    local version="$1" role ref labels expected
    read_stored_token
    if ! registry_login "$stored_token"; then
        registry_logout
        fail "the registry $registry_host rejected the token; it needs the read_registry scope"
    fi
    for role in backend frontend; do
        ref="$(descriptor_field "$version" "$role")"
        note "Pulling $role $ref"
        if ! docker pull --quiet "$ref" >/dev/null; then
            registry_logout
            fail "cannot pull the $role image $ref"
        fi
    done
    registry_logout
    expected="$version $(descriptor_field "$version" commit)"
    for role in backend frontend; do
        ref="$(descriptor_field "$version" "$role")"
        labels="$(docker image inspect --format \
            '{{index .Config.Labels "org.opencontainers.image.version"}} {{index .Config.Labels "org.opencontainers.image.revision"}}' "$ref")"
        [[ "$labels" == "$expected" ]] || fail "the $role image labels ($labels) do not match the release ($expected)"
    done
}

images_present() {
    local version="$1" role
    for role in backend frontend; do
        docker image inspect "$(descriptor_field "$version" "$role")" >/dev/null 2>&1 || return 1
    done
}

# --- Backups ----------------------------------------------------------------

postgres_running() {
    [[ -n "$1" ]] && release_compose "$1" ps --status running --services 2>/dev/null | grep -qx postgres
}

# Usage: backup_database <running version> <label>
backup_database() {
    local version="$1" label="$2" stamp target partial
    stamp="$(date -u '+%Y%m%dT%H%M%SZ')"
    target="$backups_dir/$stamp-$version-$label.dump"
    partial="$backups_dir/.$stamp.partial"
    note "Backing up the database of $version"
    if ! release_compose "$version" exec -T postgres pg_dump -U postgres -d sharewise -Fc > "$partial" ||
       ! release_compose "$version" exec -T postgres pg_restore --list < "$partial" >/dev/null; then
        rm -f "$partial"
        fail 'the database backup failed; nothing was changed'
    fi
    chmod 0600 "$partial"
    mv "$partial" "$target"
    note "Backup written to $target"
    local -a backups
    mapfile -t backups < <(find "$backups_dir" -maxdepth 1 -name '*.dump' -type f | sort)
    if (( ${#backups[@]} > keep_backups )); then
        rm -f -- "${backups[@]:0:${#backups[@]}-keep_backups}"
    fi
}

# A switch may run migrations, so the running release's data is always backed up
# first. A current release whose database is not running fails closed.
backup_before_switch() {
    local current="$1" label="$2"
    [[ -n "$current" ]] || return 0
    [[ -e "$releases_dir/$current/.complete" ]] ||
        fail "the current release directory $releases_dir/$current is missing; restore it before switching"
    postgres_running "$current" ||
        fail "the database of $current is not running, so it cannot be backed up; start it with 'docker compose up -d' in $host_root/current/deploy"
    backup_database "$current" "$label"
}

# --- Switching and the smoke check -------------------------------------------

# HTTPS through Nginx with the configured hostname, so SNI and Host match the
# public origin; the request runs in the backend container on the edge network.
smoke_check() {
    local version="$1" host port health status
    host="$(sed -n 's/^SHAREWISE_PUBLIC_HOST=//p' "$config_file")"
    port="$(sed -n 's/^SHAREWISE_HTTPS_PORT=//p' "$config_file")"
    health="$(release_compose "$version" exec -T backend curl --silent --show-error --fail --insecure \
        --max-time 10 --connect-to "$host:$port:frontend:443" "https://$host:$port/api/system/v1/health" 2>&1)" || {
        printf 'Smoke check: the health endpoint failed: %s\n' "$health" >&2
        return 1
    }
    [[ "$health" == *'"status":"UP"'* ]] || {
        printf 'Smoke check: unexpected health response: %s\n' "$health" >&2
        return 1
    }
    status="$(release_compose "$version" exec -T backend curl --silent --output /dev/null --insecure \
        --write-out '%{http_code}' --max-time 10 --connect-to "$host:$port:frontend:443" "https://$host:$port/" 2>&1)" || true
    [[ "$status" == 200 ]] || {
        printf 'Smoke check: the front page returned %s\n' "$status" >&2
        return 1
    }
}

start_release() {
    local version="$1"
    note "Starting $version"
    release_compose "$version" up -d --no-build --remove-orphans --wait --wait-timeout "$smoke_timeout" &&
        smoke_check "$version"
}

# PKIX cutover replaces /run/iam/public/active.pem with ca.pem on the shared
# volumes. A previous release that still names active.pem cannot start on those
# volumes; automatic rollback would fail closed after deleting the old public key.
incompatible_pkix_rollback() {
    local target="$1" fallback="$2" compose="$releases_dir/$fallback/deploy/compose.yaml"
    [[ -n "$fallback" && -f "$compose" ]] || return 1
    grep -q '/run/iam/public/active.pem' "$compose" || return 1
    release_compose "$target" exec -T backend test -s /run/iam/public/ca.pem >/dev/null 2>&1
}

show_failure() {
    local version="$1"
    printf '\n--- Services of %s ---\n' "$version" >&2
    release_compose "$version" ps -a >&2 || true
    printf '\n--- Last log lines ---\n' >&2
    release_compose "$version" logs --no-color --tail 100 >&2 || true
}

# --- Logging -------------------------------------------------------------------

log_entry() {
    local action="$1" version="$2" previous="$3" result="$4" backend="-" frontend="-"
    if [[ -n "$version" && -f "$releases_dir/$version/release.json" ]]; then
        backend="$(descriptor_field "$version" backend)"
        frontend="$(descriptor_field "$version" frontend)"
    fi
    printf '%s\t%s\t%s\t%s\t%s\t%s\t%s\t%s\n' "$(date -u '+%Y-%m-%dT%H:%M:%SZ')" "$operator" "$action" \
        "${version:--}" "${backend#*@}" "${frontend#*@}" "${previous:--}" "$result" >> "$log_file"
}

# The shared student account cannot identify the person (D11).
read_operator() {
    if [[ -z "$operator" ]]; then
        printf 'Operator name for the deployment log: ' >&2
        IFS= read -r operator || true
    fi
    [[ "$operator" =~ ^[A-Za-z][A-Za-z0-9\ ._-]{0,63}$ ]] ||
        fail 'give an operator name of letters, digits, spaces, dots, hyphens or underscores (--operator)'
}

preflight() {
    require_root
    ensure_layout
    acquire_lock
    require_tools docker curl git getent python3 tar flock openssl
    [[ -f "$config_file" ]] || fail "missing $config_file; run the bootstrap application stage first"
    [[ -e "$state_dir/keys-provisioned" ]] || fail 'the signing keys are not provisioned; run the bootstrap application stage first'
    check_docker
}

warn_certificate_expiry() {
    openssl x509 -in "$asset_dir/tls/fullchain.pem" -checkend $((30 * 86400)) -noout >/dev/null 2>&1 ||
        printf 'Warning: the TLS certificate expires within 30 days (%s).\n' "$asset_dir/tls/fullchain.pem" >&2
}

# --- Commands ------------------------------------------------------------------

# Usage: switch_to <target> <fallback or empty> <action>
# Starts the target; on failure shows diagnostics and restarts the fallback.
switch_to() {
    local target="$1" fallback="$2" action="$3"
    if start_release "$target"; then
        return 0
    fi
    show_failure "$target"
    log_entry "$action" "$target" "$fallback" failed
    if [[ -z "$fallback" ]]; then
        printf '\nError: %s failed and there is no previous release to return to.\n' "$target" >&2
        exit 1
    fi
    if incompatible_pkix_rollback "$target" "$fallback"; then
        printf '\nError: %s failed after the PKIX signing-volume cutover. %s still expects /run/iam/public/active.pem, so automatic rollback is not possible. Restore the last backup or re-provision keys (deploy/host/README.md).\n' \
            "$target" "$fallback" >&2
        log_entry "automatic-rollback" "$fallback" "$target" skipped
        exit 1
    fi
    printf '\n==> %s failed; returning to %s\n' "$target" "$fallback" >&2
    write_release_env "$fallback"
    if start_release "$fallback"; then
        log_entry "automatic-rollback" "$fallback" "$target" succeeded
        printf 'Error: %s failed; %s is running again.\n' "$target" "$fallback" >&2
    else
        show_failure "$fallback"
        log_entry "automatic-rollback" "$fallback" "$target" failed
        printf 'Error: %s failed, and so did the return to %s. If a database migration ran, restore the last backup (deploy/host/README.md).\n' \
            "$target" "$fallback" >&2
    fi
    exit 1
}

prune_releases() {
    local current previous dir version role
    current="$(link_version current)"
    previous="$(link_version previous)"
    for dir in "$releases_dir"/*/; do
        [[ -d "$dir" ]] || continue
        version="$(basename "$dir")"
        [[ "$version" == "$current" || "$version" == "$previous" ]] && continue
        if [[ -f "$dir/release.json" ]]; then
            for role in backend frontend; do
                docker image rm "$(descriptor_field "$version" "$role")" >/dev/null 2>&1 || true
            done
        fi
        rm -rf -- "$dir"
    done
    docker image prune --force >/dev/null 2>&1 || true
}

command_deploy() {
    local version="$1" preview="$2" current previous descriptor
    local -a preview_flag=()
    [[ "$preview" == true ]] && preview_flag=(--preview)
    preflight
    read_operator
    check_gitlab_access
    warn_certificate_expiry
    read_stored_token

    descriptor="$state_dir/.release-$version.json"
    note "Resolving release $version"
    python3 "$descriptor_tool" resolve --version "$version" "${preview_flag[@]}" \
        --token-file "$token_file" --output "$descriptor"
    current="$(link_version current)"

    if [[ "$version" == "$current" ]]; then
        rm -f "$descriptor"
        if smoke_check "$current"; then
            log_entry deploy "$version" "$current" no-op
            note "$version is already running and healthy; nothing to do"
            return
        fi
        note "$version is current but unhealthy; starting it again"
        write_release_env "$current"
        if start_release "$current"; then
            log_entry repair "$version" "$current" succeeded
            return
        fi
        show_failure "$current"
        log_entry repair "$version" "$current" failed
        fail "$version does not become healthy; inspect the logs above or roll back"
    fi

    # Part 1: nothing that is running changes.
    fetch_release "$version" "$descriptor"
    rm -f "$descriptor"
    write_release_env "$version"
    pull_images "$version"
    note "Building the auxiliary images of $version"
    release_compose "$version" build postgres iam-key-init groups-key-init
    backup_before_switch "$current" "before-$version"

    # Part 2: switch, verify, and fall back on failure.
    switch_to "$version" "$current" deploy
    if [[ -n "$current" ]]; then
        set_link previous "$current"
    fi
    set_link current "$version"
    log_entry deploy "$version" "$current" succeeded
    prune_releases
    note "$version is running and passed the smoke check"
}

command_rollback() {
    local current previous
    preflight
    read_operator
    current="$(link_version current)"
    previous="$(link_version previous)"
    [[ -n "$previous" && -e "$releases_dir/$previous/.complete" ]] || fail 'there is no previous release to roll back to'
    if ! images_present "$previous"; then
        check_gitlab_access
        pull_images "$previous"
    fi
    write_release_env "$previous"
    backup_before_switch "$current" "before-rollback-$previous"
    printf 'Note: Flyway migrations are forward-only. If %s cannot run on the newer schema, the smoke check fails and %s starts again.\n' \
        "$previous" "$current"
    switch_to "$previous" "$current" rollback
    set_link previous "$current"
    set_link current "$previous"
    log_entry rollback "$previous" "$current" succeeded
    note "$previous is running and passed the smoke check"
}

command_status() {
    local current previous
    require_root
    current="$(link_version current)"
    previous="$(link_version previous)"
    printf 'Current release:  %s\nPrevious release: %s\n' "${current:-none}" "${previous:-none}"
    if [[ -n "$current" ]]; then
        printf '\n'
        release_compose "$current" ps
    fi
    if [[ -f "$log_file" ]]; then
        printf '\nRecent deployments:\n'
        tail -n 5 "$log_file"
    fi
}

command_backup() {
    local current
    preflight
    read_operator
    current="$(link_version current)"
    postgres_running "$current" || fail 'no running release with a database to back up'
    backup_database "$current" manual
    log_entry backup "$current" "" succeeded
}

# Restores into a disposable PostgreSQL without network and checks Flyway's
# history; the live database is never touched (D-04).
command_verify_backup() {
    local file="$1" password count
    require_root
    [[ -f "$file" && ! -L "$file" ]] || fail "no backup file $file"
    # Global, because the EXIT trap runs after this function has returned.
    restore_container="sharewise-restore-check-$$"
    local name="$restore_container"
    password="$(openssl rand -hex 16)"
    # --volumes: the restored copy lives in the image's anonymous data volume, which a forced
    # removal would otherwise leave behind under the Docker root.
    trap 'docker rm --force --volumes "$restore_container" >/dev/null 2>&1 || true' EXIT
    note "Restoring $file into the disposable container $name"
    printf 'POSTGRES_PASSWORD=%s\n' "$password" |
        docker run --detach --rm --name "$name" --network none --env-file /dev/stdin "$postgres_image" >/dev/null
    local attempt
    for attempt in $(seq 1 60); do
        docker exec "$name" pg_isready -U postgres >/dev/null 2>&1 && break
        sleep 1
    done
    docker exec "$name" pg_isready -U postgres >/dev/null 2>&1 || fail 'the disposable PostgreSQL did not start'
    docker exec -i "$name" pg_restore -U postgres --create --no-owner --no-acl --exit-on-error -d postgres < "$file" ||
        fail 'the backup does not restore'
    count="$(docker exec "$name" psql -U postgres -d sharewise -tAc 'SELECT count(*) FROM flyway.flyway_schema_history')" ||
        fail 'the restored database has no Flyway history'
    [[ "$count" =~ ^[1-9][0-9]*$ ]] || fail 'the restored Flyway history is empty'
    note "The backup restores; Flyway history holds $count migrations"
}

[[ $# -ge 1 ]] || usage
command="$1"
shift
operator=""
case "$command" in
    deploy)
        [[ $# -ge 1 ]] || usage
        version="$1"
        shift
        preview=false
        while [[ $# -gt 0 ]]; do
            case "$1" in
                --preview) preview=true; shift ;;
                --operator) [[ $# -ge 2 ]] || usage; operator="$2"; shift 2 ;;
                *) usage ;;
            esac
        done
        # Only safe characters reach paths; the descriptor tool checks the full syntax.
        [[ "$version" =~ ^[0-9]+\.[0-9]+\.[1-9][0-9]*(-[a-z0-9-]+)?$ ]] || fail "invalid release version: $version"
        command_deploy "$version" "$preview"
        ;;
    rollback|backup)
        while [[ $# -gt 0 ]]; do
            case "$1" in
                --operator) [[ $# -ge 2 ]] || usage; operator="$2"; shift 2 ;;
                *) usage ;;
            esac
        done
        "command_$command"
        ;;
    status)
        [[ $# -eq 0 ]] || usage
        command_status
        ;;
    verify-backup)
        [[ $# -eq 1 ]] || usage
        command_verify_backup "$1"
        ;;
    *)
        usage
        ;;
esac

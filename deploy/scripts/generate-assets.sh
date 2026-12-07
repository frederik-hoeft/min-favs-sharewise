#!/usr/bin/env bash
# Generate the database credentials and the self-signed TLS certificate that
# import-assets.sh streams into Docker volumes. Existing files are preserved;
# partial or mismatching material is refused instead of silently replaced.
set -euo pipefail

usage() {
    printf 'Usage: generate-assets.sh <asset-dir> <public-host> [--context local|host]\n' >&2
    exit 2
}
[[ $# -eq 2 || $# -eq 4 ]] || usage
asset_dir="$1"
host="$2"
context=local
if [[ $# -eq 4 ]]; then
    [[ "$3" == --context && ( "$4" == local || "$4" == host ) ]] || usage
    context="$4"
fi

source "$(dirname "${BASH_SOURCE[0]}")/lib-hostname.sh"
valid_public_host "$host" || { echo "Invalid public hostname: $host" >&2; exit 1; }
command -v openssl >/dev/null || { echo 'Missing required tool: openssl' >&2; exit 1; }

# Recovery differs: the local stack is disposable, whereas a host's assets are
# the only copy of credentials that its Docker volumes already hold.
if [[ "$context" == local ]]; then
    partial_secrets='Partial local password fixture; restore the missing secrets or use cleanup.sh local to reset the entire disposable stack.'
    partial_tls='Partial local TLS fixture; restore both files or run cleanup.sh tls to replace only the certificate.'
    wrong_host="TLS certificate does not cover SHAREWISE_PUBLIC_HOST=$host. Run deploy/scripts/cleanup.sh tls, then bootstrap again."
    expired='TLS certificate has expired; use cleanup.sh tls to regenerate it without resetting the database.'
    generated_secrets='Generated local database credentials.'
    kept_secrets='Preserving existing local database credentials.'
    generated_tls='Generated 365-day local self-signed TLS certificate.'
    kept_tls='Preserving existing local certificate.'
else
    partial_secrets="Partial database credentials in $asset_dir/secrets; copy them back from the Docker volumes (deploy/host/README.md). New credentials would not match the existing volumes."
    partial_tls="Partial TLS material in $asset_dir/tls; copy it back from the Docker volume (deploy/host/README.md)."
    wrong_host="TLS certificate in $asset_dir/tls does not cover $host; the configured hostname has changed. Replacing a host certificate is a manual procedure (deploy/host/README.md)."
    expired="TLS certificate in $asset_dir/tls has expired. Replacing a host certificate is a manual procedure (deploy/host/README.md)."
    generated_secrets='Generated database credentials.'
    kept_secrets='Preserving existing database credentials.'
    generated_tls="Generated 365-day self-signed TLS certificate for $host."
    kept_tls='Preserving existing TLS certificate.'
fi

secrets="$asset_dir/secrets"
tls="$asset_dir/tls"
umask 077
mkdir -p "$secrets" "$tls"
chmod 0700 "$asset_dir" "$secrets" "$tls"

names=(postgres_admin_password sharewise.database.app-password sharewise.database.migrator-password)
secret_present=0
for name in "${names[@]}"; do
    [[ ! -e "$secrets/$name" && ! -L "$secrets/$name" ]] || ((secret_present+=1))
done
if (( secret_present != 0 && secret_present != ${#names[@]} )); then
    echo "$partial_secrets" >&2
    exit 1
fi
if (( secret_present == 0 )); then
    for name in "${names[@]}"; do
        openssl rand -hex 32 | tr -d '\n' > "$secrets/$name"
        chmod 0600 "$secrets/$name"
    done
    echo "$generated_secrets"
else
    echo "$kept_secrets"
fi

cert_count=0
for name in fullchain.pem privkey.pem; do
    [[ ! -e "$tls/$name" && ! -L "$tls/$name" ]] || ((cert_count+=1))
done
if (( cert_count == 1 )); then
    echo "$partial_tls" >&2
    exit 1
fi
if (( cert_count == 0 )); then
    sans="DNS:$host"
    if [[ "$host" == localhost ]]; then
        sans+=",IP:127.0.0.1"
    fi
    openssl req -x509 -newkey rsa:2048 -nodes -days 365 \
        -subj "/CN=$host" -addext "subjectAltName=$sans" \
        -keyout "$tls/privkey.pem" -out "$tls/fullchain.pem" >/dev/null 2>&1
    chmod 0600 "$tls/privkey.pem"
    chmod 0644 "$tls/fullchain.pem"
    echo "$generated_tls"
else
    echo "$kept_tls"
fi
# Detect a stale hostname *before* any Docker volume import.
if ! openssl x509 -in "$tls/fullchain.pem" -noout -checkhost "$host" >/dev/null 2>&1; then
    echo "$wrong_host" >&2
    exit 1
fi
if ! openssl x509 -in "$tls/fullchain.pem" -checkend 0 -noout >/dev/null 2>&1; then
    echo "$expired" >&2
    exit 1
fi

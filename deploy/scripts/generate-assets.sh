#!/usr/bin/env bash
# Generate the database credentials and the self-signed developer TLS certificate
# used by local k3d. Existing files are preserved; partial or mismatching
# material is refused instead of silently replaced.
set -euo pipefail

usage() {
    printf 'Usage: generate-assets.sh <asset-dir> <public-host>\n' >&2
    exit 2
}
[[ $# -eq 2 ]] || usage
asset_dir="$1"
host="$2"

source "$(dirname "${BASH_SOURCE[0]}")/lib-hostname.sh"
valid_public_host "$host" || { echo "Invalid public hostname: $host" >&2; exit 1; }
command -v openssl >/dev/null || { echo 'Missing required tool: openssl' >&2; exit 1; }

partial_secrets='Partial local password fixture; restore the missing secrets or run k3d.sh destroy --yes.'
partial_tls='Partial local TLS fixture; restore both files under deploy/.k3d/assets/tls.'
wrong_host="TLS certificate does not cover SHAREWISE_PUBLIC_HOST=$host."
expired='TLS certificate has expired.'
generated_secrets='Generated local database credentials.'
kept_secrets='Preserving existing local database credentials.'
generated_tls='Generated 365-day local self-signed TLS certificate.'
kept_tls='Preserving existing local certificate.'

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

monitor_name=sharewise.database.monitor-password
if [[ ! -e "$secrets/$monitor_name" && ! -L "$secrets/$monitor_name" ]]; then
    openssl rand -hex 32 | tr -d '\n' > "$secrets/$monitor_name"
    chmod 0600 "$secrets/$monitor_name"
    echo 'Generated local PostgreSQL monitor password.'
else
    echo 'Preserving existing local PostgreSQL monitor password.'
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
# Detect a stale hostname before k3d mounts the certificate.
if ! openssl x509 -in "$tls/fullchain.pem" -noout -checkhost "$host" >/dev/null 2>&1; then
    echo "$wrong_host" >&2
    exit 1
fi
if ! openssl x509 -in "$tls/fullchain.pem" -checkend 0 -noout >/dev/null 2>&1; then
    echo "$expired" >&2
    exit 1
fi

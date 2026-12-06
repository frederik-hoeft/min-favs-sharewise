#!/usr/bin/env bash
# Idempotent, local-only provisioning. Never silently replace existing secrets.
set -euo pipefail

deploy_dir="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
local_dir="$deploy_dir/.local"
source "$deploy_dir/scripts/lib-hostname.sh"

command -v openssl >/dev/null || { echo 'Missing required tool: openssl' >&2; exit 1; }

# Native Compose loads deploy/.env automatically when invoked in deploy/.
# An existing local file (including legacy configurations) is never overwritten.
if [[ ! -e "$deploy_dir/.env" && ! -L "$deploy_dir/.env" ]]; then
    umask 077
    if [[ -f "$local_dir/compose.env" && ! -L "$local_dir/compose.env" ]]; then
        cp "$local_dir/compose.env" "$deploy_dir/.env"
        echo 'Imported legacy .local/compose.env into deploy/.env; previous file retained.'
    else
        cp "$deploy_dir/.env.example" "$deploy_dir/.env"
        if [[ -n "${SHAREWISE_LOCAL_HOST:-}" ]]; then
            valid_public_host "$SHAREWISE_LOCAL_HOST" || {
                echo 'Invalid SHAREWISE_LOCAL_HOST' >&2; exit 1;
            }
            sed -i "s/^SHAREWISE_PUBLIC_HOST=.*/SHAREWISE_PUBLIC_HOST=$SHAREWISE_LOCAL_HOST/" "$deploy_dir/.env"
        fi
        echo 'Created deploy/.env from .env.example.'
    fi
    chmod 0600 "$deploy_dir/.env"
fi
[[ -f "$deploy_dir/.env" && ! -L "$deploy_dir/.env" ]] || {
    echo 'deploy/.env must be a regular file (not a symlink)' >&2; exit 1;
}
host="$(sed -n 's/^SHAREWISE_PUBLIC_HOST=//p' "$deploy_dir/.env")"
valid_public_host "$host" || {
    echo 'Invalid or missing SHAREWISE_PUBLIC_HOST in deploy/.env' >&2; exit 1;
}
if [[ -n "${SHAREWISE_LOCAL_HOST:-}" && "${SHAREWISE_LOCAL_HOST}" != "$host" ]]; then
    echo 'SHAREWISE_LOCAL_HOST differs from deploy/.env; edit deploy/.env explicitly.' >&2
    exit 1
fi
if [[ -n "${SHAREWISE_PUBLIC_HOST:-}" && "${SHAREWISE_PUBLIC_HOST}" != "$host" ]]; then
    echo 'Exported SHAREWISE_PUBLIC_HOST differs from deploy/.env; unset it or align the configuration.' >&2
    exit 1
fi

"$deploy_dir/scripts/generate-assets.sh" "$local_dir" "$host" --context local

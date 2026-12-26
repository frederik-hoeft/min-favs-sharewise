#!/usr/bin/env bash
# Explicit Compose job for the shared Credential Signing CA.
set -euo pipefail

usage() {
    printf 'Usage: deploy/scripts/credential-ca.sh <init|export>\n' >&2
    exit 2
}
[[ $# -eq 1 ]] || usage
mode="$1"
[[ "$mode" == init || "$mode" == export ]] || usage

deploy_dir="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
source "$deploy_dir/scripts/lib-compose.sh"
case "$mode" in
    init)
        "${compose[@]}" run --rm --no-deps -T credential-ca-init
        ;;
    export)
        "${compose[@]}" --profile setup run --rm --no-deps -T iam-public-export
        ;;
esac

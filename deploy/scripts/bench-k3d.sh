#!/usr/bin/env bash
# Disposable modulith benchmark through the local k3d ingress.
set -euo pipefail
script_path="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
root="$(cd "$script_path/../.." && pwd)"
export PYTHONPATH="$root/deploy/k3d${PYTHONPATH:+:$PYTHONPATH}"
exec python3 "$root/deploy/k3d/bench.py" "$@"

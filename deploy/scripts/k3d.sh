#!/usr/bin/env bash
# Local k3d cluster launcher. Decisions live in deploy/k3d/launch.py.
set -euo pipefail
script_path="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
root="$(cd "$script_path/../.." && pwd)"
export PYTHONPATH="$root/deploy/k3d${PYTHONPATH:+:$PYTHONPATH}"
exec python3 "$root/deploy/k3d/cluster.py" "$@"

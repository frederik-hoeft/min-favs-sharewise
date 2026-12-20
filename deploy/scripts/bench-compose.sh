#!/usr/bin/env bash
# Retired local Compose benchmark. The university host still uses Compose.
set -euo pipefail
script_dir="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
# shellcheck source=lib-local-compose-retired.sh
source "$script_dir/lib-local-compose-retired.sh"
local_compose_retired "./deploy/scripts/bench-k3d.sh"

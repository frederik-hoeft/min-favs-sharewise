#!/usr/bin/env bash
# Retired local Compose bootstrap. The university host still uses Compose.
set -euo pipefail
script_dir="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
# shellcheck source=lib-local-compose-retired.sh
source "$script_dir/lib-local-compose-retired.sh"
local_compose_retired "./deploy/scripts/k3d.sh up"

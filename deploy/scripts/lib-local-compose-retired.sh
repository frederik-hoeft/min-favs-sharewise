# Sourced by retired local Compose entry points. Always exits.
local_compose_retired() {
    local replacement="$1"
    cat <<EOF >&2
Local Compose is no longer a supported development environment.
Use ${replacement} instead.

The university host still deploys with Compose; see deploy/host/README.md.
EOF
    exit 2
}

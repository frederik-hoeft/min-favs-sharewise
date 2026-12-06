#!/usr/bin/env bash
# Starts, enters and removes the disposable rehearsal host (D12): a privileged container with
# its own Docker Engine at the VM's versions, in which the operator follows the VM procedure
# of deploy/host/README.md against the real GitLab project.
#
# Run it only on your own machine. The container is privileged, so it is acceptable neither on
# university runners nor on the production host. It gets no workspace mount, no Docker socket
# and no credentials: the operator clones the repository inside it with the rehearsal token.
set -euo pipefail

container=sharewise-rehearsal
image=sharewise-rehearsal:local
volume=sharewise-rehearsal-docker
# The inner Nginx publishes the same ports, so redirects and the issuer match the browser's origin.
ports=(9080 9443)
build_dir="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"

usage() {
    printf 'Usage: %s start | shell | destroy\n' "${0##*/}" >&2
    exit 2
}

fail() {
    printf '%s\n' "$*" >&2
    exit 1
}

container_exists() {
    docker container inspect "$container" >/dev/null 2>&1
}

volume_exists() {
    docker volume inspect "$volume" >/dev/null 2>&1
}

start() {
    command -v docker >/dev/null || fail "Docker is required on this machine."
    # Every rehearsal begins empty: no images, volumes or host state from an earlier run.
    if container_exists || volume_exists; then
        fail "A rehearsal host already exists. Finish it with '${0##*/} destroy' before starting a new one."
    fi
    # The build context is this directory only, so nothing else from the workspace enters the image.
    docker build --tag "$image" "$build_dir"
    local publish=() port
    for port in "${ports[@]}"; do
        publish+=(--publish "127.0.0.1:$port:$port")
    done
    if ! docker run --detach --name "$container" --hostname "$container" --privileged --init \
            "${publish[@]}" --volume "$volume:/var/lib/docker" "$image" >/dev/null; then
        remove
        fail "The rehearsal host did not start; check that ports ${ports[*]} are free on 127.0.0.1."
    fi
    local attempt
    for attempt in $(seq 1 60); do
        if docker exec "$container" docker info >/dev/null 2>&1; then
            docker exec "$container" docker version --format 'Docker Engine {{.Server.Version}}'
            docker exec "$container" docker compose version
            cat <<EOF
The rehearsal host is running. Continue with '${0##*/} shell' and follow deploy/host/README.md
as on the VM. Your browser reaches it at https://sharewise-rehearsal.internal:${ports[1]}
through the hosts entry '127.0.0.1 sharewise-rehearsal.internal'.
EOF
            return 0
        fi
        sleep 1
    done
    docker logs --tail 50 "$container" >&2 || true
    fail "The rehearsal host's Docker Engine did not become ready; the log above shows why. Run '${0##*/} destroy'."
}

shell() {
    [[ "$(docker container inspect --format '{{.State.Running}}' "$container" 2>/dev/null)" == true ]] \
        || fail "No running rehearsal host; run '${0##*/} start' first."
    exec docker exec --interactive --tty --workdir /root "$container" bash --login
}

remove() {
    docker container rm --force --volumes "$container" >/dev/null 2>&1 || true
    docker volume rm "$volume" >/dev/null 2>&1 || true
}

destroy() {
    if ! container_exists && ! volume_exists; then
        printf 'No rehearsal host exists.\n'
        return 0
    fi
    local answer=""
    printf 'Remove the rehearsal host %s with its Docker data, releases, backups and keys? [y/N] ' "$container"
    read -r answer || true
    [[ "$answer" == y || "$answer" == Y ]] || fail "Nothing was removed."
    remove
    if container_exists || volume_exists; then
        fail "The rehearsal host could not be removed completely; check 'docker ps -a' and 'docker volume ls'."
    fi
    printf 'Removed the rehearsal host. The image %s stays as a build cache.\n' "$image"
}

[[ $# -eq 1 ]] || usage
case "$1" in
    start) start ;;
    shell) shell ;;
    destroy) destroy ;;
    *) usage ;;
esac

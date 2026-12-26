#!/usr/bin/env bash
# Run on a container-capable host to verify Phase B image composition and routes.
set -euo pipefail

repo_root="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
container_cli="${CONTAINER_CLI:-docker}"
"$container_cli" version >/dev/null
revision="$(git -C "$repo_root" rev-parse HEAD)"
version="p26ab-b-smoke"
backend_image="sharewise-backend:${version}"
frontend_image="sharewise-frontend:${version}"
container_id=""
cleanup() {
    if [[ -n "$container_id" ]]; then
        "$container_cli" rm -f "$container_id" >/dev/null || true
    fi
}
trap cleanup EXIT

"$container_cli" build --no-cache --build-arg "VCS_REF=$revision" --build-arg "BUILD_VERSION=$version" \
    --tag "$backend_image" "$repo_root/src/backend/sharewise"
"$container_cli" build --no-cache --target static --build-arg "VCS_REF=$revision" --build-arg "BUILD_VERSION=$version" \
    --tag "$frontend_image" "$repo_root/src/frontend"

for image in "$backend_image" "$frontend_image"; do
    [[ "$("$container_cli" image inspect --format '{{index .Config.Labels "org.opencontainers.image.version"}}' "$image")" == "$version" ]]
    [[ "$("$container_cli" image inspect --format '{{index .Config.Labels "org.opencontainers.image.revision"}}' "$image")" == "$revision" ]]
done

# Never require local artifacts, Maven, a JDK, Node or source in the runtime images.
"$container_cli" run --rm --entrypoint sh "$backend_image" -ec '
    test "$(id -u)" = 10001
    test -s /app/app.jar
    command -v java
    command -v curl
    . /etc/os-release
    test "$ID" = debian
    test "$VERSION_ID" = 13
    dpkg --compare-versions "$(dpkg-query -W -f=\${Version} openjdk-25-jre-headless)" ge 25.0.5.1+2-1~deb13u1
    ! command -v javac
    ! command -v mvn
    ! test -d /build
'
"$container_cli" run --rm --entrypoint sh "$frontend_image" -ec '
    test -s /usr/share/nginx/html/index.html
    test -s /usr/share/nginx/html/app.html
    command -v nginx
    command -v curl
    . /etc/os-release
    test "$ID" = debian
    ! command -v node
    ! command -v npm
    ! test -d /app/node_modules
    ! test -e /app/server.js
    ! test -d /app/.next
    test -s /etc/nginx/conf.d/default.conf
    ! test -e /etc/nginx/templates/default.conf.template
    ! test -e /docker-entrypoint.d/15-configure-sharewise.envsh
    ! test -d /etc/nginx/tls
'

# Probe from within the container: Docker-outside-of-Docker and remote Docker
# contexts do not necessarily expose host-published ports to this CLI process.
# Keep stopped containers until cleanup so their startup logs can be inspected.
# The static image has no TLS material and does not terminate HTTPS or /api.
container_id="$("$container_cli" create "$frontend_image")"
report_frontend_failure() {
    echo 'Frontend failed to start or validate; container state and logs:' >&2
    "$container_cli" inspect --format '{{.State.Status}} (exit code {{.State.ExitCode}}, OOM killed: {{.State.OOMKilled}})' "$container_id" >&2 || true
    "$container_cli" logs "$container_id" >&2 || true
}
if ! "$container_cli" start "$container_id" >/dev/null; then
    report_frontend_failure
    exit 1
fi
# `docker start` can return before Nginx opens its listening sockets. A
# connection refusal during this interval is expected, not a smoke-test error.
# A separate `nginx -t` may also succeed before PID 1 has finished startup,
# so check the running service first, then validate its rendered configuration.
ready=0
for attempt in $(seq 1 20); do
    if "$container_cli" exec "$container_id" curl -fsS -o /dev/null http://127.0.0.1:8081/health >/dev/null 2>&1; then
        ready=1
        break
    fi
    # Do not retry against a container whose Nginx process has already exited.
    if ! "$container_cli" inspect --format '{{.State.Running}}' "$container_id" | grep -qx true; then
        echo 'Frontend stopped before becoming ready' >&2
        report_frontend_failure
        exit 1
    fi
    sleep 1
done
if [[ "$ready" -ne 1 ]]; then
    echo 'Frontend did not become ready within 20 seconds' >&2
    report_frontend_failure
    exit 1
fi
if ! "$container_cli" exec "$container_id" nginx -t; then
    report_frontend_failure
    exit 1
fi
check_http_route() {
    local url="http://127.0.0.1$1"
    if ! "$container_cli" exec "$container_id" curl -fsS -o /dev/null "$url"; then
        printf 'Frontend HTTP request failed: %s\n' "$url" >&2
        report_frontend_failure
        return 1
    fi
}
for path in / /app /app/groups /app/groups/view /invite /app/dummy1 /app/dummy3/international-collaboration-project/shared-expenses-and-settlement-revision-history/overview; do
    check_http_route "$path"
done
# curl without --fail exits 0 for 404. Capture headers and require HTTP 404 so a
# connection or server error cannot masquerade as the missing route.
expect_http_404() {
    local url="$1"
    local response
    if ! response="$("$container_cli" exec "$container_id" curl -sS -D - -o /dev/null "$url" 2>&1)"; then
        echo "Frontend HTTP request failed: $url" >&2
        report_frontend_failure
        exit 1
    fi
    if ! grep -Eq 'HTTP/[0-9.]+ 404([[:space:]]|$)' <<<"$response"; then
        printf 'Expected HTTP 404 for %s; received:\n%s\n' "$url" "$response" >&2
        exit 1
    fi
}
expect_http_404 "http://127.0.0.1/no-such-route"
expect_http_404 "http://127.0.0.1/api/system/v1/health"
asset="$("$container_cli" run --rm --entrypoint sh "$frontend_image" -c \
    'find /usr/share/nginx/html/_next/static -type f -name "*.js" -print -quit')"
[[ "$asset" == /usr/share/nginx/html/_next/static/* ]]
check_http_route "${asset#/usr/share/nginx/html}"
# API transport/trust behavior is tested separately against Traefik.
echo 'Production image composition and HTTP static route smoke checks passed.'

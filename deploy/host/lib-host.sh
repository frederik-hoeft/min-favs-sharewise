# Sourced by the host tooling; not an executable entry point.
# Shared host layout, preflight checks and GitLab credential handling. The token
# reaches curl and docker only through standard input, never as an argument,
# an environment variable or output.

gitlab_url="${SHAREWISE_GITLAB_URL:-https://gitlab.gwdg.de}"
gitlab_project_api="$gitlab_url/api/v4/projects/min-favs%2Fsharewise"
registry_host="${SHAREWISE_REGISTRY_HOST:-docker.gitlab.gwdg.de}"
# GitLab identifies an access token by its value; the user name only has to be non-empty.
registry_username=sharewise-deploy

host_root="${SHAREWISE_HOST_ROOT:-/opt/sharewise}"
config_file="$host_root/config/production.env"
token_file="$host_root/credentials/gitlab-token"
asset_dir="$host_root/assets"
state_dir="$host_root/state"
host_dirs=(config credentials assets releases state backups)

min_docker_version=25.0.0
min_compose_version=2.24.0
min_free_kib=$((5 * 1024 * 1024))

fail() {
    printf 'Error: %s\n' "$*" >&2
    exit 1
}

require_root() {
    # Only the default layout demands root; tests use a temporary host root.
    if [[ "$host_root" == /opt/sharewise && "$EUID" -ne 0 ]]; then
        fail 'run this command with sudo'
    fi
}

ensure_layout() {
    local dir
    for dir in "" "${host_dirs[@]}"; do
        [[ ! -L "$host_root/$dir" ]] || fail "$host_root/$dir must not be a symbolic link"
        install -d -m 0700 "$host_root/$dir"
    done
}

# One bootstrap or deployment at a time: all members share one account.
acquire_lock() {
    exec {host_lock_fd}>"$state_dir/lock"
    flock -n "$host_lock_fd" || fail "another bootstrap or deployment is running (lock: $state_dir/lock)"
}

require_tools() {
    local tool
    for tool in "$@"; do
        command -v "$tool" >/dev/null || fail "missing required tool: $tool"
    done
}

# Compares MAJOR.MINOR.PATCH numerically; a suffix such as -rc1 is ignored.
version_at_least() {
    local -a have want
    local i h w
    IFS=. read -ra have <<< "${1%%[-+]*}"
    IFS=. read -ra want <<< "${2%%[-+]*}"
    for i in 0 1 2; do
        h="${have[i]:-0}" w="${want[i]:-0}"
        [[ "$h" =~ ^[0-9]+$ && "$w" =~ ^[0-9]+$ ]] || return 1
        (( 10#$h > 10#$w )) && return 0
        (( 10#$h < 10#$w )) && return 1
    done
    return 0
}

check_docker() {
    local engine compose_version docker_root available
    engine="$(docker version --format '{{.Server.Version}}' 2>/dev/null)" ||
        fail 'the Docker Engine is not reachable'
    version_at_least "$engine" "$min_docker_version" ||
        fail "Docker Engine $engine is older than the required $min_docker_version"
    compose_version="$(docker compose version --short 2>/dev/null)" ||
        fail 'the Docker Compose plugin is missing'
    compose_version="${compose_version#v}"
    version_at_least "$compose_version" "$min_compose_version" ||
        fail "Docker Compose $compose_version is older than the required $min_compose_version"
    docker_root="$(docker info --format '{{.DockerRootDir}}' 2>/dev/null)" ||
        fail 'cannot read the Docker data directory'
    [[ -d "$docker_root" ]] ||
        fail "the Docker data directory $docker_root is not on this machine; run the host tooling on the Docker host itself"
    available="$(df -Pk "$docker_root" | awk 'NR == 2 { print $4 }')"
    [[ "$available" =~ ^[0-9]+$ ]] || fail "cannot determine free space in $docker_root"
    (( available >= min_free_kib )) ||
        fail "only $((available / 1024)) MiB free in $docker_root; at least 5 GiB are required"
}

# Name resolution is checked separately: a broken resolver can coexist with
# working HTTPS, as a stale VPN DNS setting showed on the course VM.
check_gitlab_access() {
    local gitlab_host url code name
    gitlab_host="${gitlab_url#https://}"
    gitlab_host="${gitlab_host%%[/:]*}"
    for name in "$gitlab_host" "$registry_host"; do
        getent hosts "$name" >/dev/null ||
            fail "cannot resolve $name: the host's DNS does not answer; inspect 'resolvectl status'"
    done
    for url in "$gitlab_url/" "https://$registry_host/v2/"; do
        code="$(curl --silent --output /dev/null --write-out '%{http_code}' --max-time 15 "$url" 2>/dev/null)" || true
        [[ -n "$code" && "$code" != 000 ]] || fail "no HTTPS connection to $url"
    done
}

valid_token() {
    [[ "$1" =~ ^[A-Za-z0-9._-]{20,}$ ]]
}

# Sets http_code; the response body goes to the given file.
gitlab_request() {
    local token="$1" url="$2" output="$3"
    http_code="$(printf 'header = "PRIVATE-TOKEN: %s"\n' "$token" |
        curl --config - --silent --output "$output" --write-out '%{http_code}' --max-time 30 "$url" 2>/dev/null)" || true
    [[ -n "$http_code" ]] || http_code=000
}

registry_login() {
    printf '%s' "$1" | docker login "$registry_host" --username "$registry_username" --password-stdin >/dev/null 2>&1
}

registry_logout() {
    docker logout "$registry_host" >/dev/null 2>&1 || true
}

# Proves API access to the project (read_api) and registry access (read_registry).
verify_token() {
    local token="$1" response
    response="$(mktemp "$state_dir/.gitlab-response.XXXXXX")"
    gitlab_request "$token" "$gitlab_project_api" "$response"
    rm -f "$response"
    case "$http_code" in
        200) ;;
        401) fail 'GitLab rejected the token: it is invalid, expired or revoked. Create a new project access token and rerun with --replace-token.' ;;
        403) fail 'the token lacks the read_api scope' ;;
        404) fail 'the token cannot access min-favs/sharewise; it needs the Reporter role' ;;
        000) fail "no connection to $gitlab_url" ;;
        *) fail "unexpected GitLab API response: HTTP $http_code" ;;
    esac
    if ! registry_login "$token"; then
        registry_logout
        fail "the registry $registry_host rejected the token; it needs the read_registry scope"
    fi
    registry_logout
}

read_stored_token() {
    [[ -f "$token_file" && ! -L "$token_file" ]] || fail "missing token file $token_file; run the bootstrap application stage"
    stored_token="$(<"$token_file")"
    valid_token "$stored_token" || fail "the token file $token_file is malformed"
}

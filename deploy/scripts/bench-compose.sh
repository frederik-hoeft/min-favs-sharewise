#!/usr/bin/env bash
# Disposable modulith benchmark through the Compose edge network.
# Tears down the client always, and the project unless --keep is passed.
set -euo pipefail
usage() {
    cat <<'USAGE'
Usage: deploy/scripts/bench-compose.sh [--sut DIR] [--keep] [--scenario NAME | --run-all]

  --sut DIR       System-under-test checkout. Defaults to this harness repository.
  --keep          Preserve the disposable Compose project after the client exits.
  --scenario NAME Named workload (default hot-spread). Unknown names fail before Docker.
  --run-all       Run every catalog scenario sequentially, each with its own report file.

Reports are written under the harness checkout's deploy/.local/bench/<scenario>.result.json.
USAGE
}
keep=false
sut=""
scenario_arg=""
run_all=false
while [[ $# -gt 0 ]]; do
    case "$1" in
        --keep) keep=true; shift ;;
        --sut)
            [[ $# -ge 2 ]] || { usage >&2; exit 2; }
            sut="$2"
            shift 2
            ;;
        --scenario)
            [[ $# -ge 2 ]] || { usage >&2; exit 2; }
            scenario_arg="$2"
            shift 2
            ;;
        --run-all) run_all=true; shift ;;
        -h|--help) usage; exit 0 ;;
        *) usage >&2; exit 2 ;;
    esac
done

canonical_dir() {
    CDPATH= cd "$1" && pwd -P
}
scripts_dir="$(canonical_dir "$(dirname "${BASH_SOURCE[0]}")")"
harness_deploy="$(canonical_dir "$scripts_dir/..")"
harness_root="$(canonical_dir "$harness_deploy/..")"
[[ -n "$sut" ]] || sut="$harness_root"
sut="$(canonical_dir "$sut")" || { echo "System-under-test is not a directory: $sut" >&2; exit 2; }

if [[ "$run_all" == true ]]; then
    if [[ -n "$scenario_arg" ]]; then
        echo 'Use --run-all or --scenario, not both.' >&2
        exit 2
    fi
    if [[ -n "${SHAREWISE_BENCH_SCENARIO:-}" ]]; then
        echo 'SHAREWISE_BENCH_SCENARIO cannot be set with --run-all.' >&2
        exit 2
    fi
    names_text="$(python3 "$harness_deploy/bench/launch.py" --list-scenarios)" || exit $?
    mapfile -t names <<< "$names_text"
    [[ ${#names[@]} -gt 0 && -n "${names[0]}" ]] || { echo 'Benchmark catalog is empty' >&2; exit 1; }
    last="${names[-1]}"
    for name in "${names[@]}"; do
        [[ -n "$name" ]] || continue
        child=("$scripts_dir/bench-compose.sh" --sut "$sut" --scenario "$name")
        if [[ "$keep" == true && "$name" == "$last" ]]; then
            child+=(--keep)
        fi
        "${child[@]}"
    done
    exit 0
fi

# Reject a bad project name or unknown scenario before any container CLI invocation.
launch_cmd=(python3 "$harness_deploy/bench/launch.py" --harness "$harness_root" --sut "$sut")
if [[ -n "$scenario_arg" ]]; then
    launch_cmd+=(--scenario "$scenario_arg")
fi
plan="$("${launch_cmd[@]}")" || exit $?
read_plan() {
    python3 -c 'import json,sys; print(json.load(sys.stdin)[sys.argv[1]])' "$1"
}
project="$(printf '%s\n' "$plan" | read_plan project)"
compose_dir="$(printf '%s\n' "$plan" | read_plan compose_dir)"
report_dir="$(printf '%s\n' "$plan" | read_plan report_dir)"
report_file="$(printf '%s\n' "$plan" | read_plan report_file)"
scenario="$(printf '%s\n' "$plan" | read_plan scenario)"
client_limit="$(printf '%s\n' "$plan" | read_plan client_timeout_seconds)"
export SHAREWISE_BENCH_SCENARIO="$scenario"

cli="${CONTAINER_CLI:-docker}"
export SHAREWISE_HTTP_BIND=127.0.0.1 SHAREWISE_HTTPS_BIND=127.0.0.1
export SHAREWISE_HTTP_PORT="${SHAREWISE_BENCH_HTTP_PORT:-28081}"
export SHAREWISE_HTTPS_PORT="${SHAREWISE_BENCH_HTTPS_PORT:-18444}"
export SHAREWISE_IAM_KEY_MODE=generate-if-absent
export SHAREWISE_GROUPS_KEY_MODE=generate-if-absent
command -v "$cli" >/dev/null || { echo "Missing container CLI: $cli" >&2; exit 1; }
command -v timeout >/dev/null || { echo "Missing timeout(1) for the client watchdog" >&2; exit 1; }
[[ -f "$compose_dir/.env" && ! -L "$compose_dir/.env" ]] || {
    echo "Missing $compose_dir/.env; bootstrap the system under test first." >&2
    exit 1
}

inspect_compose=(
    "$cli" compose
    --project-directory "$compose_dir"
    --env-file "$compose_dir/.env"
    -f "$compose_dir/compose.yaml"
)
compose_config="$("${inspect_compose[@]}" config --format json)" || {
    echo "Cannot resolve Compose configuration for $compose_dir" >&2
    exit 1
}
identity="$(printf '%s\n' "$compose_config" | python3 "$harness_deploy/bench/launch.py" --compose-identity)" || exit $?
local_project="$(printf '%s\n' "$identity" | sed -n '1p')"
host="$(printf '%s\n' "$identity" | sed -n '2p')"
[[ -n "$local_project" ]] || { echo "Compose configuration did not include a project name" >&2; exit 1; }
[[ "$project" != "$local_project" ]] || {
    echo "Refusing to benchmark against the configured default local stack $project" >&2
    exit 1
}
[[ -n "$host" ]] || { echo "SHAREWISE_PUBLIC_HOST is missing from the resolved Compose configuration" >&2; exit 1; }
[[ "$host" =~ ^[A-Za-z0-9._-]+$ ]] || { echo "SHAREWISE_PUBLIC_HOST is not a usable hostname: $host" >&2; exit 1; }
[[ "$SHAREWISE_HTTPS_PORT" =~ ^[0-9]+$ ]] || { echo "SHAREWISE_HTTPS_PORT is not numeric" >&2; exit 1; }
export SHAREWISE_PUBLIC_HOST="$host"
export SHAREWISE_IAM_ISSUER="https://${host}:${SHAREWISE_HTTPS_PORT}"
export SHAREWISE_GROUPS_ISSUER="$SHAREWISE_IAM_ISSUER/api/groups/v1/domain-principal"

compose=(
    "$cli" compose
    --project-directory "$compose_dir"
    --env-file "$compose_dir/.env"
    -f "$compose_dir/compose.yaml"
    -p "$project"
)
export SHAREWISE_ENV_FILE="$compose_dir/.env"
export COMPOSE_FILE="$compose_dir/compose.yaml"
export COMPOSE_PROJECT_NAME="$project"

"$cli" info >/dev/null || { echo "Container daemon is not reachable" >&2; exit 1; }
bench_config="$("${compose[@]}" config --format json)" || {
    echo "Cannot resolve Compose volumes for project $project" >&2
    exit 1
}
volumes="$(printf '%s\n' "$bench_config" | python3 "$harness_deploy/bench/launch.py" --compose-volumes)" || exit $?
listed="$("$cli" volume ls -q)" || { echo "Cannot list Docker volumes" >&2; exit 1; }
while IFS= read -r volume; do
    [[ -n "$volume" ]] || continue
    case "$volume" in
        "${project}"_*) ;;
        *)
            printf 'Refusing Compose volume %s; disposable volumes must start with %s_\n' "$volume" "$project" >&2
            exit 1
            ;;
    esac
    if grep -Fxq -- "$volume" <<< "$listed"; then
        printf 'Refusing to reuse populated benchmark volume %s.\n' "$volume" >&2
        exit 1
    else
        match_status=$?
        if (( match_status != 1 )); then
            echo "Cannot search the Docker volume list" >&2
            exit 1
        fi
    fi
done <<< "$volumes"

revision="$(git -C "$sut" rev-parse HEAD)" || {
    echo "Cannot read the system-under-test revision from $sut" >&2
    exit 1
}
dirty_out="$(git -C "$sut" status --porcelain)" || {
    echo "Cannot read the system-under-test worktree status from $sut" >&2
    exit 1
}
if [[ -n "$dirty_out" ]]; then
    dirty=true
else
    dirty=false
fi

image="sharewise-bench-client:local"
client_name="${project}-client"
copy_failed=0
copy_report() {
    mkdir -p "$report_dir" || return 1
    "$cli" cp "$client_name:/out/result.json" "$report_dir/$report_file"
}
cleanup() {
    local status="$?" dispose_failed=0
    if (( status != 0 )); then
        "${compose[@]}" logs --tail 120 >&2 || true
        printf 'Benchmark did not complete; inspect with: %s compose -p %s --project-directory %s ps -a\n' "$cli" "$project" "$compose_dir" >&2
    fi
    if copy_report; then
        :
    else
        copy_failed=1
    fi
    if ! "$cli" rm -f "$client_name" >/dev/null 2>&1; then
        dispose_failed=1
    fi
    if [[ "$keep" != true ]]; then
        if ! "${compose[@]}" down --volumes --remove-orphans >/dev/null 2>&1; then
            dispose_failed=1
        fi
    fi
    if (( copy_failed != 0 )); then
        echo "Failed to copy $report_file from the client container" >&2
    fi
    if (( dispose_failed != 0 )); then
        echo "Failed to remove the benchmark client or Compose project" >&2
    fi
    if (( status == 0 && (copy_failed != 0 || dispose_failed != 0) )); then
        exit 1
    fi
}
trap cleanup EXIT

mkdir -p "$report_dir"
"$cli" build -t "$image" -f "$harness_deploy/bench/Dockerfile" "$harness_deploy/bench"
if [[ -x "$compose_dir/scripts/import-assets.sh" ]]; then
    (
        cd "$compose_dir"
        export COMPOSE_FILE="$compose_dir/compose.yaml"
        export SHAREWISE_ENV_FILE="$compose_dir/.env"
        ./scripts/import-assets.sh
    )
fi
"${compose[@]}" up --build --wait -d

network="$("$cli" network ls -q --filter "label=com.docker.compose.project=$project" --filter "label=com.docker.compose.network=edge")"
[[ -n "$network" && "$network" != *$'\n'* ]] || {
    echo 'Could not discover the Compose edge network for the benchmark project' >&2
    exit 1
}

"$cli" run --rm --network "$network" --entrypoint curl "$image" \
    --silent --show-error --fail --insecure --max-time 10 \
    --connect-to "$host:${SHAREWISE_HTTPS_PORT}:frontend:443" \
    "https://$host:${SHAREWISE_HTTPS_PORT}/api/system/v1/health" | grep -q '"status":"UP"' || {
    echo 'Edge health response was not UP' >&2
    exit 1
}

client_env=(
    -e "SHAREWISE_PUBLIC_HOST=$host"
    -e "SHAREWISE_HTTPS_PORT=$SHAREWISE_HTTPS_PORT"
    -e "SHAREWISE_BENCH_REPORT=/out/result.json"
    -e "SHAREWISE_BENCH_REVISION=$revision"
    -e "SHAREWISE_BENCH_DIRTY=$dirty"
)
for name in \
    SHAREWISE_BENCH_SCENARIO \
    SHAREWISE_BENCH_GROUPS \
    SHAREWISE_BENCH_USERS \
    SHAREWISE_BENCH_SETUP_EXPENSES \
    SHAREWISE_BENCH_SETUP_SETTLEMENTS \
    SHAREWISE_BENCH_HOT_EXPENSES \
    SHAREWISE_BENCH_HOT_SETTLEMENTS \
    SHAREWISE_BENCH_HOT_GROUPS \
    SHAREWISE_BENCH_HOT_WORKERS \
    SHAREWISE_BENCH_CONCURRENCY \
    SHAREWISE_BENCH_WARMUP_SECONDS \
    SHAREWISE_BENCH_DURATION_SECONDS \
    SHAREWISE_BENCH_MAX_ERROR_RATE
do
    [[ -n "${!name:-}" ]] || continue
    client_env+=(-e "$name=${!name}")
done
timeout --kill-after=30s "$client_limit" "$cli" run --name "$client_name" --network "$network" \
    --label "com.sharewise.bench.project=$project" \
    "${client_env[@]}" \
    "$image"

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

scripts_dir="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
harness_deploy="$(cd "$scripts_dir/.." && pwd)"
harness_root="$(cd "$harness_deploy/.." && pwd)"
[[ -n "$sut" ]] || sut="$harness_root"
sut="$(cd "$sut" && pwd)"

if [[ "$run_all" == true ]]; then
    if [[ -n "$scenario_arg" ]]; then
        echo 'Use --run-all or --scenario, not both.' >&2
        exit 2
    fi
    if [[ -n "${SHAREWISE_BENCH_SCENARIO:-}" ]]; then
        echo 'SHAREWISE_BENCH_SCENARIO cannot be set with --run-all.' >&2
        exit 2
    fi
    mapfile -t names < <(python3 "$harness_deploy/bench/launch.py" --list-scenarios)
    [[ ${#names[@]} -gt 0 ]] || { echo 'Benchmark catalog is empty' >&2; exit 1; }
    last="${names[-1]}"
    for name in "${names[@]}"; do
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
    python3 -c 'import json,sys; print(json.load(sys.stdin)['"$1"'])'
}
project="$(printf '%s\n' "$plan" | read_plan '"project"')"
compose_dir="$(printf '%s\n' "$plan" | read_plan '"compose_dir"')"
report_dir="$(printf '%s\n' "$plan" | read_plan '"report_dir"')"
report_file="$(printf '%s\n' "$plan" | read_plan '"report_file"')"
scenario="$(printf '%s\n' "$plan" | read_plan '"scenario"')"
export SHAREWISE_BENCH_SCENARIO="$scenario"

cli="${CONTAINER_CLI:-docker}"
export COMPOSE_FILE="$compose_dir/compose.yaml"
export COMPOSE_PROJECT_NAME="$project"
export SHAREWISE_HTTP_BIND=127.0.0.1 SHAREWISE_HTTPS_BIND=127.0.0.1
export SHAREWISE_HTTP_PORT="${SHAREWISE_BENCH_HTTP_PORT:-28081}"
export SHAREWISE_HTTPS_PORT="${SHAREWISE_BENCH_HTTPS_PORT:-18444}"
export SHAREWISE_IAM_KEY_MODE=generate-if-absent
export SHAREWISE_GROUPS_KEY_MODE=generate-if-absent
command -v "$cli" >/dev/null || { echo "Missing container CLI: $cli" >&2; exit 1; }
[[ -f "$compose_dir/.env" && ! -L "$compose_dir/.env" ]] || {
    echo "Missing $compose_dir/.env; bootstrap the system under test first." >&2
    exit 1
}

volume="${project}_postgres_data"
if "$cli" volume inspect "$volume" >/dev/null 2>&1; then
    printf 'Refusing to reuse populated benchmark volume %s.\n' "$volume" >&2
    exit 1
fi

host="$(sed -n 's/^SHAREWISE_PUBLIC_HOST=//p' "$compose_dir/.env" | tail -n 1)"
[[ -n "$host" ]] || { echo 'SHAREWISE_PUBLIC_HOST is missing from the system-under-test .env' >&2; exit 1; }
export SHAREWISE_IAM_ISSUER="https://${host}:${SHAREWISE_HTTPS_PORT}"
export SHAREWISE_GROUPS_ISSUER="$SHAREWISE_IAM_ISSUER/api/groups/v1/domain-principal"

revision="$(git -C "$sut" rev-parse HEAD 2>/dev/null || printf 'unknown')"
if [[ -n "$(git -C "$sut" status --porcelain 2>/dev/null)" ]]; then
    dirty=true
else
    dirty=false
fi

image="sharewise-bench-client:local"
client_name="${project}-client"
copy_report() {
    mkdir -p "$report_dir"
    "$cli" cp "$client_name:/out/result.json" "$report_dir/$report_file" >/dev/null 2>&1 || true
}
cleanup() {
    local status="$?"
    if (( status != 0 )); then
        "$cli" compose --project-directory "$compose_dir" -p "$project" logs --tail 120 >&2 || true
        printf 'Benchmark did not complete; inspect with: %s compose -p %s --project-directory %s ps -a\n' "$cli" "$project" "$compose_dir" >&2
    fi
    copy_report
    "$cli" rm -f "$client_name" >/dev/null 2>&1 || true
    if [[ "$keep" != true ]]; then
        "$cli" compose --project-directory "$compose_dir" -p "$project" down --volumes --remove-orphans >/dev/null 2>&1 || true
    fi
}
trap cleanup EXIT

mkdir -p "$report_dir"
"$cli" build -t "$image" -f "$harness_deploy/bench/Dockerfile" "$harness_deploy/bench"
if [[ -x "$compose_dir/scripts/import-assets.sh" ]]; then
    (cd "$compose_dir" && ./scripts/import-assets.sh)
fi
"$cli" compose --project-directory "$compose_dir" -p "$project" --env-file "$compose_dir/.env" up --build --wait -d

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
while IFS='=' read -r name _; do
    [[ "$name" == SHAREWISE_BENCH_* ]] || continue
    client_env+=(-e "$name")
done < <(env)
"$cli" run --name "$client_name" --network "$network" \
    "${client_env[@]}" \
    "$image"

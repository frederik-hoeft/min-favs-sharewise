# Sourced by deployment Bash scripts; not an executable entry point.
# Shared invocation for deployment scripts. Plain `docker compose` works inside deploy/.
# SHAREWISE_ENV_FILE names another absolute environment file, for example a host
# configuration outside the checkout; Compose then ignores deploy/.env entirely.
env_file="${SHAREWISE_ENV_FILE:-}"
if [[ -n "$env_file" ]]; then
    [[ "$env_file" == /* && -f "$env_file" && ! -L "$env_file" ]] || {
        printf 'SHAREWISE_ENV_FILE must name an absolute path to a regular file: %s\n' "$env_file" >&2
        exit 1
    }
else
    [[ -f "$deploy_dir/.env" ]] || {
        printf 'Missing %s/.env; university Compose needs the host-generated environment file. Local development uses ./deploy/scripts/k3d.sh.\n' "$deploy_dir" >&2
        exit 1
    }
fi
container_cli="${CONTAINER_CLI:-docker}"
command -v "$container_cli" >/dev/null || { echo "Missing container CLI: $container_cli" >&2; exit 1; }
cd "$deploy_dir"
compose=("$container_cli" compose)
[[ -z "$env_file" ]] || compose+=(--env-file "$env_file")

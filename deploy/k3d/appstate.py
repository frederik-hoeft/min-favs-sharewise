"""Application TLS, secrets, persistence and modulith apply for local k3d."""

from __future__ import annotations

import base64
import json
import os
import re
import shutil
import subprocess
import sys
from collections.abc import Callable, Mapping
from pathlib import Path

_K3D = Path(__file__).resolve().parent
if str(_K3D) not in sys.path:
    sys.path.insert(0, str(_K3D))

from infra import cluster_dir, describe_identity, resolve_infra_checkout  # noqa: E402
from pki import ensure_namespace_cas, namespace_cas_present, wait_certificates  # noqa: E402
from runtime import (  # noqa: E402
    ClusterError,
    Execute,
    _kubectl,
    _kubectl_apply_text,
    _require_ok,
    execute,
    inspect_namespaced,
    progress,
    reset_command,
    retire_postgres_deployment,
    wait_app_workloads,
)

MONITOR_ROLE = "sharewise_monitor"
MONITOR_SECRET = "sharewise-db-monitor"
MONITOR_PASSWORD_NAME = "sharewise.database.monitor-password"
HEX_PASSWORD = re.compile(r"^[0-9a-f]{64,128}$")
Pipe = Callable[[list[str], str], subprocess.CompletedProcess[str]]
MONITOR_SCRIPT = Path("base") / "initdb" / "20-monitor-role.sh"
MONITOR_SCRIPT_POD = "/tmp/20-monitor-role.sh"


def _read_hex_password(path: Path) -> str:
    raw = path.read_bytes()
    if b"\n" in raw or b"\r" in raw:
        raise ClusterError("PostgreSQL monitor password must not contain newlines")
    try:
        text = raw.decode("ascii")
    except UnicodeDecodeError as error:
        raise ClusterError("PostgreSQL monitor password must be lowercase hexadecimal") from error
    if not HEX_PASSWORD.fullmatch(text):
        raise ClusterError(
            "PostgreSQL monitor password must be 64 to 128 lowercase hexadecimal characters"
        )
    return text


MONITOR_ROLE_TIMEOUT_SECONDS = 90


def _pipe_stdin(argv: list[str], body: str) -> subprocess.CompletedProcess[str]:
    return subprocess.run(
        argv,
        input=body,
        text=True,
        capture_output=True,
        check=False,
        timeout=MONITOR_ROLE_TIMEOUT_SECONDS,
    )


def _bounded_run(run: Execute, argv: list[str]) -> subprocess.CompletedProcess[str]:
    """Bound optional monitoring kubectl so a hung API cannot stall up/smoke."""
    if run is execute:
        return subprocess.run(
            list(argv),
            check=False,
            capture_output=True,
            text=True,
            timeout=MONITOR_ROLE_TIMEOUT_SECONDS,
        )
    return run(argv)


def ensure_monitor_secret(
    plan: Mapping[str, object],
    tools: Mapping[str, str],
    run: Execute,
    namespace: str,
    assets: Path,
) -> bool:
    """Apply sharewise-db-monitor from the local password file. Never mount it on postgres."""
    password_file = assets / "secrets" / MONITOR_PASSWORD_NAME
    if not password_file.is_file():
        progress("Skipping sharewise-db-monitor; monitor password file is absent")
        return False
    try:
        _read_hex_password(password_file)
        kube = ["--kubeconfig", str(plan["kubeconfig"])]
        rendered = _require_ok(
            run([
                tools["kubectl"], *kube, "create", "secret", "generic", MONITOR_SECRET,
                "-n", namespace,
                "--from-file", f"password={password_file}",
                "--dry-run=client",
                "-o", "yaml",
            ]),
            "render sharewise-db-monitor secret",
        )
        _kubectl_apply_text(plan, tools, run, rendered, "apply sharewise-db-monitor secret")
    except (ClusterError, OSError):
        progress(
            "Skipping sharewise-db-monitor; the monitor password is invalid or the Secret could not be applied"
        )
        return False
    return True


def apply_monitor_role(
    plan: Mapping[str, object],
    tools: Mapping[str, str],
    run: Execute,
    namespace: str,
    assets: Path,
    *,
    pipe: Pipe | None = None,
) -> None:
    """Apply 20-monitor-role.sh as the postgres superuser. Failure does not block app Ready."""
    if isinstance(plan, Mapping) and plan.get("monitor_secret_applied") is False:
        progress("Skipping sharewise_monitor role; monitor Secret was not applied")
        return
    password_file = assets / "secrets" / MONITOR_PASSWORD_NAME
    if not password_file.is_file():
        progress("Skipping sharewise_monitor role; monitor password file is absent")
        return
    try:
        password = _read_hex_password(password_file)
    except (ClusterError, OSError):
        progress("Skipping sharewise_monitor role; monitor password file is invalid")
        return
    script = cluster_dir(Path(str(plan["checkout"]))) / MONITOR_SCRIPT
    if not script.is_file():
        progress("Skipping sharewise_monitor role; init script is absent")
        return
    kube = [
        tools["kubectl"],
        "--kubeconfig",
        str(plan["kubeconfig"]),
        "exec",
        "-i",
        "statefulset/postgres",
        "-n",
        namespace,
        "--",
    ]
    sender = pipe if pipe is not None else _pipe_stdin
    try:
        script_text = script.read_text(encoding="utf-8")
        installed = sender([*kube, "tee", MONITOR_SCRIPT_POD], script_text)
    except (OSError, subprocess.TimeoutExpired) as error:
        progress(
            f"sharewise_monitor role apply failed ({error}); PostgreSQL and the application stay Ready"
        )
        return
    if installed.returncode != 0:
        progress(
            "sharewise_monitor role apply failed "
            f"(exit {installed.returncode}); PostgreSQL and the application stay Ready"
        )
        return
    try:
        completed = sender([*kube, "sh", MONITOR_SCRIPT_POD, "--from-stdin"], password)
    except (OSError, subprocess.TimeoutExpired) as error:
        progress(
            f"sharewise_monitor role apply failed ({error}); PostgreSQL and the application stay Ready"
        )
        return
    if completed.returncode != 0:
        progress(
            "sharewise_monitor role apply failed "
            f"(exit {completed.returncode}); PostgreSQL and the application stay Ready"
        )
        return
    try:
        restarted = _bounded_run(
            run,
            [
                tools["kubectl"],
                "--kubeconfig",
                str(plan["kubeconfig"]),
                f"--request-timeout={MONITOR_ROLE_TIMEOUT_SECONDS}s",
                "rollout",
                "restart",
                "deployment/postgres-exporter",
                "-n",
                namespace,
            ],
        )
    except (OSError, subprocess.TimeoutExpired) as error:
        progress(
            f"postgres-exporter restart after monitor role apply failed ({error}); "
            "the exporter may keep a previous password until the pod is recreated"
        )
        return
    if restarted.returncode != 0:
        progress(
            "postgres-exporter restart after monitor role apply failed; "
            "the exporter may keep a previous password until the pod is recreated"
        )


def _tls_covers_host(cert: Path, host: str) -> bool:
    if not cert.is_file():
        return False
    check = subprocess.run(
        ["openssl", "x509", "-in", str(cert), "-noout", "-checkhost", host],
        check=False, capture_output=True, text=True,
    )
    return check.returncode == 0


def require_developer_tls(assets: Path, host: str) -> None:
    """Refuse to mint a second localhost certificate for a disposable run."""
    cert = assets / "tls" / "fullchain.pem"
    key = assets / "tls" / "privkey.pem"
    if not cert.is_file() or not key.is_file():
        raise ClusterError(
            "Disposable runs need the developer TLS certificate at "
            f"{cert} and {key}. Start the developer cluster with k3d.sh up first."
        )
    if not _tls_covers_host(cert, host):
        raise ClusterError(
            f"Developer TLS in {cert} does not cover {host}. "
            "Repair the developer deployment with k3d.sh up."
        )
    checkend = subprocess.run(
        ["openssl", "x509", "-in", str(cert), "-noout", "-checkend", "0"],
        check=False, capture_output=True, text=True,
    )
    if checkend.returncode != 0:
        raise ClusterError(
            f"Developer TLS in {cert} is expired. Repair the developer deployment with k3d.sh up."
        )


def _prepare_application_tls(assets: Path, host: str, generate: Path, run: Execute) -> None:
    cert = assets / "tls" / "fullchain.pem"
    key = assets / "tls" / "privkey.pem"
    if cert.is_file() and not _tls_covers_host(cert, host):
        cert.unlink()
        if key.is_file():
            key.unlink()
    _require_ok(run(["bash", str(generate), str(assets), host]), "generate-assets")
    if not _tls_covers_host(assets / "tls" / "fullchain.pem", host):
        raise ClusterError(f"TLS certificate does not cover {host}")


def _apply_tls_secret(
    plan: Mapping[str, object],
    tools: Mapping[str, str],
    run: Execute,
    namespace: str,
    assets: Path,
) -> None:
    kube = ["--kubeconfig", str(plan["kubeconfig"])]
    rendered = _require_ok(
        run([
            tools["kubectl"], *kube, "create", "secret", "tls", "sharewise-tls",
            "-n", namespace,
            "--cert", str(assets / "tls" / "fullchain.pem"),
            "--key", str(assets / "tls" / "privkey.pem"),
            "--dry-run=client", "-o", "yaml",
        ]),
        "render sharewise-tls",
    )
    _kubectl_apply_text(plan, tools, run, rendered, "apply sharewise-tls")


class PersistenceState:
    def __init__(
        self,
        *,
        ready: bool,
        pvc: bool,
        postgres_secret: bool,
        backend_secret: bool,
        keys: bool,
    ) -> None:
        self.ready = ready
        self.pvc = pvc
        self.postgres_secret = postgres_secret
        self.backend_secret = backend_secret
        self.keys = keys
        self.established = ready or pvc or keys


def persistence_state(
    plan: Mapping[str, object],
    tools: Mapping[str, str],
    run: Execute,
    namespace: str,
) -> PersistenceState:
    keys = namespace_cas_present(plan, tools, run, namespace)
    state = PersistenceState(
        ready=inspect_namespaced(plan, tools, run, "configmap", "sharewise-ready", namespace),
        pvc=inspect_namespaced(plan, tools, run, "pvc", "postgres-data", namespace),
        postgres_secret=inspect_namespaced(plan, tools, run, "secret", "sharewise-db-postgres", namespace),
        backend_secret=inspect_namespaced(plan, tools, run, "secret", "sharewise-db-backend", namespace),
        keys=keys,
    )
    if keys:
        state.established = True
    return state


def _recreate_backend_secret_from_postgres(
    plan: Mapping[str, object],
    tools: Mapping[str, str],
    run: Execute,
    namespace: str,
) -> None:
    raw = _kubectl(
        plan, tools, run,
        ["get", "secret", "sharewise-db-postgres", "-n", namespace, "-o", "json"],
    )
    try:
        data = json.loads(raw)["data"]
        app = base64.b64decode(data["sharewise.database.app-password"])
        migrator = base64.b64decode(data["sharewise.database.migrator-password"])
    except (KeyError, ValueError, json.JSONDecodeError) as error:
        raise ClusterError(
            "sharewise-db-postgres does not contain application and migrator passwords; "
            "refusing to invent sharewise-db-backend"
        ) from error
    state = Path(str(plan["state_dir"])) / "secret-scratch"
    state.mkdir(parents=True, exist_ok=True)
    os.chmod(state, 0o700)
    app_file = state / "sharewise.database.app-password"
    migrator_file = state / "sharewise.database.migrator-password"
    try:
        fd = os.open(app_file, os.O_WRONLY | os.O_CREAT | os.O_TRUNC, 0o600)
        with os.fdopen(fd, "wb") as handle:
            handle.write(app)
        fd = os.open(migrator_file, os.O_WRONLY | os.O_CREAT | os.O_TRUNC, 0o600)
        with os.fdopen(fd, "wb") as handle:
            handle.write(migrator)
        _require_ok(
            run([
                tools["kubectl"],
                "--kubeconfig",
                str(plan["kubeconfig"]),
                "create",
                "secret",
                "generic",
                "sharewise-db-backend",
                "-n",
                namespace,
                "--from-file",
                str(app_file),
                "--from-file",
                str(migrator_file),
            ]),
            "create sharewise-db-backend from surviving PostgreSQL credentials",
        )
    finally:
        shutil.rmtree(state, ignore_errors=True)


def ensure_database_secrets(
    plan: Mapping[str, object],
    tools: Mapping[str, str],
    run: Execute,
    namespace: str,
    assets: Path,
) -> None:
    """Create or restore database Secrets. Refuses regeneration of established state."""
    kube = ["--kubeconfig", str(plan["kubeconfig"])]
    reset = reset_command(plan)
    state = persistence_state(plan, tools, run, namespace)
    if state.established and not state.pvc:
        raise ClusterError(
            "Established deployment is missing postgres-data; refusing to initialize an empty database. "
            f"Restore the volume or run {reset} to reset database data, credentials and signing keys."
        )
    if state.pvc and not state.postgres_secret:
        raise ClusterError(
            "PostgreSQL data exists without sharewise-db-postgres credentials; refusing to generate replacements"
        )
    if not state.postgres_secret:
        if state.backend_secret:
            raise ClusterError(
                "sharewise-db-backend exists without sharewise-db-postgres or postgres-data; "
                "refusing to initialize a new database against leftover application credentials. "
                f"Run {reset} to reset."
            )
        if state.established:
            raise ClusterError(
                "Established deployment is missing sharewise-db-postgres; refusing to generate replacements. "
                f"Restore the secret or run {reset}."
            )
        _require_ok(
            run([
                tools["kubectl"], *kube, "create", "secret", "generic", "sharewise-db-postgres",
                "-n", namespace,
                "--from-file", str(assets / "secrets" / "postgres_admin_password"),
                "--from-file", str(assets / "secrets" / "sharewise.database.app-password"),
                "--from-file", str(assets / "secrets" / "sharewise.database.migrator-password"),
            ]),
            "create sharewise-db-postgres secret",
        )
    if not state.backend_secret:
        if state.postgres_secret:
            _recreate_backend_secret_from_postgres(plan, tools, run, namespace)
        elif state.established:
            raise ClusterError(
                "Established deployment is missing sharewise-db-backend and sharewise-db-postgres; "
                f"restore credentials or run {reset}."
            )
        else:
            _require_ok(
                run([
                    tools["kubectl"], *kube, "create", "secret", "generic", "sharewise-db-backend",
                    "-n", namespace,
                    "--from-file", str(assets / "secrets" / "sharewise.database.app-password"),
                    "--from-file", str(assets / "secrets" / "sharewise.database.migrator-password"),
                ]),
                "create sharewise-db-backend secret",
            )


def _ensure_local_secrets(
    plan: Mapping[str, object],
    tools: Mapping[str, str],
    run: Execute,
) -> None:
    ns = str(plan["developer_namespace"])
    checkout = Path(str(plan["checkout"]))
    state = Path(str(plan["state_dir"]))
    namespace_dir = cluster_dir(checkout) / "namespace"
    if not (namespace_dir / "kustomization.yaml").is_file():
        raise ClusterError(
            f"Missing namespace Kustomization at {namespace_dir}. "
            "The infrastructure checkout must include cluster/namespace."
        )
    _kubectl(plan, tools, run, ["apply", "-k", str(namespace_dir)])
    assets = state / "assets"
    generate = checkout / "deploy" / "scripts" / "generate-assets.sh"
    _prepare_application_tls(assets, str(plan["application_host"]), generate, run)
    ensure_database_secrets(plan, tools, run, ns, assets)
    if isinstance(plan, dict):
        plan["monitor_secret_applied"] = ensure_monitor_secret(
            plan, tools, run, ns, assets,
        )
    else:
        ensure_monitor_secret(plan, tools, run, ns, assets)
    _apply_tls_secret(plan, tools, run, ns, assets)


def _apply_modulith(
    plan: Mapping[str, object],
    tools: Mapping[str, str],
    run: Execute,
    build_id: str,
) -> None:
    ns = str(plan["developer_namespace"])
    checkout = Path(str(plan["checkout"]))
    dest = Path(str(plan["state_dir"])) / "cluster"
    if dest.exists():
        shutil.rmtree(dest)
    progress(f"Using infrastructure {describe_identity(resolve_infra_checkout(checkout))}")
    shutil.copytree(
        cluster_dir(checkout),
        dest,
        ignore=shutil.ignore_patterns("secrets.enc.yaml"),
    )
    kustomization = dest / "overlays" / "local" / "kustomization.yaml"
    text = kustomization.read_text(encoding="utf-8")
    text = text.replace("newTag: dev", f"newTag: {build_id}")
    kustomization.write_text(text, encoding="utf-8")
    state = persistence_state(plan, tools, run, ns)
    ensure_namespace_cas(plan, tools, run, ns, established=state.established)
    progress("Deploying the modulith")
    retire_postgres_deployment(plan, tools, run, ns)
    _kubectl(plan, tools, run, ["apply", "-k", str(dest / "overlays" / "local")])
    _kubectl(
        plan,
        tools,
        run,
        ["delete", "configmap", "sharewise-origin", "-n", ns, "--ignore-not-found=true"],
    )
    wait_certificates(plan, tools, run, ns)
    wait_app_workloads(plan, tools, run, ns)
    apply_monitor_role(plan, tools, run, ns, Path(str(plan["state_dir"])) / "assets")
    created = run([
        tools["kubectl"],
        "--kubeconfig",
        str(plan["kubeconfig"]),
        "create",
        "configmap",
        "sharewise-ready",
        "-n",
        ns,
        "--from-literal=initialized=true",
    ])
    combined = (created.stdout + created.stderr).lower()
    if created.returncode != 0 and "already exists" not in combined:
        raise ClusterError(
            f"create sharewise-ready failed: {(created.stderr or created.stdout).strip()}"
        )

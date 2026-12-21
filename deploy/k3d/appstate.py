"""Application TLS, secrets, persistence and modulith apply for local k3d."""

from __future__ import annotations

import base64
import json
import os
import shutil
import subprocess
import sys
from collections.abc import Mapping
from pathlib import Path

_K3D = Path(__file__).resolve().parent
if str(_K3D) not in sys.path:
    sys.path.insert(0, str(_K3D))

from runtime import (  # noqa: E402
    ClusterError,
    Execute,
    _kubectl,
    _kubectl_apply_text,
    _require_ok,
    inspect_namespaced,
    progress,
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


KEY_CLAIMS = (
    "iam-signing-private",
    "iam-verification-public",
    "groups-signing-private",
    "groups-verification-public",
)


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
    key_present = [
        inspect_namespaced(plan, tools, run, "pvc", name, namespace)
        for name in KEY_CLAIMS
    ]
    state = PersistenceState(
        ready=inspect_namespaced(plan, tools, run, "configmap", "sharewise-ready", namespace),
        pvc=inspect_namespaced(plan, tools, run, "pvc", "postgres-data", namespace),
        postgres_secret=inspect_namespaced(plan, tools, run, "secret", "sharewise-db-postgres", namespace),
        backend_secret=inspect_namespaced(plan, tools, run, "secret", "sharewise-db-backend", namespace),
        keys=all(key_present),
    )
    if any(key_present):
        state.established = True
        state.keys = all(key_present)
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


def _ensure_local_secrets(
    plan: Mapping[str, object],
    tools: Mapping[str, str],
    run: Execute,
) -> None:
    ns = str(plan["developer_namespace"])
    checkout = Path(str(plan["checkout"]))
    state = Path(str(plan["state_dir"]))
    namespace_file = checkout / "deploy" / "cluster" / "base" / "namespace.yaml"
    _kubectl(plan, tools, run, ["apply", "-f", str(namespace_file)])
    assets = state / "assets"
    generate = checkout / "deploy" / "scripts" / "generate-assets.sh"
    _prepare_application_tls(assets, str(plan["application_host"]), generate, run)
    kube = ["--kubeconfig", str(plan["kubeconfig"])]
    state = persistence_state(plan, tools, run, ns)
    if state.established and not state.pvc:
        raise ClusterError(
            "Established deployment is missing postgres-data; refusing to initialize an empty database. "
            "Restore the volume or run k3d.sh destroy --yes to reset database data, credentials and signing keys."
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
                "Run k3d.sh destroy --yes to reset."
            )
        if state.established:
            raise ClusterError(
                "Established deployment is missing sharewise-db-postgres; refusing to generate replacements. "
                "Restore the secret or run k3d.sh destroy --yes."
            )
        _require_ok(
            run([
                tools["kubectl"], *kube, "create", "secret", "generic", "sharewise-db-postgres",
                "-n", ns,
                "--from-file", str(assets / "secrets" / "postgres_admin_password"),
                "--from-file", str(assets / "secrets" / "sharewise.database.app-password"),
                "--from-file", str(assets / "secrets" / "sharewise.database.migrator-password"),
            ]),
            "create sharewise-db-postgres secret",
        )
    if not state.backend_secret:
        if state.postgres_secret:
            _recreate_backend_secret_from_postgres(plan, tools, run, ns)
        elif state.established:
            raise ClusterError(
                "Established deployment is missing sharewise-db-backend and sharewise-db-postgres; "
                "restore credentials or run k3d.sh destroy --yes."
            )
        else:
            _require_ok(
                run([
                    tools["kubectl"], *kube, "create", "secret", "generic", "sharewise-db-backend",
                    "-n", ns,
                    "--from-file", str(assets / "secrets" / "sharewise.database.app-password"),
                    "--from-file", str(assets / "secrets" / "sharewise.database.migrator-password"),
                ]),
                "create sharewise-db-backend secret",
            )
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
    shutil.copytree(checkout / "deploy" / "cluster", dest)
    kustomization = dest / "overlays" / "local" / "kustomization.yaml"
    text = kustomization.read_text(encoding="utf-8")
    text = text.replace("newTag: dev", f"newTag: {build_id}")
    state = persistence_state(plan, tools, run, ns)
    if state.established:
        text = text.replace("key-mode=generate-if-absent", "key-mode=require-existing")
        if not state.keys:
            raise ClusterError(
                "Established deployment is missing signing-key volumes; refusing to generate replacement keys. "
                "Restore the volumes or run k3d.sh destroy --yes."
            )
    kustomization.write_text(text, encoding="utf-8")
    for job in ("iam-key-init", "groups-key-init"):
        run([
            tools["kubectl"],
            "--kubeconfig",
            str(plan["kubeconfig"]),
            "delete",
            "job",
            job,
            "-n",
            ns,
            "--ignore-not-found=true",
            "--wait=true",
        ])
    progress("Deploying the modulith")
    _kubectl(plan, tools, run, ["apply", "-k", str(dest / "overlays" / "local")])
    for job in ("iam-key-init", "groups-key-init"):
        _kubectl(
            plan,
            tools,
            run,
            ["wait", "--for=condition=complete", f"job/{job}", "-n", ns, "--timeout=180s"],
        )
    for name in ("postgres", "backend", "frontend"):
        _kubectl(
            plan,
            tools,
            run,
            ["rollout", "status", f"deployment/{name}", "-n", ns, "--timeout=300s"],
        )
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
    _require_ok(
        run([
            tools["kubectl"],
            "--kubeconfig",
            str(plan["kubeconfig"]),
            "patch",
            "configmap",
            "sharewise-init",
            "-n",
            ns,
            "-p",
            '{"data":{"key-mode":"require-existing"}}',
        ]),
        "patch sharewise-init to require-existing",
    )

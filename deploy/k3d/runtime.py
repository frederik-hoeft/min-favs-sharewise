"""Process, tool and kubectl adapters for the local k3d launcher."""

from __future__ import annotations

import os
import shutil
import stat
import subprocess
import sys
from collections.abc import Callable, Mapping, Sequence
from pathlib import Path

DEFAULT_SOCKET = "unix:///var/run/docker.sock"


class ClusterError(RuntimeError):
    """A cluster command cannot proceed."""

    def __init__(self, message: str, *, claimed: bool = False) -> None:
        super().__init__(message)
        self.claimed = claimed


Execute = Callable[[Sequence[str]], subprocess.CompletedProcess[str]]


def docker_socket_path(environ: Mapping[str, str]) -> Path:
    host = environ.get("DOCKER_HOST", DEFAULT_SOCKET)
    if host.startswith("unix://"):
        return Path(host[len("unix://"):])
    raise ClusterError(
        "The local k3d launcher requires a Unix Docker socket; "
        f"DOCKER_HOST is {host}"
    )


def require_docker_socket(environ: Mapping[str, str]) -> Path:
    path = docker_socket_path(environ)
    if not path.exists():
        raise ClusterError(
            f"Docker socket not found at {path}. Start Docker Desktop and "
            "open this repository in the Dev Container."
        )
    mode = path.stat().st_mode
    if not stat.S_ISSOCK(mode):
        raise ClusterError(f"Docker socket path is not a socket: {path}")
    return path


def tool_path(name: str, environ: Mapping[str, str]) -> str:
    env_key = {"docker": "CONTAINER_CLI", "k3d": "K3D_BIN", "kubectl": "KUBECTL_BIN"}[name]
    override = environ.get(env_key)
    if override:
        return override
    found = shutil.which(name)
    if not found:
        raise ClusterError(f"Missing {name} on PATH")
    return found


def execute(argv: Sequence[str]) -> subprocess.CompletedProcess[str]:
    return subprocess.run(list(argv), check=False, capture_output=True, text=True)


def progress(message: str) -> None:
    print(message, file=sys.stderr, flush=True)


def invoke(
    run: Execute,
    argv: Sequence[str],
    *,
    stream: bool = False,
) -> subprocess.CompletedProcess[str]:
    """Run a command. Long-lived live steps inherit the terminal instead of capturing."""
    if stream and run is execute:
        progress("+ " + " ".join(str(part) for part in argv))
        completed = subprocess.run(list(argv), check=False)
        return subprocess.CompletedProcess(list(argv), completed.returncode, "", "")
    return run(argv)


def require_tool_versions(
    plan: Mapping[str, object],
    environ: Mapping[str, str],
    run: Execute,
) -> dict[str, str]:
    docker = tool_path("docker", environ)
    k3d = tool_path("k3d", environ)
    kubectl = tool_path("kubectl", environ)
    k3d_out = _require_ok(run([k3d, "version"]), "k3d version")
    if str(plan["k3d_version"]) not in k3d_out:
        raise ClusterError(
            f"k3d on PATH is not {plan['k3d_version']}: {k3d_out.strip()}"
        )
    kubectl_out = _require_ok(
        run([kubectl, "version", "--client=true", "--output=json"]),
        "kubectl version",
    )
    if str(plan["kubectl_version"]) not in kubectl_out:
        raise ClusterError(
            f"kubectl on PATH is not {plan['kubectl_version']}"
        )
    return {"docker": docker, "k3d": k3d, "kubectl": kubectl}


LAUNCHER_IMAGE_NAMES = (
    "probe-server",
    "probe-client",
    "postgres",
    "iam-key-init",
    "backend",
    "frontend",
)


def unique_image_refs(
    plan: Mapping[str, object],
    tag: str,
    extra: Sequence[str] = (),
) -> list[str]:
    """Launcher-owned unique tags, including per-run -staged names."""
    if not tag or tag == "dev":
        return []
    registry = str(plan.get("image_registry", "dev.sharewise.local"))
    names: list[str] = []
    images = plan.get("images")
    if isinstance(images, list) and images:
        for image in images:
            if isinstance(image, Mapping) and image.get("name"):
                names.append(str(image["name"]))
    if not names:
        names = list(LAUNCHER_IMAGE_NAMES)
    refs: list[str] = [f"{registry}/{name}:{tag}" for name in names]
    for item in extra:
        if item and not str(item).endswith(":dev"):
            refs.append(str(item))
    expanded: list[str] = []
    for ref in refs:
        expanded.append(ref)
        if not ref.endswith("-staged"):
            expanded.append(f"{ref}-staged")
    return expanded


def remove_image_tags(
    tools: Mapping[str, str],
    run: Execute,
    refs: Sequence[str],
) -> None:
    """Best-effort removal of unique local tags. Does not prune unused layers globally."""
    for ref in refs:
        if not ref or str(ref).endswith(":dev"):
            continue
        run([tools["docker"], "rmi", str(ref)])


def _require_ok(result: subprocess.CompletedProcess[str], label: str) -> str:
    if result.returncode != 0:
        detail = (result.stderr or result.stdout).strip() or f"exit {result.returncode}"
        raise ClusterError(f"{label} failed: {detail}")
    return result.stdout + result.stderr



def _write_private_text(path: Path, text: str) -> None:
    path.parent.mkdir(parents=True, exist_ok=True)
    os.chmod(path.parent, 0o700)
    fd = os.open(path, os.O_WRONLY | os.O_CREAT | os.O_TRUNC, 0o600)
    with os.fdopen(fd, "w", encoding="utf-8") as handle:
        handle.write(text)
    os.chmod(path, 0o600)


def inspect_namespaced(
    plan: Mapping[str, object],
    tools: Mapping[str, str],
    run: Execute,
    kind: str,
    name: str,
    namespace: str | None,
) -> bool:
    """True if the object exists, False if it is NotFound. Other errors refuse."""
    argv = [
        tools["kubectl"],
        "--kubeconfig",
        str(plan["kubeconfig"]),
        "get",
        kind,
        name,
    ]
    if namespace is not None:
        argv.extend(["-n", namespace])
    result = run(argv)
    if result.returncode == 0:
        return True
    detail = (result.stderr or result.stdout).strip()
    lowered = detail.lower()
    if "notfound" in lowered or "not found" in lowered:
        return False
    raise ClusterError(f"Cannot inspect {kind}/{name} in {namespace}: {detail or f'exit {result.returncode}'}")


def _kubectl(
    plan: Mapping[str, object],
    tools: Mapping[str, str],
    run: Execute,
    args: Sequence[str],
) -> str:
    return _require_ok(
        run([tools["kubectl"], "--kubeconfig", str(plan["kubeconfig"]), *args]),
        "kubectl",
    )


def _kubectl_apply_text(
    plan: Mapping[str, object],
    tools: Mapping[str, str],
    run: Execute,
    yaml_text: str,
    label: str,
) -> str:
    argv = [tools["kubectl"], "--kubeconfig", str(plan["kubeconfig"]), "apply", "-f", "-"]
    if run is execute:
        completed = subprocess.run(
            argv, input=yaml_text, text=True, capture_output=True, check=False,
        )
        return _require_ok(completed, label)
    path = Path(str(plan["state_dir"])) / ".apply-stdin.yaml"
    _write_private_text(path, yaml_text)
    try:
        return _kubectl(plan, tools, run, ["apply", "-f", str(path)])
    finally:
        path.unlink(missing_ok=True)

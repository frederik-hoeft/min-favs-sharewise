#!/usr/bin/env python3
"""Run local k3d cluster commands from a launch plan.

Launch decisions stay in launch.py. This module talks to the Docker socket,
k3d and kubectl, and refuses to do so when the socket is missing.
"""

from __future__ import annotations

import os
import shutil
import stat
import subprocess
import sys
import uuid
from collections.abc import Callable, Mapping, Sequence
from pathlib import Path

_K3D = Path(__file__).resolve().parent
if str(_K3D) not in sys.path:
    sys.path.insert(0, str(_K3D))

from launch import LaunchError, build_parser, plan_from_args  # noqa: E402

DEFAULT_SOCKET = "unix:///var/run/docker.sock"


class ClusterError(RuntimeError):
    """A cluster command cannot proceed."""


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


def _require_ok(result: subprocess.CompletedProcess[str], label: str) -> str:
    if result.returncode != 0:
        detail = (result.stderr or result.stdout).strip() or f"exit {result.returncode}"
        raise ClusterError(f"{label} failed: {detail}")
    return result.stdout + result.stderr


def k3d_config_text(plan: Mapping[str, object]) -> str:
    bindings = plan["host_bindings"]
    if not isinstance(bindings, Mapping):
        raise ClusterError("Launch plan is missing host bindings")
    api = str(bindings["api"])
    host_ip, host_port = api.split(":", 1)
    registry = f"k3d-{plan['registry_name']}"
    update_kubeconfig = "true" if plan["kubeconfig_update_default"] else "false"
    switch_context = "true" if plan["kubeconfig_switch_context"] else "false"
    extra_args = _k3s_extra_args_yaml(plan)
    return (
        "apiVersion: k3d.io/v1alpha5\n"
        "kind: Simple\n"
        "metadata:\n"
        f"  name: {plan['cluster']}\n"
        f"servers: {plan['servers']}\n"
        f"agents: {plan['agents']}\n"
        "kubeAPI:\n"
        f"  hostIP: {host_ip}\n"
        f"  hostPort: \"{host_port}\"\n"
        f"image: {plan['k3s_image']}\n"
        "registries:\n"
        "  use:\n"
        f"    - {registry}:5000\n"
        "  config: |\n"
        "    mirrors:\n"
        f"      \"{plan['image_registry']}\":\n"
        "        endpoint:\n"
        f"          - http://{registry}:5000\n"
        "options:\n"
        "  kubeconfig:\n"
        f"    updateDefaultKubeconfig: {update_kubeconfig}\n"
        f"    switchCurrentContext: {switch_context}\n"
        "  k3s:\n"
        "    extraArgs:\n"
        f"{extra_args}"
    )


def _k3s_extra_args_yaml(plan: Mapping[str, object]) -> str:
    items = plan.get("k3s_args", [])
    if not isinstance(items, list) or not items:
        raise ClusterError("Launch plan is missing k3s extra args")
    lines: list[str] = []
    for item in items:
        text = str(item)
        if "@" not in text:
            raise ClusterError(f"Invalid k3s extra arg: {text}")
        arg, filt = text.rsplit("@", 1)
        lines.append(f"      - arg: {arg}\n        nodeFilters:\n          - {filt}\n")
    return "".join(lines)


def run_plan(
    plan: Mapping[str, object],
    *,
    environ: Mapping[str, str],
    run: Execute = execute,
) -> None:
    socket_path = require_docker_socket(environ)
    tools = require_tool_versions(plan, environ, run)
    command = str(plan["command"])
    if command == "up":
        _up(plan, tools, run, socket_path)
    elif command == "down":
        _require_ok(run([tools["k3d"], "cluster", "stop", str(plan["cluster"])]), "k3d cluster stop")
    elif command == "destroy":
        _require_ok(run([tools["k3d"], "cluster", "delete", str(plan["cluster"])]), "k3d cluster delete")
        run([tools["k3d"], "registry", "delete", f"k3d-{plan['registry_name']}"])
        kubeconfig = Path(str(plan["kubeconfig"]))
        if kubeconfig.exists():
            kubeconfig.unlink()
    elif command == "status":
        sys.stdout.write(_kubectl(plan, tools, run, ["get", "nodes", "-o", "wide"]))
        sys.stdout.write(_kubectl(plan, tools, run, ["get", "pods", "-n", str(plan["probe_namespace"]), "-o", "wide"]))
    elif command == "logs":
        sys.stdout.write(_kubectl(
            plan,
            tools,
            run,
            ["logs", "-n", str(plan["probe_namespace"]), "-l", "app.kubernetes.io/part-of=sharewise-probes", "--all-containers=true"],
        ))
    else:
        raise ClusterError(f"Unsupported command: {command}")


def _up(plan: Mapping[str, object], tools: Mapping[str, str], run: Execute, socket_path: Path) -> None:
    state = Path(str(plan["state_dir"]))
    state.mkdir(parents=True, exist_ok=True)
    config_path = state / "k3d.yaml"
    config_path.write_text(k3d_config_text(plan), encoding="utf-8")
    _ensure_registry(plan, tools, run, socket_path)
    cluster = str(plan["cluster"])
    listed = _require_ok(run([tools["k3d"], "cluster", "list", "--no-headers"]), "k3d cluster list")
    names = {line.split()[0] for line in listed.splitlines() if line.strip()}
    if cluster in names:
        _require_ok(run([tools["k3d"], "cluster", "start", cluster]), "k3d cluster start")
    else:
        _require_ok(
            run([tools["k3d"], "cluster", "create", "--config", str(config_path)]),
            "k3d cluster create",
        )
    _write_kubeconfig(plan, tools, run)
    build_id = _build_images(plan, tools, run)
    _apply_probes(plan, tools, run, build_id)
    namespace = str(plan["probe_namespace"])
    _kubectl(
        plan,
        tools,
        run,
        ["wait", "--for=condition=Ready", "pod", "-n", namespace, "--all", "--timeout=120s"],
    )
    _require_running_build(plan, tools, run, build_id)


def _ensure_registry(
    plan: Mapping[str, object],
    tools: Mapping[str, str],
    run: Execute,
    socket_path: Path,
) -> None:
    name = str(plan["registry_name"])
    listed = _require_ok(run([tools["k3d"], "registry", "list", "--no-headers"]), "k3d registry list")
    names = {line.split()[0] for line in listed.splitlines() if line.strip()}
    container = f"k3d-{name}"
    if name in names or container in names:
        return
    bindings = plan["host_bindings"]
    if not isinstance(bindings, Mapping):
        raise ClusterError("Launch plan is missing host bindings")
    _require_ok(
        run([
            tools["k3d"],
            "registry",
            "create",
            name,
            "--image",
            str(plan["registry_image"]),
            "--volume",
            f"{socket_path}:/var/run/docker.sock",
            "--port",
            str(bindings["registry"]),
        ]),
        "k3d registry create",
    )


def _write_kubeconfig(plan: Mapping[str, object], tools: Mapping[str, str], run: Execute) -> None:
    kubeconfig = Path(str(plan["kubeconfig"]))
    raw = _require_ok(
        run([tools["k3d"], "kubeconfig", "get", str(plan["cluster"])]),
        "k3d kubeconfig get",
    )
    kubeconfig.write_text(raw, encoding="utf-8")
    _require_ok(
        run([
            tools["kubectl"],
            "--kubeconfig",
            str(kubeconfig),
            "config",
            "set-cluster",
            f"k3d-{plan['cluster']}",
            f"--server={plan['api_url']}",
        ]),
        "kubectl config set-cluster",
    )


def _build_images(plan: Mapping[str, object], tools: Mapping[str, str], run: Execute) -> str:
    images = plan["images"]
    if not isinstance(images, list):
        raise ClusterError("Launch plan is missing images")
    build_id = os.environ.get("SHAREWISE_K3D_BUILD_ID") or uuid.uuid4().hex
    for image in images:
        if not isinstance(image, Mapping):
            raise ClusterError("Launch plan image entry is invalid")
        reference = str(image["reference"])
        staged = f"{reference}-staged"
        result = run([
            tools["docker"],
            "build",
            "--pull=false",
            "-f",
            str(image["dockerfile_path"]),
            "-t",
            staged,
            "--build-arg",
            f"BUILD_ID={build_id}",
            str(image["context_path"]),
        ])
        if result.returncode != 0:
            detail = (result.stderr or result.stdout).strip() or "docker build failed"
            raise ClusterError(
                f"Refusing to deploy {image['name']}: build failed ({detail})"
            )
        unique = f"{reference.rsplit(':', 1)[0]}:{build_id}"
        _require_ok(run([tools["docker"], "tag", staged, reference]), "docker tag")
        _require_ok(run([tools["docker"], "tag", staged, unique]), "docker tag")
    return build_id


def _require_running_build(
    plan: Mapping[str, object],
    tools: Mapping[str, str],
    run: Execute,
    build_id: str,
) -> None:
    observed = _kubectl(
        plan,
        tools,
        run,
        [
            "exec",
            "deploy/probe-server",
            "-n",
            str(plan["probe_namespace"]),
            "--",
            "python3",
            "-c",
            "import urllib.request; print(urllib.request.urlopen('http://127.0.0.1:8080/build').read().decode())",
        ],
    ).strip()
    if observed != build_id:
        raise ClusterError(
            f"Running probe-server build is {observed!r}, expected {build_id!r}"
        )


def _apply_probes(
    plan: Mapping[str, object],
    tools: Mapping[str, str],
    run: Execute,
    build_id: str,
) -> None:
    manifest = Path(str(plan["probes_manifest"]))
    if not manifest.is_file():
        raise ClusterError(f"Probe manifests not found: {manifest}")
    rendered = manifest.read_text(encoding="utf-8")
    images = plan["images"]
    if not isinstance(images, list):
        raise ClusterError("Launch plan is missing images")
    for image in images:
        if not isinstance(image, Mapping):
            raise ClusterError("Launch plan image entry is invalid")
        reference = str(image["reference"])
        unique = f"{reference.rsplit(':', 1)[0]}:{build_id}"
        rendered = rendered.replace(reference, unique)
    rendered_path = Path(str(plan["state_dir"])) / "probes.yaml"
    rendered_path.write_text(rendered, encoding="utf-8")
    _kubectl(plan, tools, run, ["apply", "-f", str(rendered_path)])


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


def main(argv: Sequence[str] | None = None) -> int:
    parser = build_parser()
    parser.description = "Run ShareWise local k3d cluster commands"
    try:
        args = parser.parse_args(argv)
        document = plan_from_args(args)
        run_plan(document, environ=os.environ)
    except LaunchError as error:
        print(error, file=sys.stderr)
        return 2
    except ClusterError as error:
        print(error, file=sys.stderr)
        return 1
    return 0


if __name__ == "__main__":
    sys.exit(main())

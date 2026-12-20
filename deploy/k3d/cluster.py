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

from launch import (  # noqa: E402
    LaunchError,
    SMOKE_ENTRYPOINT_HTTP,
    SMOKE_ENTRYPOINT_HTTPS,
    build_parser,
    plan_from_args,
)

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
        "ports:\n"
        f"  - port: {bindings['developer_http']}:80\n"
        "    nodeFilters:\n"
        "      - loadbalancer\n"
        f"  - port: {bindings['developer_https']}:443\n"
        "    nodeFilters:\n"
        "      - loadbalancer\n"
        f"  - port: {bindings['disposable_http']}:{SMOKE_ENTRYPOINT_HTTP}\n"
        "    nodeFilters:\n"
        "      - loadbalancer\n"
        f"  - port: {bindings['disposable_https']}:{SMOKE_ENTRYPOINT_HTTPS}\n"
        "    nodeFilters:\n"
        "      - loadbalancer\n"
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
        progress(f"Stopping cluster {plan['cluster']}")
        _require_ok(run([tools["k3d"], "cluster", "stop", str(plan["cluster"])]), "k3d cluster stop")
    elif command == "destroy":
        _require_ok(run([tools["k3d"], "cluster", "delete", str(plan["cluster"])]), "k3d cluster delete")
        run([tools["k3d"], "registry", "delete", f"k3d-{plan['registry_name']}"])
        kubeconfig = Path(str(plan["kubeconfig"]))
        if kubeconfig.exists():
            kubeconfig.unlink()
    elif command == "status":
        _status(plan, tools, run)
    elif command == "logs":
        sys.stdout.write(_kubectl(
            plan,
            tools,
            run,
            ["logs", "-n", str(plan["probe_namespace"]), "-l", "app.kubernetes.io/part-of=sharewise-probes", "--all-containers=true"],
        ))
        sys.stdout.write(_kubectl(
            plan,
            tools,
            run,
            ["logs", "-n", str(plan["developer_namespace"]), "-l", "app.kubernetes.io/part-of=sharewise", "--all-containers=true", "--tail=50"],
        ))
    else:
        raise ClusterError(f"Unsupported command: {command}")


def describe_published_ports(
    plan: Mapping[str, object],
    published: str,
) -> list[str]:
    """Label load-balancer bindings for the operator snapshot."""
    roles = {
        "80": f"developer HTTP redirect to {plan['developer_iam_issuer']}",
        "443": f"developer HTTPS {plan['developer_iam_issuer']}",
        "6443": f"Kubernetes API {plan['api_url']}",
        str(plan["smoke_entrypoint_http"]): (
            f"disposable HTTP redirect to {plan['disposable_iam_issuer']} "
            "(smoke/bench; empty unless a run is retained)"
        ),
        str(plan["smoke_entrypoint_https"]): (
            f"disposable HTTPS {plan['disposable_iam_issuer']} "
            "(smoke/bench; empty unless a run is retained)"
        ),
    }
    lines: list[str] = []
    for raw in published.splitlines():
        text = raw.strip()
        if not text or "->" not in text:
            continue
        left, right = text.split("->", 1)
        container_port = left.split("/", 1)[0].strip()
        host = right.strip()
        role = roles.get(container_port, "other")
        lines.append(f"  {host:22}  container {container_port:<5}  {role}")
    return lines


def _namespace_present(
    plan: Mapping[str, object],
    tools: Mapping[str, str],
    run: Execute,
    namespace: str,
) -> bool:
    result = run([
        tools["kubectl"],
        "--kubeconfig",
        str(plan["kubeconfig"]),
        "get",
        "namespace",
        namespace,
    ])
    return result.returncode == 0


def _status(plan: Mapping[str, object], tools: Mapping[str, str], run: Execute) -> None:
    sys.stdout.write(f"Cluster {plan['cluster']}\n")
    sys.stdout.write(_kubectl(plan, tools, run, ["get", "nodes", "-o", "wide"]))
    sys.stdout.write(f"\nApp origin   {plan['developer_iam_issuer']}\n")
    sys.stdout.write(f"Kubeconfig   {plan['kubeconfig']}\n")
    lb = f"k3d-{plan['cluster']}-serverlb"
    published = run([tools["docker"], "port", lb])
    sys.stdout.write("\nHost ports\n")
    if published.returncode == 0 and published.stdout.strip():
        annotated = describe_published_ports(plan, published.stdout)
        sys.stdout.write("\n".join(annotated) + ("\n" if annotated else published.stdout))
    else:
        sys.stdout.write("  (none)\n")
    namespaces = [
        str(plan["probe_namespace"]),
        str(plan["developer_namespace"]),
        str(plan["disposable_namespace"]),
        str(plan["disposable_client_namespace"]),
    ]
    sys.stdout.write("\nWorkloads (current pods)\n")
    for namespace in namespaces:
        if not _namespace_present(plan, tools, run, namespace):
            if namespace in {
                str(plan["disposable_namespace"]),
                str(plan["disposable_client_namespace"]),
            }:
                sys.stdout.write(f"  {namespace}: none (no retained smoke/bench run)\n")
            continue
        pods = _kubectl(
            plan, tools, run,
            ["get", "pods", "-n", namespace, "--no-headers"],
        )
        sys.stdout.write(f"  {namespace}\n")
        body = [line for line in pods.splitlines() if line.strip()]
        if not body:
            sys.stdout.write("    (no pods)\n")
            continue
        for line in body:
            sys.stdout.write(f"    {line}\n")
    sys.stdout.write(
        "\nEvents are a Kubernetes history log, not live process state. "
        "Inspect them with:\n"
        f"  kubectl --kubeconfig {plan['kubeconfig']} get events -n "
        f"{plan['developer_namespace']} --sort-by=.lastTimestamp\n"
    )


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
        progress(f"Starting cluster {cluster}")
        _require_ok(
            invoke(run, [tools["k3d"], "cluster", "start", cluster], stream=True),
            "k3d cluster start",
        )
    else:
        progress(f"Creating cluster {cluster}")
        _require_ok(
            invoke(run, [tools["k3d"], "cluster", "create", "--config", str(config_path)], stream=True),
            "k3d cluster create",
        )
    _write_kubeconfig(plan, tools, run)
    build_id = _build_images(plan, tools, run)
    _apply_probes(plan, tools, run, build_id)
    namespace = str(plan["probe_namespace"])
    progress("Waiting for probe rollouts")
    for name in ("probe-server", "probe-client"):
        _kubectl(
            plan,
            tools,
            run,
            ["rollout", "status", f"deployment/{name}", "-n", namespace, "--timeout=120s"],
        )
    _require_running_build(plan, tools, run, build_id)
    _ensure_ingress_ports(plan, tools, run)
    _ensure_traefik_disposable_ports(plan, tools, run)
    _ensure_local_secrets(plan, tools, run)
    _apply_modulith(plan, tools, run, build_id)
    progress(f"Cluster ready at {plan['developer_iam_issuer']}")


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
        build_cmd = [
            tools["docker"],
            "build",
            "--pull=false",
            "-f",
            str(image["dockerfile_path"]),
            "-t",
            staged,
        ]
        target = image.get("target")
        if target:
            build_cmd.extend(["--target", str(target)])
        build_cmd.extend(["--build-arg", f"BUILD_ID={build_id}", str(image["context_path"])])
        progress(f"Building {image['name']}")
        result = invoke(run, build_cmd, stream=True)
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
    namespace = str(plan["probe_namespace"])
    image = _kubectl(
        plan,
        tools,
        run,
        [
            "get",
            "deploy",
            "probe-server",
            "-n",
            namespace,
            "-o",
            "jsonpath={.spec.template.spec.containers[0].image}",
        ],
    ).strip()
    if not image.endswith(f":{build_id}"):
        raise ClusterError(
            f"probe-server image is {image!r}, expected tag {build_id!r}"
        )
    observed = _kubectl(
        plan,
        tools,
        run,
        [
            "exec",
            "deploy/probe-server",
            "-n",
            namespace,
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
    progress("Applying probes")
    _kubectl(plan, tools, run, ["apply", "-f", str(rendered_path)])


def _ensure_ingress_ports(
    plan: Mapping[str, object],
    tools: Mapping[str, str],
    run: Execute,
) -> None:
    bindings = plan["host_bindings"]
    if not isinstance(bindings, Mapping):
        raise ClusterError("Launch plan is missing host bindings")
    lb = f"k3d-{plan['cluster']}-serverlb"
    published = run([tools["docker"], "port", lb])
    ports_text = published.stdout + published.stderr
    wanted = (
        (str(bindings["developer_http"]).rsplit(":", 1)[-1], f"{bindings['developer_http']}:80"),
        (str(bindings["developer_https"]).rsplit(":", 1)[-1], f"{bindings['developer_https']}:443"),
        (
            str(bindings["disposable_http"]).rsplit(":", 1)[-1],
            f"{bindings['disposable_http']}:{SMOKE_ENTRYPOINT_HTTP}",
        ),
        (
            str(bindings["disposable_https"]).rsplit(":", 1)[-1],
            f"{bindings['disposable_https']}:{SMOKE_ENTRYPOINT_HTTPS}",
        ),
    )
    for host_port, mapping in wanted:
        if host_port in ports_text:
            continue
        _require_ok(
            run([tools["k3d"], "node", "edit", lb, "--port-add", mapping]),
            f"k3d node edit {mapping}",
        )


def _ensure_traefik_disposable_ports(
    plan: Mapping[str, object],
    tools: Mapping[str, str],
    run: Execute,
) -> None:
    checkout = Path(str(plan["checkout"]))
    config = checkout / "deploy" / "k3d" / "traefik-disposable-ports.yaml"
    if not config.is_file():
        raise ClusterError(f"Traefik disposable port config not found: {config}")
    _kubectl(plan, tools, run, ["apply", "-f", str(config)])
    _kubectl(
        plan,
        tools,
        run,
        ["-n", "kube-system", "rollout", "status", "deployment/traefik", "--timeout=180s"],
    )


def _tls_covers_host(cert: Path, host: str) -> bool:
    if not cert.is_file():
        return False
    check = subprocess.run(
        ["openssl", "x509", "-in", str(cert), "-noout", "-checkhost", host],
        check=False, capture_output=True, text=True,
    )
    return check.returncode == 0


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
    path = Path(str(plan["state_dir"])) / f"{namespace}-sharewise-tls.yaml"
    path.write_text(rendered, encoding="utf-8")
    _kubectl(plan, tools, run, ["apply", "-f", str(path)])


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
    postgres_secret = run([
        tools["kubectl"], *kube, "get", "secret", "sharewise-db-postgres", "-n", ns,
    ])
    backend_secret = run([
        tools["kubectl"], *kube, "get", "secret", "sharewise-db-backend", "-n", ns,
    ])
    pvc_get = run([
        tools["kubectl"], *kube, "get", "pvc", "postgres-data", "-n", ns,
    ])
    if postgres_secret.returncode != 0:
        if pvc_get.returncode == 0:
            raise ClusterError(
                "PostgreSQL data exists without sharewise-db-postgres credentials; refusing to generate replacements"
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
    if backend_secret.returncode != 0:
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
    ready = run([
        tools["kubectl"],
        "--kubeconfig",
        str(plan["kubeconfig"]),
        "get",
        "configmap",
        "sharewise-ready",
        "-n",
        ns,
    ])
    if ready.returncode == 0:
        text = text.replace("key-mode=generate-if-absent", "key-mode=require-existing")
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
    except BrokenPipeError:
        try:
            sys.stdout.close()
        except BrokenPipeError:
            pass
        return 0
    except ClusterError as error:
        print(error, file=sys.stderr)
        return 1
    return 0


if __name__ == "__main__":
    sys.exit(main())

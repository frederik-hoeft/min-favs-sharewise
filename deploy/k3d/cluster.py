#!/usr/bin/env python3
"""Run local k3d cluster commands from a launch plan.

Launch decisions stay in launch.py. Cluster lifecycle lives here; process
adapters are in runtime.py and application state in appstate.py.
"""

from __future__ import annotations

import os
import shutil
import sys
import time
import uuid
from collections.abc import Callable, Mapping, Sequence
from pathlib import Path

_K3D = Path(__file__).resolve().parent
if str(_K3D) not in sys.path:
    sys.path.insert(0, str(_K3D))

from appstate import (  # noqa: E402
    _apply_modulith,
    _ensure_local_secrets,
    _recreate_backend_secret_from_postgres,
    persistence_state,
)
from infra import cluster_dir  # noqa: E402
from monitoring import (  # noqa: E402
    MONITORING_OPERATIONAL_ERRORS,
    describe_monitoring,
    ensure_monitoring,
    print_grafana_login,
)
from pki import ensure_cert_manager  # noqa: E402
from traefik import apply_traefik_config  # noqa: E402
from launch import (  # noqa: E402
    LaunchError,
    GRAFANA_ENTRYPOINT_HTTP,
    SMOKE_ENTRYPOINT_HTTP,
    SMOKE_ENTRYPOINT_HTTPS,
    build_parser,
    plan_from_args,
)
from runtime import (  # noqa: E402
    ClusterError,
    Execute,
    _kubectl,
    _require_ok,
    _write_private_text,
    execute,
    inspect_namespaced,
    invoke,
    progress,
    remove_image_tags,
    require_docker_socket,
    require_tool_versions,
    unique_image_refs,
)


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
    # Mirror only working-tree names. docker.io (official postgres, K3s) stays
    # on its default registry endpoint.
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
        f"  - port: {bindings['grafana_http']}:{GRAFANA_ENTRYPOINT_HTTP}\n"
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
        _up(plan, tools, run, socket_path, environ)
    elif command == "down":
        progress(f"Stopping cluster {plan['cluster']}")
        _require_ok(run([tools["k3d"], "cluster", "stop", str(plan["cluster"])]), "k3d cluster stop")
        _stop_registry(plan, tools, run)
    elif command == "destroy":
        _require_ok(run([tools["k3d"], "cluster", "delete", str(plan["cluster"])]), "k3d cluster delete")
        run([tools["k3d"], "registry", "delete", f"k3d-{plan['registry_name']}"])
        kubeconfig = Path(str(plan["kubeconfig"]))
        if kubeconfig.exists():
            kubeconfig.unlink()
        secrets = Path(str(plan["state_dir"])) / "assets" / "secrets"
        if secrets.exists():
            shutil.rmtree(secrets)
        _gc_recorded_image_tags(plan, tools, run)
    elif command == "status":
        _status(plan, tools, run)
    elif command == "grafana":
        print_grafana_login(plan, tools, run)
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
        str(plan["grafana_entrypoint_http"]): f"Grafana {plan['grafana_origin']}",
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
    sys.stdout.write(f"Grafana      {plan['grafana_origin']}\n")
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
    sys.stdout.write("\n")
    sys.stdout.write(describe_monitoring(plan, tools, run))
    sys.stdout.write(
        "\nEvents are a Kubernetes history log, not live process state. "
        "Inspect them with:\n"
        f"  kubectl --kubeconfig {plan['kubeconfig']} get events -n "
        f"{plan['developer_namespace']} --sort-by=.lastTimestamp\n"
    )


def _cluster_exists(
    plan: Mapping[str, object],
    tools: Mapping[str, str],
    run: Execute,
) -> bool:
    listed = _require_ok(run([tools["k3d"], "cluster", "list", "--no-headers"]), "k3d cluster list")
    names = {line.split()[0] for line in listed.splitlines() if line.strip()}
    return str(plan["cluster"]) in names


def _wait_nodes_ready(
    plan: Mapping[str, object],
    tools: Mapping[str, str],
    run: Execute,
    *,
    timeout_seconds: int = 120,
    pause: Callable[[float], None] = time.sleep,
    clock: Callable[[], float] = time.monotonic,
) -> bool:
    """Retry until Ready. kubectl wait fails immediately when the API is down."""
    kubeconfig = Path(str(plan["kubeconfig"]))
    if not kubeconfig.is_file():
        return False
    deadline = clock() + timeout_seconds
    while True:
        remaining = deadline - clock()
        if remaining <= 0:
            return False
        slice_timeout = max(1, min(15, int(remaining)))
        result = run([
            tools["kubectl"],
            "--kubeconfig",
            str(kubeconfig),
            "wait",
            "--for=condition=Ready",
            "nodes",
            "--all",
            f"--timeout={slice_timeout}s",
        ])
        if result.returncode == 0:
            return True
        if remaining <= 1:
            return False
        pause(min(2.0, remaining))


def _start_existing_cluster(
    plan: Mapping[str, object],
    tools: Mapping[str, str],
    run: Execute,
) -> None:
    cluster = str(plan["cluster"])
    progress(f"Starting cluster {cluster}")
    result = invoke(run, [tools["k3d"], "cluster", "start", cluster], stream=True)
    if result.returncode == 0:
        return
    detail = (result.stderr or result.stdout).strip() or f"exit {result.returncode}"
    progress("k3d cluster start returned an error; waiting for Ready nodes")
    if _wait_nodes_ready(plan, tools, run):
        progress("Nodes are Ready after the k3d start race")
        return
    raise ClusterError(f"k3d cluster start failed: {detail}")


def _bring_up_cluster(
    plan: Mapping[str, object],
    tools: Mapping[str, str],
    run: Execute,
    socket_path: Path,
    config_path: Path,
) -> None:
    """Create needs the registry first; start an existing cluster before starting the registry.

    k3d cluster start injects CoreDNS records for every container already on the
    cluster network. Starting the registry first makes that post-start step race
    the server node's restart.
    """
    if _cluster_exists(plan, tools, run):
        if _registry_is_running(plan, tools, run) is True:
            _stop_registry(plan, tools, run)
        _start_existing_cluster(plan, tools, run)
        _ensure_registry(plan, tools, run, socket_path)
        return
    _ensure_registry(plan, tools, run, socket_path)
    progress(f"Creating cluster {plan['cluster']}")
    _require_ok(
        invoke(run, [tools["k3d"], "cluster", "create", "--config", str(config_path)], stream=True),
        "k3d cluster create",
    )


def _up(
    plan: Mapping[str, object],
    tools: Mapping[str, str],
    run: Execute,
    socket_path: Path,
    environ: Mapping[str, str],
) -> None:
    cluster_dir(Path(str(plan["checkout"])), environ=environ)
    state = Path(str(plan["state_dir"]))
    state.mkdir(parents=True, exist_ok=True)
    config_path = state / "k3d.yaml"
    config_path.write_text(k3d_config_text(plan), encoding="utf-8")
    _bring_up_cluster(plan, tools, run, socket_path, config_path)
    _write_kubeconfig(plan, tools, run)
    ensure_cert_manager(plan, tools, run)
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
    apply_traefik_config(
        plan, tools, run, disposable_ports=True, environ=environ
    )
    _ensure_local_secrets(plan, tools, run)
    _apply_modulith(plan, tools, run, build_id)
    try:
        ensure_monitoring(plan, tools, run, environ)
    except MONITORING_OPERATIONAL_ERRORS as error:
        progress(f"Monitoring install failed (application is ready): {error}")
    previous = _read_last_build_id(state)
    if previous and previous != build_id:
        remove_image_tags(tools, run, unique_image_refs(plan, previous))
    _write_last_build_id(state, build_id)
    progress(f"Cluster ready at {plan['developer_iam_issuer']}")


def _last_build_id_path(state: Path) -> Path:
    return state / "last-build-id"


def _read_last_build_id(state: Path) -> str:
    path = _last_build_id_path(state)
    if not path.is_file():
        return ""
    return path.read_text(encoding="utf-8").strip()


def _write_last_build_id(state: Path, build_id: str) -> None:
    _write_private_text(_last_build_id_path(state), build_id + "\n")


def _gc_recorded_image_tags(
    plan: Mapping[str, object],
    tools: Mapping[str, str],
    run: Execute,
) -> None:
    state = Path(str(plan["state_dir"]))
    tags: list[str] = []
    previous = _read_last_build_id(state)
    if previous:
        tags.append(previous)
    runs = state / "runs"
    if runs.is_dir():
        tags.extend(path.name for path in runs.iterdir() if path.is_dir())
    registry = str(plan.get("image_registry", "dev.sharewise.local"))
    for tag in tags:
        extra = (
            f"{registry}/backend:{tag}-fixture",
            f"{registry}/frontend-e2e:{tag}",
            f"{registry}/bench-client:{tag}",
        )
        remove_image_tags(tools, run, unique_image_refs(plan, tag, extra=extra))
    last = _last_build_id_path(state)
    if last.exists():
        last.unlink()


def _registry_container(plan: Mapping[str, object]) -> str:
    return f"k3d-{plan['registry_name']}"


def _docker_object_missing(detail: str) -> bool:
    text = detail.lower()
    return "no such object" in text or "no such container" in text


def _registry_is_running(
    plan: Mapping[str, object],
    tools: Mapping[str, str],
    run: Execute,
) -> bool | None:
    """True if running, False if present but stopped, None if missing."""
    container = _registry_container(plan)
    result = run([
        tools["docker"],
        "inspect",
        "-f",
        "{{.State.Running}}",
        container,
    ])
    if result.returncode == 0:
        return result.stdout.strip().lower() == "true"
    detail = (result.stderr or result.stdout).strip()
    if _docker_object_missing(detail):
        return None
    raise ClusterError(
        f"Cannot inspect registry {container}: {detail or f'exit {result.returncode}'}"
    )


def _ensure_registry(
    plan: Mapping[str, object],
    tools: Mapping[str, str],
    run: Execute,
    socket_path: Path,
) -> None:
    container = _registry_container(plan)
    running = _registry_is_running(plan, tools, run)
    if running is True:
        return
    if running is False:
        progress(f"Starting registry {container}")
        _require_ok(run([tools["docker"], "start", container]), f"docker start {container}")
        if _registry_is_running(plan, tools, run) is not True:
            raise ClusterError(
                f"Registry {container} did not start. Image pulls for "
                f"{plan['image_registry']} will fail."
            )
        return
    name = str(plan["registry_name"])
    bindings = plan["host_bindings"]
    if not isinstance(bindings, Mapping):
        raise ClusterError("Launch plan is missing host bindings")
    progress(f"Creating registry {container}")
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


def _stop_registry(
    plan: Mapping[str, object],
    tools: Mapping[str, str],
    run: Execute,
) -> None:
    container = _registry_container(plan)
    if _registry_is_running(plan, tools, run) is None:
        return
    progress(f"Stopping registry {container}")
    result = run([tools["docker"], "stop", container])
    if result.returncode != 0:
        detail = (result.stderr or result.stdout).strip()
        if _docker_object_missing(detail):
            return
        raise ClusterError(f"docker stop {container} failed: {detail}")


def parse_published_ports(published: str) -> list[tuple[str, str, str]]:
    """Parse `docker port` lines into (host_ip, host_port, container_port) tuples."""
    rows: list[tuple[str, str, str]] = []
    for raw in published.splitlines():
        text = raw.strip()
        if not text or "->" not in text:
            continue
        left, right = text.split("->", 1)
        container_port = left.split("/", 1)[0].strip()
        host = right.strip()
        if ":" not in host:
            raise ClusterError(f"Unrecognized published port: {text}")
        host_ip, host_port = host.rsplit(":", 1)
        rows.append((host_ip, host_port, container_port))
    return rows


def _write_kubeconfig(plan: Mapping[str, object], tools: Mapping[str, str], run: Execute) -> None:
    kubeconfig = Path(str(plan["kubeconfig"]))
    raw = _require_ok(
        run([tools["k3d"], "kubeconfig", "get", str(plan["cluster"])]),
        "k3d kubeconfig get",
    )
    _write_private_text(kubeconfig, raw)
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
    evidence = os.environ.get("SHAREWISE_K3D_BUILD_ID")
    build_id = uuid.uuid4().hex
    if evidence:
        progress(f"Acceptance evidence id {evidence}; rollout tag {build_id}")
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


def ensure_loopback_load_balancer_ports(
    plan: Mapping[str, object],
    tools: Mapping[str, str],
    run: Execute,
    wanted: Sequence[tuple[str, str]],
) -> None:
    """Refuse non-loopback publishes for the required load-balancer mappings."""
    lb = f"k3d-{plan['cluster']}-serverlb"

    def inspect() -> list[tuple[str, str, str]]:
        published = run([tools["docker"], "port", lb])
        if published.returncode != 0:
            detail = (published.stderr or published.stdout).strip() or f"exit {published.returncode}"
            raise ClusterError(f"Cannot inspect load-balancer ports on {lb}: {detail}")
        return parse_published_ports(published.stdout)

    rows = inspect()
    for host_spec, container_port in wanted:
        host_ip, host_port = host_spec.rsplit(":", 1)
        matching = [row for row in rows if row[2] == container_port]
        if not matching:
            mapping = f"{host_spec}:{container_port}"
            _require_ok(
                run([tools["k3d"], "node", "edit", lb, "--port-add", mapping]),
                f"k3d node edit {mapping}",
            )
            continue
        extra = [row for row in matching if row != (host_ip, host_port, container_port)]
        if extra:
            raise ClusterError(
                f"Load balancer also publishes container {container_port} as "
                f"{extra[0][0]}:{extra[0][1]}; required binding is {host_ip}:{host_port}"
            )
        if (host_ip, host_port, container_port) not in matching:
            raise ClusterError(
                f"Load balancer publishes container {container_port} as "
                f"{matching[0][0]}:{matching[0][1]}, not the required {host_ip}:{host_port}"
            )
    rows = inspect()
    for host_spec, container_port in wanted:
        host_ip, host_port = host_spec.rsplit(":", 1)
        if (host_ip, host_port, container_port) not in rows:
            raise ClusterError(
                f"Load balancer does not bind {host_ip}:{host_port} to container {container_port}"
            )


def _ensure_ingress_ports(
    plan: Mapping[str, object],
    tools: Mapping[str, str],
    run: Execute,
) -> None:
    bindings = plan["host_bindings"]
    if not isinstance(bindings, Mapping):
        raise ClusterError("Launch plan is missing host bindings")
    wanted = (
        (str(bindings["developer_http"]), "80"),
        (str(bindings["developer_https"]), "443"),
        (str(bindings["grafana_http"]), str(GRAFANA_ENTRYPOINT_HTTP)),
        (str(bindings["disposable_http"]), str(SMOKE_ENTRYPOINT_HTTP)),
        (str(bindings["disposable_https"]), str(SMOKE_ENTRYPOINT_HTTPS)),
    )
    ensure_loopback_load_balancer_ports(plan, tools, run, wanted)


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

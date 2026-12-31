#!/usr/bin/env python3
"""Run isolated staging k3d commands from a staging launch plan.

Launch decisions stay in staging.py. This module creates a separate cluster
and bootstraps Flux. `up` installs cluster controllers only. Application
namespace, the postgres-data claim and CAs belong to `bootstrap`. It never
writes the developer kubeconfig or mutates sharewise-local-k3d.
"""

from __future__ import annotations

import hashlib
import json
import os
import shutil
import sys
from collections.abc import Mapping, Sequence
from pathlib import Path

_K3D = Path(__file__).resolve().parent
if str(_K3D) not in sys.path:
    sys.path.insert(0, str(_K3D))

from appstate import persistence_state  # noqa: E402
from flux import bootstrap_flux, ensure_flux  # noqa: E402
from infra import cluster_dir, describe_identity, resolve_infra_checkout  # noqa: E402
from cluster import (  # noqa: E402
    _cluster_exists,
    _start_existing_cluster,
    _write_kubeconfig,
    ensure_loopback_load_balancer_ports,
)
from pki import (  # noqa: E402
    ensure_cert_manager,
    ensure_namespace_cas,
)
from monitoring import describe_monitoring  # noqa: E402
from launch import LaunchError  # noqa: E402
from runtime import (  # noqa: E402
    ClusterError,
    Execute,
    _kubectl,
    _require_ok,
    _write_private_text,
    execute,
    invoke,
    progress,
    require_docker_socket,
    require_tool_versions,
    reset_command,
)
from staging import (  # noqa: E402
    APPLICATION_NAMESPACE,
    STAGING_HTTPS_PORT,
    STAGING_ORIGIN,
    STAGING_ORIGIN_HOST,
    build_parser,
    plan_from_args,
)


def k3d_config_text(plan: Mapping[str, object]) -> str:
    bindings = plan["host_bindings"]
    if not isinstance(bindings, Mapping):
        raise ClusterError("Staging launch plan is missing host bindings")
    api = str(bindings["api"])
    host_ip, host_port = api.split(":", 1)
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
        f"  - port: {bindings['http']}:80\n"
        "    nodeFilters:\n"
        "      - loadbalancer\n"
        f"  - port: {bindings['https']}:443\n"
        "    nodeFilters:\n"
        "      - loadbalancer\n"
        "options:\n"
        "  kubeconfig:\n"
        "    updateDefaultKubeconfig: false\n"
        "    switchCurrentContext: false\n"
        "  k3s:\n"
        "    extraArgs:\n"
        f"{extra_args}"
    )


def _k3s_extra_args_yaml(plan: Mapping[str, object]) -> str:
    items = plan.get("k3s_args", [])
    if not isinstance(items, list) or not items:
        raise ClusterError("Staging launch plan is missing k3s extra args")
    lines: list[str] = []
    for item in items:
        text = str(item)
        if "@" not in text:
            raise ClusterError(f"Invalid k3s extra arg: {text}")
        arg, filt = text.rsplit("@", 1)
        lines.append(f"      - arg: {arg}\n        nodeFilters:\n          - {filt}\n")
    return "".join(lines)


def describe_published_ports(plan: Mapping[str, object], published: str) -> list[str]:
    roles = {
        "80": f"staging HTTP redirect to {plan['staging_iam_issuer']}",
        "443": f"staging HTTPS {plan['staging_iam_issuer']}",
        "6443": f"Kubernetes API {plan['api_url']}",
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


def run_plan(
    plan: Mapping[str, object],
    *,
    environ: Mapping[str, str],
    run: Execute = execute,
) -> None:
    _refuse_developer_kubeconfig(plan)
    command = str(plan["command"])
    if command in {"up", "down", "destroy", "status"}:
        require_docker_socket(environ)
    if command == "encrypt":
        _encrypt_secrets(plan, environ, run)
        _refuse_developer_kubeconfig(plan)
        return
    tools = require_tool_versions(plan, environ, run)
    if command == "up":
        _up(plan, tools, run, environ)
    elif command == "flux":
        ensure_flux(plan, tools, run)
    elif command == "bootstrap":
        _admit_staging_state(plan, tools, run, environ)
        bootstrap_flux(plan, tools, run, environ)
    elif command in {"apply", "secrets", "connector", "restart"}:
        raise ClusterError(
            "Manual overlay, Secret and connector apply is retired. Flux owns "
            "staging workloads. Run staging-k3d.sh bootstrap after committing "
            "reviewed secrets.enc.yaml and connector selection to the "
            "infrastructure repository."
        )
    elif command == "down":
        progress(f"Stopping cluster {plan['cluster']}")
        _require_ok(
            run([tools["k3d"], "cluster", "stop", str(plan["cluster"])]),
            "k3d cluster stop",
        )
    elif command == "destroy":
        _require_ok(
            run([tools["k3d"], "cluster", "delete", str(plan["cluster"])]),
            "k3d cluster delete",
        )
        kubeconfig = Path(str(plan["kubeconfig"]))
        if kubeconfig.exists():
            kubeconfig.unlink()
        state = Path(str(plan["state_dir"]))
        for relative in ("assets", "tls", "docker-config", "cluster", "k3d.yaml"):
            path = state / relative
            if path.is_file():
                path.unlink()
            elif path.exists():
                shutil.rmtree(path)
    elif command == "status":
        _status(plan, tools, run)
    elif command == "logs":
        sys.stdout.write(_kubectl(
            plan,
            tools,
            run,
            [
                "logs",
                "-n",
                APPLICATION_NAMESPACE,
                "-l",
                "app.kubernetes.io/part-of=sharewise",
                "--all-containers=true",
                "--tail=50",
            ],
        ))
    else:
        raise ClusterError(f"Unsupported command: {command}")
    _refuse_developer_kubeconfig(plan)


def _refuse_developer_kubeconfig(plan: Mapping[str, object]) -> None:
    kubeconfig = Path(str(plan["kubeconfig"])).resolve()
    developer = Path(str(plan["developer_kubeconfig"])).resolve()
    if kubeconfig == developer:
        raise ClusterError(
            "Staging kubeconfig must not be the developer kubeconfig at "
            f"{developer}"
        )


def _bring_up_cluster(
    plan: Mapping[str, object],
    tools: Mapping[str, str],
    run: Execute,
    config_path: Path,
) -> None:
    if _cluster_exists(plan, tools, run):
        _start_existing_cluster(plan, tools, run)
        return
    progress(f"Creating cluster {plan['cluster']}")
    _require_ok(
        invoke(
            run,
            [tools["k3d"], "cluster", "create", "--config", str(config_path)],
            stream=True,
        ),
        "k3d cluster create",
    )


def _up(
    plan: Mapping[str, object],
    tools: Mapping[str, str],
    run: Execute,
    environ: Mapping[str, str],
) -> None:
    state = Path(str(plan["state_dir"]))
    state.mkdir(parents=True, exist_ok=True)
    os.chmod(state, 0o700)
    config_path = state / "k3d.yaml"
    config_path.write_text(k3d_config_text(plan), encoding="utf-8")
    _bring_up_cluster(plan, tools, run, config_path)
    _write_kubeconfig(plan, tools, run)
    _refuse_developer_kubeconfig(plan)
    bindings = plan["host_bindings"]
    if not isinstance(bindings, Mapping):
        raise ClusterError("Staging launch plan is missing host bindings")
    ensure_loopback_load_balancer_ports(
        plan,
        tools,
        run,
        (
            (str(bindings["http"]), "80"),
            (str(bindings["https"]), "443"),
        ),
    )
    ensure_cert_manager(plan, tools, run)
    ensure_flux(plan, tools, run)
    connect_host = str(plan["application_connect_host"])
    progress(
        f"Staging cluster is up. Canonical origin is {STAGING_ORIGIN}. "
        "Flux owns workloads after staging-k3d.sh bootstrap. Reach Traefik with "
        f"curl --connect-to {STAGING_ORIGIN_HOST}:443:{connect_host}:{STAGING_HTTPS_PORT} "
        f"{STAGING_ORIGIN}/"
    )


def _admit_staging_state(
    plan: Mapping[str, object],
    tools: Mapping[str, str],
    run: Execute,
    environ: Mapping[str, str],
) -> None:
    kubeconfig = Path(str(plan["kubeconfig"]))
    if not kubeconfig.is_file():
        raise ClusterError(
            f"Staging kubeconfig not found at {kubeconfig}. Run staging-k3d.sh up first."
        )
    checkout = Path(str(plan["checkout"]))
    progress(
        "Using infrastructure "
        f"{describe_identity(resolve_infra_checkout(checkout, environ=environ))}"
    )
    cluster = cluster_dir(checkout, environ=environ)
    namespace_dir = cluster / "namespace"
    if not (namespace_dir / "kustomization.yaml").is_file():
        raise ClusterError(
            f"Missing namespace Kustomization at {namespace_dir}. "
            "The infrastructure checkout must include cluster/namespace."
        )
    _kubectl(plan, tools, run, ["apply", "-k", str(namespace_dir)])
    ns = APPLICATION_NAMESPACE
    state = persistence_state(plan, tools, run, ns)
    retained_app = state.ready or state.postgres_secret or state.backend_secret
    retained = state.keys or retained_app
    if retained and not state.pvc:
        raise ClusterError(
            "Established deployment is missing postgres-data; refusing to initialize an empty database. "
            f"Restore the volume or run {reset_command(plan)} to reset database data, credentials and signing keys."
        )
    if not state.pvc:
        pvc_file = cluster / "bootstrap" / "postgres-data.yaml"
        if not pvc_file.is_file():
            raise ClusterError(
                f"Missing one-time postgres-data claim at {pvc_file}. "
                "The infrastructure checkout must include cluster/bootstrap/postgres-data.yaml."
            )
        progress("Applying one-time postgres-data claim")
        _kubectl(plan, tools, run, ["apply", "-f", str(pvc_file)])
    ensure_namespace_cas(plan, tools, run, ns, established=retained_app)
    _export_transport_ca(plan, tools, run)


def _age_key(plan: Mapping[str, object], environ: Mapping[str, str]) -> Path:
    override = environ.get("SOPS_AGE_KEY_FILE")
    path = Path(override) if override else Path(str(plan["age_key"]))
    if not path.is_file():
        raise ClusterError(
            f"Staging age key not found at {path}. Generate one with "
            "age-keygen -pq=false -o deploy/.k3d/sops-age-staging.key"
        )
    return path


def _require_binary(name: str) -> str:
    found = shutil.which(name)
    if found is None:
        raise ClusterError(f"Missing {name} on PATH")
    return found


def _with_age_key(key: Path, run: Execute, argv: Sequence[str]) -> str:
    previous = os.environ.get("SOPS_AGE_KEY_FILE")
    os.environ["SOPS_AGE_KEY_FILE"] = str(key)
    try:
        completed = run(list(argv))
        if completed.returncode != 0:
            detail = (completed.stderr or completed.stdout).strip() or f"exit {completed.returncode}"
            raise ClusterError(f"{argv[0]} failed: {detail}")
        return completed.stdout
    finally:
        if previous is None:
            os.environ.pop("SOPS_AGE_KEY_FILE", None)
        else:
            os.environ["SOPS_AGE_KEY_FILE"] = previous


def _encrypt_secrets(
    plan: Mapping[str, object],
    environ: Mapping[str, str],
    run: Execute,
) -> None:
    secrets = Path(str(plan["secrets"]))
    if not secrets.is_file():
        raise ClusterError(
            f"Missing {secrets}. Copy cluster/overlays/staging/secrets.example.yaml from the "
            "infrastructure checkout, replace placeholders, then encrypt."
        )
    if "sops:" in secrets.read_text(encoding="utf-8"):
        raise ClusterError(
            f"{secrets} is already encrypted. Edit it with `sops {secrets}` "
            "and the environment age key. Do not copy secrets.example.yaml over it."
        )
    key = _age_key(plan, environ)
    age_keygen = _require_binary("age-keygen")
    sops = _require_binary("sops")
    recipient = run([age_keygen, "-y", str(key)])
    if recipient.returncode != 0:
        raise ClusterError("age-keygen -y failed")
    public = recipient.stdout.strip()
    if not public.startswith("age1") or public.startswith("age1pq"):
        raise ClusterError(
            "Staging age key must be a classic X25519 recipient (age-keygen -pq=false); "
            "age 1.4.0 default post-quantum age1pq1 keys are not used until Flux can decrypt them"
        )
    progress(f"Encrypting {secrets} for the local staging age key")
    _with_age_key(
        key,
        run,
        [
            sops,
            "--config",
            os.devnull,
            "--age",
            public,
            "--encrypted-regex",
            "^(data|stringData)$",
            "-e",
            "-i",
            str(secrets),
        ],
    )
    _refresh_monitor_role_hash(secrets)


def _refresh_monitor_role_hash(secrets: Path) -> None:
    digest_file = secrets.parent.parent / "postgres-monitor-role" / "sops.sha256"
    digest_file.parent.mkdir(parents=True, exist_ok=True)
    digest = hashlib.sha256(secrets.read_bytes()).hexdigest()
    digest_file.write_text(digest + "\n", encoding="utf-8")
    progress(f"Wrote {digest_file} for monitor-role and exporter rotation")


def _export_transport_ca(
    plan: Mapping[str, object],
    tools: Mapping[str, str],
    run: Execute,
) -> Path:
    raw = _kubectl(
        plan,
        tools,
        run,
        ["get", "configmap", "transport-ca", "-n", APPLICATION_NAMESPACE, "-o", "json"],
    )
    try:
        ca = json.loads(raw)["data"]["ca.pem"]
    except (KeyError, TypeError, json.JSONDecodeError) as error:
        raise ClusterError("transport-ca ConfigMap is missing ca.pem") from error
    if not isinstance(ca, str) or "BEGIN CERTIFICATE" not in ca:
        raise ClusterError("transport-ca ConfigMap does not contain a PEM certificate")
    path = Path(str(plan["state_dir"])) / "tls" / "ca.pem"
    _write_private_text(path, ca if ca.endswith("\n") else ca + "\n")
    return path


def _status(plan: Mapping[str, object], tools: Mapping[str, str], run: Execute) -> None:
    sys.stdout.write(f"Cluster {plan['cluster']}\n")
    sys.stdout.write(_kubectl(plan, tools, run, ["get", "nodes", "-o", "wide"]))
    sys.stdout.write(f"\nApp origin   {plan['staging_iam_issuer']}\n")
    sys.stdout.write(f"Kubeconfig   {plan['kubeconfig']}\n")
    sys.stdout.write(f"Overlay      {plan['overlay']}\n")
    sys.stdout.write("\nFlux\n")
    branch = run([
        tools["kubectl"],
        "--kubeconfig",
        str(plan["kubeconfig"]),
        "-n",
        "flux-system",
        "get",
        "gitrepository",
        "sharewise-infra",
        "-o",
        "jsonpath={.spec.ref.branch}",
    ])
    revision = run([
        tools["kubectl"],
        "--kubeconfig",
        str(plan["kubeconfig"]),
        "-n",
        "flux-system",
        "get",
        "gitrepository",
        "sharewise-infra",
        "-o",
        "jsonpath={.status.artifact.revision}",
    ])
    applied = run([
        tools["kubectl"],
        "--kubeconfig",
        str(plan["kubeconfig"]),
        "-n",
        "flux-system",
        "get",
        "kustomization",
        "sharewise-staging",
        "-o",
        "jsonpath={.status.lastAppliedRevision}",
    ])
    if branch.returncode == 0 and branch.stdout.strip():
        artifact = revision.stdout.strip() if revision.returncode == 0 else ""
        line = f"  GitRepository  branch={branch.stdout.strip()}"
        if artifact:
            line += f"  revision={artifact}"
        sys.stdout.write(line + "\n")
    else:
        sys.stdout.write("  GitRepository  (none)\n")
    if applied.returncode == 0 and applied.stdout.strip():
        sys.stdout.write(
            f"  Kustomization  sharewise-staging revision={applied.stdout.strip()}\n"
        )
    else:
        sys.stdout.write("  Kustomization  sharewise-staging (none)\n")
    for name in (
        "sharewise-prereqs",
        "sharewise-staging-secrets",
        "sharewise-grafana-edge",
        "sharewise-monitoring-policies",
        "sharewise-monitoring-stack",
        "sharewise-monitoring-config",
        "sharewise-traefik-metrics",
        "sharewise-grafana-annotations",
        "sharewise-postgres-monitor-role",
    ):
        monitor = run([
            tools["kubectl"],
            "--kubeconfig",
            str(plan["kubeconfig"]),
            "-n",
            "flux-system",
            "get",
            "kustomization",
            name,
            "-o",
            "jsonpath={.status.lastAppliedRevision}",
        ])
        if monitor.returncode == 0 and monitor.stdout.strip():
            sys.stdout.write(
                f"  Kustomization  {name} revision={monitor.stdout.strip()}\n"
            )
        else:
            sys.stdout.write(f"  Kustomization  {name} (none)\n")
    lb = f"k3d-{plan['cluster']}-serverlb"
    published = run([tools["docker"], "port", lb])
    sys.stdout.write("\nHost ports\n")
    if published.returncode == 0 and published.stdout.strip():
        annotated = describe_published_ports(plan, published.stdout)
        sys.stdout.write("\n".join(annotated) + ("\n" if annotated else published.stdout))
    else:
        sys.stdout.write("  (none)\n")
    sys.stdout.write("\nWorkloads (current pods)\n")
    result = run([
        tools["kubectl"],
        "--kubeconfig",
        str(plan["kubeconfig"]),
        "get",
        "namespace",
        APPLICATION_NAMESPACE,
    ])
    if result.returncode != 0:
        sys.stdout.write(f"  {APPLICATION_NAMESPACE}: none\n")
    else:
        pods = _kubectl(
            plan, tools, run,
            ["get", "pods", "-n", APPLICATION_NAMESPACE, "--no-headers"],
        )
        sys.stdout.write(f"  {APPLICATION_NAMESPACE}\n")
        body = [line for line in pods.splitlines() if line.strip()]
        if not body:
            sys.stdout.write("    (no pods)\n")
        else:
            for line in body:
                sys.stdout.write(f"    {line}\n")
    sys.stdout.write("\n")
    sys.stdout.write(describe_monitoring(plan, tools, run))


def main(argv: Sequence[str] | None = None) -> int:
    parser = build_parser()
    parser.description = "Run ShareWise isolated staging k3d cluster commands"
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

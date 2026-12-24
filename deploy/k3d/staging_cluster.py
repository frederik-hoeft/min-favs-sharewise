#!/usr/bin/env python3
"""Run isolated staging k3d commands from a staging launch plan.

Launch decisions stay in staging.py. This module creates a separate cluster,
applies the staging overlay with digest-pinned GitLab images, and never writes
the developer kubeconfig or mutates sharewise-local-k3d.
"""

from __future__ import annotations

import base64
import json
import os
import shutil
import subprocess
import sys
import time
from collections.abc import Mapping, Sequence
from pathlib import Path

_K3D = Path(__file__).resolve().parent
if str(_K3D) not in sys.path:
    sys.path.insert(0, str(_K3D))

from appstate import (  # noqa: E402
    _prepare_application_tls,
    ensure_database_secrets,
    persistence_state,
)
from cluster import (  # noqa: E402
    _cluster_exists,
    _start_existing_cluster,
    _write_kubeconfig,
    ensure_loopback_load_balancer_ports,
)

from pki import (  # noqa: E402
    assert_hostname_verified_https,
    ensure_cert_manager,
    ensure_namespace_cas,
    wait_reissued_leaves,
)
from launch import LaunchError, POSTGRES_IMAGE  # noqa: E402
from runtime import (  # noqa: E402
    ClusterError,
    Execute,
    _kubectl,
    _kubectl_apply_text,
    _require_ok,
    _write_private_text,
    execute,
    inspect_namespaced,
    invoke,
    progress,
    require_docker_socket,
    require_tool_versions,
    retire_postgres_deployment,
    wait_app_workloads,
)
from smoke import (  # noqa: E402
    MARKER,
    MIGRATOR_SECRET,
    curl_https,
    origin_checks,
    postgres_sql,
)
from staging import (  # noqa: E402
    APPLICATION_NAMESPACE,
    DELETED_STAGING_CERTIFICATES,
    PLACEHOLDER_REGISTRY,
    STAGING_HTTP_PORT,
    STAGING_HTTPS_PORT,
    STAGING_LEAF_CERTIFICATES,
    STAGING_TUNNEL_HOST,
    STAGING_TUNNEL_ORIGIN,
    STAGING_TUNNEL_OVERLAY,
    build_parser,
    connector_credentials,
    parse_tokens,
    plan_from_args,
    rewrite_staging_images,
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
    socket_path = require_docker_socket(environ)
    tools = require_tool_versions(plan, environ, run)
    command = str(plan["command"])
    if command == "up":
        _up(plan, tools, run, socket_path)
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
        for relative in ("assets/secrets", "assets/tls", "docker-config"):
            path = state / relative
            if path.exists():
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
    elif command == "smoke":
        _smoke(plan, tools, run)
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
    socket_path: Path,
) -> None:
    del socket_path
    tokens = parse_tokens(Path(str(plan["tokens_path"])))
    if plan.get("tunnel") and tokens.connector_token is None:
        raise ClusterError(
            "Cloudflare --tunnel requires a connector token in staging.tokens; "
            "a tunnel UUID cannot start cloudflared"
        )
    state = Path(str(plan["state_dir"]))
    state.mkdir(parents=True, exist_ok=True)
    os.chmod(state, 0o700)
    _pull_release_images(plan, tools, run, tokens.registry_user, tokens.registry_password)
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
    _preflight_postgres(plan, tools, run)
    _bootstrap_namespace(plan, tools, run)
    _apply_registry_secret(plan, tools, run, tokens.registry_user, tokens.registry_password)
    tunnel_origin = bool(plan.get("tunnel") or tokens.connector_token)
    _apply_staging_modulith(plan, tools, run, tunnel_origin=tunnel_origin)
    _export_transport_ca(plan, tools, run)
    origin_host = STAGING_TUNNEL_HOST if tunnel_origin else str(plan["application_host"])
    _verify_ingress_tls(plan, tools, run, hostname=origin_host)
    _require_release_images(plan, tools, run)
    _wait_origin(plan, tunnel_origin=tunnel_origin)
    if tunnel_origin:
        _apply_cloudflared(plan, tools, run, tokens)
    else:
        _retire_optional_cloudflared(plan, tools, run)
        progress(
            "Cloudflare connector token is absent; staging origin is "
            f"{plan['staging_iam_issuer']}"
        )
    release = plan.get("release")
    identity = ""
    if isinstance(release, Mapping) and release.get("version"):
        identity = f" release {release.get('version')}"
        if release.get("commit"):
            identity += f" ({str(release['commit'])[:12]})"
    ready_origin = STAGING_TUNNEL_ORIGIN if tunnel_origin else str(plan["staging_iam_issuer"])
    progress(f"Staging ready at {ready_origin}{identity}")


def _pull_release_images(
    plan: Mapping[str, object],
    tools: Mapping[str, str],
    run: Execute,
    user: str,
    password: str,
) -> None:
    images = plan["images"]
    if not isinstance(images, Mapping) or not images:
        raise ClusterError("Staging launch plan is missing release images")
    config_dir = Path(str(plan["state_dir"])) / "docker-config"
    if config_dir.exists():
        shutil.rmtree(config_dir)
    registry = None
    for image in images.values():
        if not isinstance(image, Mapping):
            raise ClusterError("Staging release image entry is invalid")
        ref = str(image["ref"])
        host = ref.split("/", 1)[0]
        if registry is None:
            registry = host
        elif host != registry:
            raise ClusterError("Release images must share one registry host")
    if registry is None:
        raise ClusterError("Staging launch plan is missing release image refs")
    try:
        config_dir.mkdir(parents=True, exist_ok=True)
        os.chmod(config_dir, 0o700)
        login = subprocess_login(tools, run, config_dir, registry, user, password)
        if login.returncode != 0:
            raise ClusterError("GitLab registry login failed")
        for role, image in images.items():
            if not isinstance(image, Mapping):
                raise ClusterError(f"Staging {role} image entry is invalid")
            ref = str(image["ref"])
            if PLACEHOLDER_REGISTRY in ref or "dev.sharewise.local/" in ref.split("@", 1)[0]:
                raise ClusterError(f"Refusing to pull a non-release {role} image")
            progress(f"Pulling {role}")
            pulled = invoke(
                run,
                [tools["docker"], "--config", str(config_dir), "pull", ref],
                stream=True,
            )
            if pulled.returncode != 0:
                detail = (pulled.stderr or pulled.stdout).strip() or "docker pull failed"
                raise ClusterError(f"Refusing to deploy {role}: {detail}")
    finally:
        if config_dir.exists():
            shutil.rmtree(config_dir)


def _preflight_postgres(
    plan: Mapping[str, object],
    tools: Mapping[str, str],
    run: Execute,
) -> None:
    """Confirm the official PostgreSQL pin on the host. The staging node pulls it."""
    del plan
    progress(f"Pulling {POSTGRES_IMAGE}")
    pull = invoke(run, [tools["docker"], "pull", POSTGRES_IMAGE], stream=True)
    if pull.returncode != 0:
        detail = (pull.stderr or pull.stdout).strip() or "docker pull failed"
        raise ClusterError(f"Refusing to deploy postgres: {detail}")


def subprocess_login(
    tools: Mapping[str, str],
    run: Execute,
    config_dir: Path,
    registry: str,
    user: str,
    password: str,
):
    argv = [
        tools["docker"],
        "--config",
        str(config_dir),
        "login",
        "--username",
        user,
        "--password-stdin",
        registry,
    ]
    if run is execute:
        return subprocess.run(
            argv,
            input=password,
            text=True,
            capture_output=True,
            check=False,
        )
    return run(argv)


def _apply_registry_secret(
    plan: Mapping[str, object],
    tools: Mapping[str, str],
    run: Execute,
    user: str,
    password: str,
) -> None:
    images = plan["images"]
    if not isinstance(images, Mapping) or not images:
        raise ClusterError("Staging launch plan is missing release images")
    first = next(iter(images.values()))
    if not isinstance(first, Mapping):
        raise ClusterError("Staging release image entry is invalid")
    registry = str(first["ref"]).split("/", 1)[0]
    config = json.dumps(
        {
            "auths": {
                registry: {
                    "username": user,
                    "password": password,
                    "auth": base64.b64encode(f"{user}:{password}".encode("utf-8")).decode("ascii"),
                }
            }
        },
        separators=(",", ":"),
    )
    encoded = base64.b64encode(config.encode("utf-8")).decode("ascii")
    secret = (
        "apiVersion: v1\n"
        "kind: Secret\n"
        "metadata:\n"
        "  name: gitlab-registry\n"
        f"  namespace: {APPLICATION_NAMESPACE}\n"
        "type: kubernetes.io/dockerconfigjson\n"
        "data:\n"
        f"  .dockerconfigjson: {encoded}\n"
    )
    _kubectl_apply_text(plan, tools, run, secret, "apply gitlab-registry pull secret")


def _bootstrap_namespace(
    plan: Mapping[str, object],
    tools: Mapping[str, str],
    run: Execute,
) -> None:
    checkout = Path(str(plan["checkout"]))
    namespace_file = checkout / "deploy" / "cluster" / "base" / "namespace.yaml"
    _kubectl(plan, tools, run, ["apply", "-f", str(namespace_file)])
    assets = Path(str(plan["state_dir"])) / "assets"
    generate = checkout / "deploy" / "scripts" / "generate-assets.sh"
    _prepare_application_tls(assets, str(plan["application_host"]), generate, run)
    ensure_database_secrets(plan, tools, run, APPLICATION_NAMESPACE, assets)


def _apply_staging_modulith(
    plan: Mapping[str, object],
    tools: Mapping[str, str],
    run: Execute,
    *,
    tunnel_origin: bool = False,
) -> None:
    checkout = Path(str(plan["checkout"]))
    dest = Path(str(plan["state_dir"])) / "cluster"
    if dest.exists():
        shutil.rmtree(dest)
    shutil.copytree(checkout / "deploy" / "cluster", dest)
    overlay_name = STAGING_TUNNEL_OVERLAY if tunnel_origin else "staging"
    overlay = dest / "overlays" / overlay_name
    images = plan["images"]
    if not isinstance(images, Mapping):
        raise ClusterError("Staging launch plan is missing release images")
    backend = images["backend"]
    frontend = images["frontend"]
    if not isinstance(backend, Mapping) or not isinstance(frontend, Mapping):
        raise ClusterError("Staging release images are malformed")
    rewrite_staging_images(overlay / "kustomization.yaml", str(backend["ref"]), str(frontend["ref"]))
    if PLACEHOLDER_REGISTRY in (overlay / "kustomization.yaml").read_text(encoding="utf-8"):
        raise ClusterError("Refusing to apply a staging overlay that still names the placeholder registry")
    ns = APPLICATION_NAMESPACE
    state = persistence_state(plan, tools, run, ns)
    ensure_namespace_cas(plan, tools, run, ns, established=state.established)
    progress("Deploying the staging modulith")
    retire_postgres_deployment(plan, tools, run, ns)
    _kubectl(plan, tools, run, ["apply", "-k", str(overlay)])
    for name in DELETED_STAGING_CERTIFICATES:
        if inspect_namespaced(plan, tools, run, "certificate", name, ns):
            raise ClusterError(f"Staging overlay still contains {name}")
    wait_reissued_leaves(plan, tools, run, ns, names=STAGING_LEAF_CERTIFICATES)
    wait_app_workloads(plan, tools, run, ns)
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


def _retire_optional_cloudflared(
    plan: Mapping[str, object],
    tools: Mapping[str, str],
    run: Execute,
) -> None:
    for args in (
        ["delete", "deploy", "cloudflared", "-n", APPLICATION_NAMESPACE, "--ignore-not-found=true"],
        ["delete", "secret", "cloudflared-credentials", "-n", APPLICATION_NAMESPACE, "--ignore-not-found=true"],
        ["delete", "secret", "cloudflared-tunnel", "-n", APPLICATION_NAMESPACE, "--ignore-not-found=true"],
        ["delete", "configmap", "cloudflared-config", "-n", APPLICATION_NAMESPACE, "--ignore-not-found=true"],
        ["delete", "networkpolicy", "cloudflared-metrics", "-n", APPLICATION_NAMESPACE, "--ignore-not-found=true"],
    ):
        _kubectl(plan, tools, run, args)


def _apply_cloudflared(
    plan: Mapping[str, object],
    tools: Mapping[str, str],
    run: Execute,
    tokens: object,
) -> None:
    connector = getattr(tokens, "connector_token", None)
    if not isinstance(connector, str) or not connector:
        raise ClusterError(
            "Cloudflare --tunnel requires a connector token in deploy/.k3d/staging.tokens"
        )
    credentials = connector_credentials(connector)
    tunnel_id = credentials["TunnelID"]
    image = str(plan.get("cloudflared_image") or "")
    if "@sha256:" not in image:
        raise ClusterError("CLOUDFLARED_IMAGE must be pinned by digest in deploy/k3d/versions.env")
    manifest = Path(str(plan["checkout"])) / "deploy" / "k3d" / "cloudflared.yaml"
    text = manifest.read_text(encoding="utf-8")
    if f"image: {image}" not in text:
        raise ClusterError("deploy/k3d/cloudflared.yaml image does not match CLOUDFLARED_IMAGE")
    if "caPool: /run/origin-ca/ca.pem" in text:
        raise ClusterError("cloudflared Deployment must not embed origin config; use the generated ConfigMap")
    if "noTLSVerify: true" in text:
        raise ClusterError("cloudflared must not disable origin TLS verification")
    config = (
        f"tunnel: {tunnel_id}\n"
        "credentials-file: /etc/cloudflared/credentials.json\n"
        "metrics: 0.0.0.0:2000\n"
        "protocol: http2\n"
        "ingress:\n"
        f"  - hostname: {STAGING_TUNNEL_HOST}\n"
        "    service: https://traefik.kube-system.svc.cluster.local:443\n"
        "    originRequest:\n"
        f"      originServerName: {STAGING_TUNNEL_HOST}\n"
        "      caPool: /run/origin-ca/ca.pem\n"
        "      noTLSVerify: false\n"
        f"      httpHostHeader: {STAGING_TUNNEL_HOST}\n"
        "  - service: http_status:404\n"
    )
    config_doc = (
        "apiVersion: v1\n"
        "kind: ConfigMap\n"
        "metadata:\n"
        "  name: cloudflared-config\n"
        f"  namespace: {APPLICATION_NAMESPACE}\n"
        "data:\n"
        "  config.yml: |\n"
        + "".join(f"    {line}\n" for line in config.splitlines())
    )
    secret_doc = (
        "apiVersion: v1\n"
        "kind: Secret\n"
        "metadata:\n"
        "  name: cloudflared-credentials\n"
        f"  namespace: {APPLICATION_NAMESPACE}\n"
        "type: Opaque\n"
        "stringData:\n"
        f"  credentials.json: {json.dumps(json.dumps(credentials, separators=(',', ':')))}\n"
    )
    _kubectl_apply_text(plan, tools, run, config_doc, "apply cloudflared-config")
    _kubectl_apply_text(plan, tools, run, secret_doc, "apply cloudflared-credentials")
    _kubectl(plan, tools, run, ["apply", "-f", str(manifest)])
    _kubectl(
        plan,
        tools,
        run,
        ["rollout", "status", "deployment/cloudflared", "-n", APPLICATION_NAMESPACE, "--timeout=120s"],
    )
    progress(f"Cloudflared is Ready; application origin is {STAGING_TUNNEL_ORIGIN}")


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


def _verify_ingress_tls(
    plan: Mapping[str, object],
    tools: Mapping[str, str],
    run: Execute,
    *,
    hostname: str,
) -> None:
    secret = json.loads(_kubectl(
        plan,
        tools,
        run,
        ["get", "secret", "sharewise-tls", "-n", APPLICATION_NAMESPACE, "-o", "json"],
    ))
    data = secret.get("data") if isinstance(secret, Mapping) else None
    if not isinstance(data, Mapping) or "tls.crt" not in data or "tls.key" not in data:
        raise ClusterError("sharewise-tls is missing tls.crt/tls.key")
    cert_pem = base64.b64decode(data["tls.crt"]).decode("utf-8")
    key_pem = base64.b64decode(data["tls.key"]).decode("utf-8")
    ca_path = Path(str(plan["state_dir"])) / "tls" / "ca.pem"
    ca_pem = ca_path.read_text(encoding="utf-8")
    assert_hostname_verified_https(ca_pem, cert_pem, key_pem, hostname)


def _require_release_images(
    plan: Mapping[str, object],
    tools: Mapping[str, str],
    run: Execute,
) -> None:
    images = plan["images"]
    if not isinstance(images, Mapping):
        raise ClusterError("Staging launch plan is missing release images")
    for role in ("backend", "frontend"):
        image = images[role]
        if not isinstance(image, Mapping):
            raise ClusterError(f"Staging {role} image entry is invalid")
        expected = str(image["ref"])
        live = _kubectl(
            plan,
            tools,
            run,
            [
                "get",
                "deploy",
                role,
                "-n",
                APPLICATION_NAMESPACE,
                "-o",
                f"jsonpath={{.spec.template.spec.containers[0].image}}",
            ],
        ).strip()
        if live != expected:
            raise ClusterError(
                f"Staging {role} image {live} does not match release digest {expected}"
            )
    if inspect_namespaced(plan, tools, run, "deploy", "backend-fixture", APPLICATION_NAMESPACE):
        raise ClusterError("Staging namespace must not contain backend-fixture")


def _live_tunnel_origin(
    plan: Mapping[str, object],
    tools: Mapping[str, str],
    run: Execute,
) -> bool:
    if not inspect_namespaced(plan, tools, run, "configmap", "sharewise-origin", APPLICATION_NAMESPACE):
        return False
    raw = _kubectl(
        plan,
        tools,
        run,
        ["get", "configmap", "sharewise-origin", "-n", APPLICATION_NAMESPACE, "-o", "json"],
    )
    try:
        data = json.loads(raw)["data"]
    except (KeyError, TypeError, json.JSONDecodeError):
        return False
    return isinstance(data, Mapping) and data.get("SHAREWISE_IAM_AUTH_ISSUER") == STAGING_TUNNEL_ORIGIN


def _wait_origin(
    plan: Mapping[str, object],
    *,
    tunnel_origin: bool = False,
    timeout: float = 120,
    pause: float = 2,
) -> None:
    ca = Path(str(plan["state_dir"])) / "tls" / "ca.pem"
    if tunnel_origin:
        host = STAGING_TUNNEL_HOST
        issuer = STAGING_TUNNEL_ORIGIN
        https = 443
        http = 80
        connect_https = STAGING_HTTPS_PORT
        connect_http = STAGING_HTTP_PORT
    else:
        host = str(plan["application_host"])
        issuer = str(plan["staging_iam_issuer"])
        https = STAGING_HTTPS_PORT
        http = STAGING_HTTP_PORT
        connect_https = None
        connect_http = None
    deadline = time.monotonic() + timeout
    last = "no health response"
    while time.monotonic() < deadline:
        health = curl_https(
            f"{issuer}/api/system/v1/health",
            ca=ca,
            port=https,
            host=host,
            connect_port=connect_https,
        )
        if health.returncode == 0 and '"status":"UP"' in health.stdout:
            origin_checks(
                ca,
                https=https,
                http=http,
                host=host,
                connect_https=connect_https,
                connect_http=connect_http,
            )
            return
        last = health.stdout.strip() or health.stderr.strip() or f"exit {health.returncode}"
        time.sleep(pause)
    raise ClusterError(f"Staging origin was not ready at {issuer}: {last}")


def _smoke(
    plan: Mapping[str, object],
    tools: Mapping[str, str],
    run: Execute,
) -> None:
    kubeconfig = Path(str(plan["kubeconfig"]))
    if not kubeconfig.is_file():
        raise ClusterError(
            f"Staging kubeconfig not found at {kubeconfig}. Run staging-k3d.sh up first."
        )
    _require_release_images(plan, tools, run)
    _export_transport_ca(plan, tools, run)
    tunnel_origin = _live_tunnel_origin(plan, tools, run)
    origin_host = STAGING_TUNNEL_HOST if tunnel_origin else str(plan["application_host"])
    _verify_ingress_tls(plan, tools, run, hostname=origin_host)
    postgres_sql(
        dict(plan),
        dict(tools),
        "sharewise_migrator",
        MIGRATOR_SECRET,
        f"CREATE TABLE IF NOT EXISTS {MARKER} (id INTEGER PRIMARY KEY, value TEXT NOT NULL)",
        namespace=APPLICATION_NAMESPACE,
    )
    postgres_sql(
        dict(plan),
        dict(tools),
        "sharewise_migrator",
        MIGRATOR_SECRET,
        f"INSERT INTO {MARKER} (id, value) VALUES (1, 'persisted') "
        "ON CONFLICT (id) DO UPDATE SET value=EXCLUDED.value",
        namespace=APPLICATION_NAMESPACE,
    )
    progress("Replacing the PostgreSQL pod against the retained PVC")
    _kubectl(
        plan,
        tools,
        run,
        [
            "delete",
            "pod",
            "-n",
            APPLICATION_NAMESPACE,
            "-l",
            "app.kubernetes.io/name=postgres",
            "--wait=true",
        ],
    )
    wait_app_workloads(plan, tools, run, APPLICATION_NAMESPACE)
    if not inspect_namespaced(plan, tools, run, "pvc", "postgres-data", APPLICATION_NAMESPACE):
        raise ClusterError("postgres-data PVC was lost during the PostgreSQL pod replacement")
    value = postgres_sql(
        dict(plan),
        dict(tools),
        "sharewise_migrator",
        MIGRATOR_SECRET,
        f"SELECT value FROM {MARKER} WHERE id=1",
        namespace=APPLICATION_NAMESPACE,
    )
    if value != "persisted":
        raise ClusterError(f"PostgreSQL marker was not retained after pod replacement: {value}")
    postgres_sql(
        dict(plan),
        dict(tools),
        "sharewise_migrator",
        MIGRATOR_SECRET,
        f"DROP TABLE IF EXISTS {MARKER}",
        namespace=APPLICATION_NAMESPACE,
    )
    _wait_origin(plan, tunnel_origin=tunnel_origin)
    csrf_host = STAGING_TUNNEL_HOST if tunnel_origin else str(plan["application_host"])
    csrf_issuer = STAGING_TUNNEL_ORIGIN if tunnel_origin else str(plan["staging_iam_issuer"])
    csrf_port = 443 if tunnel_origin else STAGING_HTTPS_PORT
    csrf_connect = STAGING_HTTPS_PORT if tunnel_origin else None
    csrf = curl_https(
        f"{csrf_issuer}/api/iam/v1/auth/csrf",
        ca=Path(str(plan["state_dir"])) / "tls" / "ca.pem",
        port=csrf_port,
        host=csrf_host,
        connect_port=csrf_connect,
    )
    if csrf.returncode != 0 or '"token"' not in csrf.stdout:
        raise ClusterError(
            "Released backend did not serve IAM CSRF at the staging origin: "
            f"{csrf.stdout or csrf.stderr}"
        )
    progress(f"Staging smoke passed at {csrf_issuer}")


def _status(plan: Mapping[str, object], tools: Mapping[str, str], run: Execute) -> None:
    sys.stdout.write(f"Cluster {plan['cluster']}\n")
    sys.stdout.write(_kubectl(plan, tools, run, ["get", "nodes", "-o", "wide"]))
    sys.stdout.write(f"\nApp origin   {plan['staging_iam_issuer']}\n")
    sys.stdout.write(f"Kubeconfig   {plan['kubeconfig']}\n")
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
        return
    pods = _kubectl(
        plan, tools, run,
        ["get", "pods", "-n", APPLICATION_NAMESPACE, "--no-headers"],
    )
    sys.stdout.write(f"  {APPLICATION_NAMESPACE}\n")
    body = [line for line in pods.splitlines() if line.strip()]
    if not body:
        sys.stdout.write("    (no pods)\n")
        return
    for line in body:
        sys.stdout.write(f"    {line}\n")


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

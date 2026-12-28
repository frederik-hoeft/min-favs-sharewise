#!/usr/bin/env python3
"""Resolve local k3d launch decisions before any cluster or Docker mutation.

Decisions live here so the later launcher shell cannot reimplement them. A
rejected cluster name, command, image list or host-port profile fails before
k3d, kubectl or the Docker socket is consulted.
"""

from __future__ import annotations

import argparse
import json
import re
import sys
from collections.abc import Mapping, Sequence
from dataclasses import asdict, dataclass
from pathlib import Path

CLUSTER_NAME = "sharewise-local-k3d"
SERVERS = 1
AGENTS = 0
API_BIND = "127.0.0.1"
API_PORT = 16443
TLS_SAN = "host.docker.internal"
APPLICATION_HOST = "localhost"
APPLICATION_CONNECT_HOST = "host.docker.internal"
PROBE_NAMESPACE = "sharewise-probes"
PROBE_SERVICE = "probe-server"
DEVELOPER_NAMESPACE = "sharewise"
DEVELOPER_HTTP_PORT = 18180
DEVELOPER_HTTPS_PORT = 28443
GRAFANA_HTTP_PORT = 18183
DISPOSABLE_NAMESPACE = "sharewise-smoke"
DISPOSABLE_CLIENT_NAMESPACE = "sharewise-smoke-client"
DISPOSABLE_HTTP_PORT = 18181
DISPOSABLE_HTTPS_PORT = 28445
STAGING_CLUSTER_NAME = "sharewise-staging-k3d"
STAGING_API_PORT = 16444
STAGING_HTTP_PORT = 18182
STAGING_HTTPS_PORT = 28447
SMOKE_ENTRYPOINT_HTTP = 9101
SMOKE_ENTRYPOINT_HTTPS = 9443
FIXTURE_ENTRYPOINT_HTTPS = 9444
GRAFANA_ENTRYPOINT_HTTP = 18183
REGISTRY_PORT = 15000
API_URL = f"https://{TLS_SAN}:{API_PORT}"
DEVELOPER_IAM_ISSUER = f"https://{APPLICATION_HOST}:{DEVELOPER_HTTPS_PORT}"
DISPOSABLE_IAM_ISSUER = f"https://{APPLICATION_HOST}:{DISPOSABLE_HTTPS_PORT}"
GRAFANA_ORIGIN = f"http://127.0.0.1:{GRAFANA_HTTP_PORT}"
STAGING_IAM_ISSUER = "https://sharewise-staging.hoeft.foo"
IMAGE_REGISTRY = "dev.sharewise.local"
DEVELOPER_IMAGE_TAG = "dev"
REGISTRY_NAME = "sharewise-local-registry"
COMMANDS = ("up", "down", "destroy", "status", "logs", "grafana")
DESTRUCTIVE_COMMANDS = frozenset({"destroy"})
COMMANDS_REQUIRING_IMAGES = frozenset({"up"})
IMAGE_NAME_PATTERN = re.compile(r"^[a-z0-9]+(?:[._-][a-z0-9]+)*$")
PATH_SEGMENT_PATTERN = re.compile(r"^[A-Za-z0-9][A-Za-z0-9._-]*$")
RESERVED_HOST_PORTS = frozenset({
    3000,
    8080,
    15432,
    18080,
    8443,
    18443,
    18444,
    28080,
    28081,
    STAGING_API_PORT,
    STAGING_HTTP_PORT,
    STAGING_HTTPS_PORT,
})
DEVELOPER_OWN_HOST_PORTS = frozenset({
    API_PORT,
    DEVELOPER_HTTP_PORT,
    DEVELOPER_HTTPS_PORT,
    GRAFANA_HTTP_PORT,
    DISPOSABLE_HTTP_PORT,
    DISPOSABLE_HTTPS_PORT,
    REGISTRY_PORT,
})


class LaunchError(ValueError):
    """The requested k3d launch decision cannot be used."""


@dataclass(frozen=True)
class ImageBuild:
    name: str
    dockerfile: str
    context: str
    target: str | None = None

    def reference(self, tag: str) -> str:
        return f"{IMAGE_REGISTRY}/{self.name}:{tag}"


@dataclass(frozen=True)
class HostBinding:
    bind: str
    port: int

    def as_host_port(self) -> str:
        return f"{self.bind}:{self.port}"


def default_checkout() -> Path:
    return Path(__file__).resolve().parents[2]


def state_dir(checkout: Path) -> Path:
    return checkout.resolve() / "deploy" / ".k3d"


def kubeconfig_path(checkout: Path) -> Path:
    return state_dir(checkout) / "kubeconfig"


def versions_path(checkout: Path) -> Path:
    return checkout.resolve() / "deploy" / "k3d" / "versions.env"


def images_path(checkout: Path) -> Path:
    return checkout.resolve() / "deploy" / "k3d" / "images.txt"


def load_versions(path: Path) -> dict[str, str]:
    if not path.is_file():
        raise LaunchError(f"Version file not found: {path}")
    values: dict[str, str] = {}
    for line in path.read_text(encoding="utf-8").splitlines():
        stripped = line.strip()
        if not stripped or stripped.startswith("#"):
            continue
        if "=" not in stripped:
            raise LaunchError(f"Invalid version file line: {stripped}")
        key, value = stripped.split("=", 1)
        if not re.fullmatch(r"[A-Z][A-Z0-9_]*", key):
            raise LaunchError(f"Invalid version file key: {key}")
        if any(marker in value for marker in ("$", "`")):
            raise LaunchError(f"Version file values must be literals: {key}")
        if key in values:
            raise LaunchError(f"Duplicate version file key: {key}")
        values[key] = value
    for key in ("K3D_VERSION", "K3S_IMAGE", "KUBECTL_VERSION", "K3D_REGISTRY_DOCKERD_IMAGE"):
        if key not in values or not values[key]:
            raise LaunchError(f"Missing required version key: {key}")
    if "@sha256:" not in values["K3D_REGISTRY_DOCKERD_IMAGE"]:
        raise LaunchError("Registry proxy image must be pinned by digest")
    return values


def parse_images(path: Path) -> list[ImageBuild]:
    if not path.is_file():
        raise LaunchError(f"Image list not found: {path}")
    images: list[ImageBuild] = []
    seen: set[str] = set()
    for raw in path.read_text(encoding="utf-8").splitlines():
        stripped = raw.strip()
        if not stripped or stripped.startswith("#"):
            continue
        parts = stripped.split()
        if len(parts) not in (3, 4):
            raise LaunchError(
                "Each image list entry must be: name dockerfile context [target]"
            )
        name, dockerfile, context = parts[0], parts[1], parts[2]
        target = parts[3] if len(parts) == 4 else None
        if not IMAGE_NAME_PATTERN.fullmatch(name):
            raise LaunchError(f"Invalid image name: {name}")
        if name in seen:
            raise LaunchError(f"Duplicate image name: {name}")
        _require_relative_path(dockerfile, "dockerfile")
        if context != ".":
            _require_relative_path(context, "context")
        if target is not None and not IMAGE_NAME_PATTERN.fullmatch(target):
            raise LaunchError(f"Invalid image target: {target}")
        seen.add(name)
        images.append(ImageBuild(name=name, dockerfile=dockerfile, context=context, target=target))
    if not images:
        raise LaunchError("Image list did not declare any images")
    return images


def _require_relative_path(value: str, label: str) -> None:
    if value.startswith("/"):
        raise LaunchError(f"Invalid image {label} path: {value}")
    parts = value.split("/")
    if not parts or any(not PATH_SEGMENT_PATTERN.fullmatch(part) for part in parts):
        raise LaunchError(f"Invalid image {label} path: {value}")


def resolve_cluster(name: str | None) -> str:
    cluster = CLUSTER_NAME if name is None or name == "" else name
    if cluster != CLUSTER_NAME:
        raise LaunchError(
            f"Launcher operations are scoped to {CLUSTER_NAME}: {cluster}"
        )
    return cluster


def resolve_command(command: str, *, confirm: bool) -> str:
    if command not in COMMANDS:
        raise LaunchError(f"Unknown launcher command: {command}")
    if command in DESTRUCTIVE_COMMANDS and not confirm:
        raise LaunchError("destroy requires --yes")
    if confirm and command not in DESTRUCTIVE_COMMANDS:
        raise LaunchError(f"{command} does not accept --yes")
    return command


def connect_to(
    port: int,
    *,
    host: str = APPLICATION_HOST,
    connect_host: str = APPLICATION_CONNECT_HOST,
    connect_port: int | None = None,
) -> str:
    """Reach an origin hostname from the Dev Container via a Docker-host port."""
    return f"{host}:{port}:{connect_host}:{connect_port if connect_port is not None else port}"


def host_bindings() -> dict[str, HostBinding]:
    return {
        "api": HostBinding(API_BIND, API_PORT),
        "developer_http": HostBinding(API_BIND, DEVELOPER_HTTP_PORT),
        "developer_https": HostBinding(API_BIND, DEVELOPER_HTTPS_PORT),
        "grafana_http": HostBinding(API_BIND, GRAFANA_HTTP_PORT),
        "disposable_http": HostBinding(API_BIND, DISPOSABLE_HTTP_PORT),
        "disposable_https": HostBinding(API_BIND, DISPOSABLE_HTTPS_PORT),
        "registry": HostBinding(API_BIND, REGISTRY_PORT),
    }


def validate_host_ports(
    bindings: Mapping[str, HostBinding] | None = None,
    *,
    reserved: frozenset[int] | None = None,
) -> None:
    selected = host_bindings() if bindings is None else dict(bindings)
    blocked = RESERVED_HOST_PORTS if reserved is None else reserved
    used: dict[int, str] = {}
    for label, binding in selected.items():
        if binding.bind != API_BIND:
            raise LaunchError(
                f"Host binding {label} must use {API_BIND}: {binding.bind}"
            )
        if binding.port in blocked:
            raise LaunchError(
                f"Host binding {label} conflicts with a reserved port: {binding.port}"
            )
        previous = used.get(binding.port)
        if previous is not None:
            raise LaunchError(
                f"Host bindings {previous} and {label} share port {binding.port}"
            )
        used[binding.port] = label


def plan(
    command: str,
    *,
    checkout: Path | None = None,
    cluster: str | None = None,
    confirm: bool = False,
    images_file: Path | None = None,
    versions_file: Path | None = None,
) -> dict[str, object]:
    admitted_command = resolve_command(command, confirm=confirm)
    admitted_cluster = resolve_cluster(cluster)
    root = default_checkout() if checkout is None else checkout.resolve()
    bindings = host_bindings()
    validate_host_ports(bindings)
    versions = load_versions(versions_path(root) if versions_file is None else versions_file)
    images: list[ImageBuild] = []
    if admitted_command in COMMANDS_REQUIRING_IMAGES:
        images = parse_images(images_path(root) if images_file is None else images_file)
    return {
        "command": admitted_command,
        "checkout": str(root),
        "cluster": admitted_cluster,
        "servers": SERVERS,
        "agents": AGENTS,
        "api_url": API_URL,
        "tls_san": TLS_SAN,
        "application_host": APPLICATION_HOST,
        "application_connect_host": APPLICATION_CONNECT_HOST,
        "developer_iam_issuer": DEVELOPER_IAM_ISSUER,
        "grafana_origin": GRAFANA_ORIGIN,
        "grafana_entrypoint_http": GRAFANA_ENTRYPOINT_HTTP,
        "probe_namespace": PROBE_NAMESPACE,
        "probe_service": PROBE_SERVICE,
        "developer_namespace": DEVELOPER_NAMESPACE,
        "disposable_namespace": DISPOSABLE_NAMESPACE,
        "disposable_client_namespace": DISPOSABLE_CLIENT_NAMESPACE,
        "disposable_iam_issuer": DISPOSABLE_IAM_ISSUER,
        "smoke_entrypoint_http": SMOKE_ENTRYPOINT_HTTP,
        "smoke_entrypoint_https": SMOKE_ENTRYPOINT_HTTPS,
        "fixture_entrypoint_https": FIXTURE_ENTRYPOINT_HTTPS,
        "developer_image_tag": DEVELOPER_IMAGE_TAG,
        "image_registry": IMAGE_REGISTRY,
        "kubeconfig": str(kubeconfig_path(root)),
        "state_dir": str(state_dir(root)),
        "reset_command": "k3d.sh destroy --yes",
        "k3d_version": versions["K3D_VERSION"],
        "kubectl_version": versions["KUBECTL_VERSION"],
        "k3s_image": versions["K3S_IMAGE"],
        "registry_name": REGISTRY_NAME,
        "registry_image": versions["K3D_REGISTRY_DOCKERD_IMAGE"],
        "probes_manifest": str(root / "deploy" / "k3d" / "probes" / "manifests.yaml"),
        "kubeconfig_update_default": False,
        "kubeconfig_switch_context": False,
        "k3s_args": [f"--tls-san={TLS_SAN}@server:0"],
        "destructive": admitted_command in DESTRUCTIVE_COMMANDS,
        "host_bindings": {
            label: binding.as_host_port() for label, binding in bindings.items()
        },
        "images": [
            {
                **asdict(image),
                "dockerfile_path": str(root / image.dockerfile),
                "context_path": str(root / image.context),
                "reference": image.reference(DEVELOPER_IMAGE_TAG),
            }
            for image in images
        ],
    }


def build_parser() -> argparse.ArgumentParser:
    parser = argparse.ArgumentParser(description="Resolve ShareWise local k3d launch decisions")
    parser.add_argument("command", help="up, down, destroy, status, logs or grafana")
    parser.add_argument(
        "--yes",
        action="store_true",
        help="Confirm a destructive command. Required for destroy.",
    )
    parser.add_argument(
        "--cluster",
        default=None,
        help="Cluster name. Only the local development cluster is admitted.",
    )
    parser.add_argument(
        "--checkout",
        type=Path,
        default=None,
        help="Repository checkout. Defaults to the tree that contains this module.",
    )
    parser.add_argument(
        "--images",
        type=Path,
        default=None,
        help="Image list. Defaults to deploy/k3d/images.txt in the checkout.",
    )
    parser.add_argument(
        "--versions",
        type=Path,
        default=None,
        help="Client version file. Defaults to deploy/k3d/versions.env in the checkout.",
    )
    return parser


def plan_from_args(args: argparse.Namespace) -> dict[str, object]:
    return plan(
        args.command,
        checkout=args.checkout,
        cluster=args.cluster,
        confirm=args.yes,
        images_file=args.images,
        versions_file=args.versions,
    )


def main(argv: Sequence[str] | None = None) -> int:
    parser = build_parser()
    try:
        args = parser.parse_args(argv)
        document = plan_from_args(args)
    except LaunchError as error:
        print(error, file=sys.stderr)
        return 2
    json.dump(document, sys.stdout, indent=2, sort_keys=True)
    sys.stdout.write("\n")
    return 0


if __name__ == "__main__":
    sys.exit(main())

#!/usr/bin/env python3
"""Resolve isolated staging k3d cluster lifecycle decisions.

Staging is a separate cluster from the developer launcher. It admits only
sharewise-staging-k3d and publishes the canonical origin
https://sharewise-staging.hoeft.foo on host ports that do not collide with
developer or disposable k3d. Flux reconciles the staging overlay from Git;
this module does not rewrite images, parse tokens or generate manifests.
"""

from __future__ import annotations

import argparse
import json
import subprocess
import sys
from collections.abc import Mapping, Sequence
from pathlib import Path

_K3D = Path(__file__).resolve().parent
if str(_K3D) not in sys.path:
    sys.path.insert(0, str(_K3D))

from infra import cluster_dir  # noqa: E402
from launch import (  # noqa: E402
    APPLICATION_CONNECT_HOST,
    API_BIND,
    DEVELOPER_OWN_HOST_PORTS,
    HostBinding,
    LaunchError,
    RESERVED_HOST_PORTS,
    STAGING_API_PORT,
    STAGING_CLUSTER_NAME,
    STAGING_HTTP_PORT,
    STAGING_HTTPS_PORT,
    TLS_SAN,
    default_checkout,
    load_versions,
    validate_host_ports,
    versions_path,
)

COMMANDS = (
    "up",
    "down",
    "destroy",
    "status",
    "logs",
    "apply",
    "encrypt",
    "secrets",
    "connector",
    "restart",
    "flux",
    "bootstrap",
)
DESTRUCTIVE_COMMANDS = frozenset({"destroy"})
WORKLOAD_COMMANDS = frozenset(
    {"up", "apply", "encrypt", "secrets", "connector", "restart", "flux", "bootstrap"}
)
APPLICATION_NAMESPACE = "sharewise"
DEFAULT_INFRA_BRANCH = "main"
STAGING_ORIGIN_HOST = "sharewise-staging.hoeft.foo"
STAGING_ORIGIN = f"https://{STAGING_ORIGIN_HOST}"
DEVELOPER_KUBECONFIG_NAME = "kubeconfig"
DELETED_STAGING_CERTIFICATES = (
    "finance-service-signing",
    "groups-service-signing",
)


def state_dir(checkout: Path) -> Path:
    return checkout.resolve() / "deploy" / ".k3d" / "staging"


def kubeconfig_path(checkout: Path) -> Path:
    return state_dir(checkout) / "kubeconfig"


def developer_kubeconfig_path(checkout: Path) -> Path:
    return checkout.resolve() / "deploy" / ".k3d" / DEVELOPER_KUBECONFIG_NAME


def overlay_path(checkout: Path, *, environ: Mapping[str, str] | None = None) -> Path:
    return cluster_dir(checkout, environ=environ) / "overlays" / "staging"


def connector_overlay_path(checkout: Path, *, environ: Mapping[str, str] | None = None) -> Path:
    return cluster_dir(checkout, environ=environ) / "overlays" / "cloudflared"


def secrets_path(checkout: Path, *, environ: Mapping[str, str] | None = None) -> Path:
    return overlay_path(checkout, environ=environ) / "secrets" / "secrets.enc.yaml"


def age_key_path(checkout: Path) -> Path:
    return checkout.resolve() / "deploy" / ".k3d" / "sops-age-staging.key"


def resolve_cluster(name: str | None) -> str:
    cluster = STAGING_CLUSTER_NAME if name is None or name == "" else name
    if cluster != STAGING_CLUSTER_NAME:
        raise LaunchError(
            f"Staging operations are scoped to {STAGING_CLUSTER_NAME}: {cluster}"
        )
    return cluster


def resolve_command(command: str, *, confirm: bool) -> str:
    if command not in COMMANDS:
        raise LaunchError(f"Unknown staging command: {command}")
    if command in DESTRUCTIVE_COMMANDS and not confirm:
        raise LaunchError("destroy requires --yes")
    if confirm and command not in DESTRUCTIVE_COMMANDS:
        raise LaunchError(f"{command} does not accept --yes")
    return command


def admit_infra_branch(name: str) -> str:
    """Admit a literal Git branch name. Does not contact a remote or expand shorthand."""
    if name == "" or any(ch.isspace() for ch in name) or name != name.strip():
        raise LaunchError(f"Invalid infrastructure branch: {name!r}")
    try:
        completed = subprocess.run(
            ["git", "check-ref-format", f"refs/heads/{name}"],
            check=False,
            capture_output=True,
            text=True,
        )
    except OSError as error:
        raise LaunchError("git check-ref-format is not available") from error
    if completed.returncode != 0:
        raise LaunchError(f"Invalid infrastructure branch: {name!r}")
    return name


def resolve_infra_branch_flag(command: str, value: str | None) -> str:
    if value is None:
        return ""
    if command != "bootstrap":
        raise LaunchError(f"{command} does not accept --infra-branch")
    return admit_infra_branch(value)


def host_bindings() -> dict[str, HostBinding]:
    return {
        "api": HostBinding(API_BIND, STAGING_API_PORT),
        "http": HostBinding(API_BIND, STAGING_HTTP_PORT),
        "https": HostBinding(API_BIND, STAGING_HTTPS_PORT),
    }


def staging_reserved_ports() -> frozenset[int]:
    compose_ports = RESERVED_HOST_PORTS - frozenset(
        {STAGING_API_PORT, STAGING_HTTP_PORT, STAGING_HTTPS_PORT}
    )
    return compose_ports | DEVELOPER_OWN_HOST_PORTS


def plan(
    command: str,
    *,
    checkout: Path | None = None,
    cluster: str | None = None,
    confirm: bool = False,
    versions_file: Path | None = None,
    infra_branch: str | None = None,
    environ: Mapping[str, str] | None = None,
) -> dict[str, object]:
    admitted_command = resolve_command(command, confirm=confirm)
    admitted_branch = resolve_infra_branch_flag(admitted_command, infra_branch)
    admitted_cluster = resolve_cluster(cluster)
    root = default_checkout() if checkout is None else checkout.resolve()
    bindings = host_bindings()
    validate_host_ports(bindings, reserved=staging_reserved_ports())
    versions = load_versions(versions_path(root) if versions_file is None else versions_file)
    overlay = ""
    connector_overlay = ""
    secrets = ""
    if admitted_command in WORKLOAD_COMMANDS:
        overlay = str(overlay_path(root, environ=environ))
        connector_overlay = str(connector_overlay_path(root, environ=environ))
        secrets = str(secrets_path(root, environ=environ))
    return {
        "command": admitted_command,
        "checkout": str(root),
        "cluster": admitted_cluster,
        "servers": 1,
        "agents": 0,
        "api_url": f"https://{TLS_SAN}:{STAGING_API_PORT}",
        "tls_san": TLS_SAN,
        "application_host": STAGING_ORIGIN_HOST,
        "application_connect_host": APPLICATION_CONNECT_HOST,
        "application_namespace": APPLICATION_NAMESPACE,
        "staging_iam_issuer": STAGING_ORIGIN,
        "kubeconfig": str(kubeconfig_path(root)),
        "developer_kubeconfig": str(developer_kubeconfig_path(root)),
        "state_dir": str(state_dir(root)),
        "overlay": overlay,
        "connector_overlay": connector_overlay,
        "secrets": secrets,
        "age_key": str(age_key_path(root)),
        "flux_overlay": str(cluster_dir(root, environ=environ) / "flux" / "staging") if overlay else "",
        "flux_git": str(root / "deploy" / ".k3d" / "flux-git"),
        "infra_branch": admitted_branch,
        "reset_command": "staging-k3d.sh destroy --yes",
        "k3d_version": versions["K3D_VERSION"],
        "kubectl_version": versions["KUBECTL_VERSION"],
        "k3s_image": versions["K3S_IMAGE"],
        "kubeconfig_update_default": False,
        "kubeconfig_switch_context": False,
        "k3s_args": [f"--tls-san={TLS_SAN}@server:0"],
        "destructive": admitted_command in DESTRUCTIVE_COMMANDS,
        "host_bindings": {
            label: binding.as_host_port() for label, binding in bindings.items()
        },
    }


def build_parser() -> argparse.ArgumentParser:
    parser = argparse.ArgumentParser(
        description="Resolve ShareWise isolated staging k3d lifecycle decisions"
    )
    parser.add_argument(
        "command",
        help="up, down, destroy, status, logs, flux, bootstrap, encrypt, secrets, connector or restart",
    )
    parser.add_argument(
        "--yes",
        action="store_true",
        help="Confirm a destructive command. Required for destroy.",
    )
    parser.add_argument(
        "--cluster",
        default=None,
        help="Cluster name. Only the isolated staging cluster is admitted.",
    )
    parser.add_argument(
        "--checkout",
        type=Path,
        default=None,
        help="Repository checkout. Defaults to the tree that contains this module.",
    )
    parser.add_argument(
        "--versions",
        type=Path,
        default=None,
        help="Client version file. Defaults to deploy/k3d/versions.env in the checkout.",
    )
    parser.add_argument(
        "--infra-branch",
        default=None,
        help=(
            "Remote infrastructure Git branch for Flux. Bootstrap only. "
            f"Default on a fresh cluster is {DEFAULT_INFRA_BRANCH}; "
            "re-bootstrap without this flag keeps the live GitRepository branch."
        ),
    )
    return parser


def plan_from_args(args: argparse.Namespace) -> dict[str, object]:
    return plan(
        args.command,
        checkout=args.checkout,
        cluster=args.cluster,
        confirm=args.yes,
        versions_file=args.versions,
        infra_branch=args.infra_branch,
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

#!/usr/bin/env python3
"""Resolve isolated staging k3d launch decisions before any cluster mutation.

Staging is a separate cluster from the developer launcher. It admits only
sharewise-staging-k3d, uses digest-pinned GitLab release images, and publishes
https://localhost:28447 on host ports that do not collide with developer or
disposable k3d. Decisions live here so the runner cannot reimplement them.
"""

from __future__ import annotations

import argparse
import base64
import importlib.util
import json
import re
import stat
import sys
from collections.abc import Mapping, Sequence
from dataclasses import dataclass
from pathlib import Path

_K3D = Path(__file__).resolve().parent
if str(_K3D) not in sys.path:
    sys.path.insert(0, str(_K3D))

from launch import (  # noqa: E402
    APPLICATION_CONNECT_HOST,
    APPLICATION_HOST,
    API_BIND,
    DEVELOPER_OWN_HOST_PORTS,
    HostBinding,
    LaunchError,
    RESERVED_HOST_PORTS,
    STAGING_API_PORT,
    STAGING_CLUSTER_NAME,
    STAGING_HTTP_PORT,
    STAGING_HTTPS_PORT,
    STAGING_IAM_ISSUER,
    TLS_SAN,
    default_checkout,
    load_versions,
    validate_host_ports,
    versions_path,
)

COMMANDS = ("up", "down", "destroy", "status", "logs", "smoke")
DESTRUCTIVE_COMMANDS = frozenset({"destroy"})
COMMANDS_REQUIRING_RELEASE = frozenset({"up", "smoke"})
PLACEHOLDER_REGISTRY = "registry.example.invalid"
APPLICATION_NAMESPACE = "sharewise"
STAGING_TUNNEL_HOST = "sharewise-staging.hoeft.foo"
STAGING_TUNNEL_ORIGIN = f"https://{STAGING_TUNNEL_HOST}"
STAGING_TUNNEL_OVERLAY = "staging-tunnel"
DEVELOPER_KUBECONFIG_NAME = "kubeconfig"
UUID_PATTERN = re.compile(
    r"^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$",
    re.IGNORECASE,
)
DIGEST_REF_PATTERN = re.compile(
    r"^([a-z0-9.-]+(?:/[A-Za-z0-9._-]+)*)@sha256:([0-9a-f]{64})$"
)
STAGING_LEAF_CERTIFICATES = (
    "iam-signing",
    "groups-signing",
    "transport-backend",
    "sharewise-tls",
)
DELETED_STAGING_CERTIFICATES = (
    "finance-service-signing",
    "groups-service-signing",
)


def _descriptor_module():
    path = Path(__file__).resolve().parents[1] / "scripts" / "release-descriptor.py"
    spec = importlib.util.spec_from_file_location("sharewise_release_descriptor", path)
    if spec is None or spec.loader is None:
        raise LaunchError(f"Release descriptor module not found: {path}")
    module = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(module)
    return module


def state_dir(checkout: Path) -> Path:
    return checkout.resolve() / "deploy" / ".k3d" / "staging"


def kubeconfig_path(checkout: Path) -> Path:
    return state_dir(checkout) / "kubeconfig"


def developer_kubeconfig_path(checkout: Path) -> Path:
    return checkout.resolve() / "deploy" / ".k3d" / DEVELOPER_KUBECONFIG_NAME


def default_tokens_path(checkout: Path) -> Path:
    return checkout.resolve() / "deploy" / ".k3d" / "staging.tokens"


def default_release_path(checkout: Path) -> Path:
    return state_dir(checkout) / "release.json"


def resolve_cluster(name: str | None) -> str:
    cluster = STAGING_CLUSTER_NAME if name is None or name == "" else name
    if cluster != STAGING_CLUSTER_NAME:
        raise LaunchError(
            f"Staging operations are scoped to {STAGING_CLUSTER_NAME}: {cluster}"
        )
    return cluster


def resolve_command(command: str, *, confirm: bool, tunnel: bool) -> str:
    if command not in COMMANDS:
        raise LaunchError(f"Unknown staging command: {command}")
    if command in DESTRUCTIVE_COMMANDS and not confirm:
        raise LaunchError("destroy requires --yes")
    if confirm and command not in DESTRUCTIVE_COMMANDS:
        raise LaunchError(f"{command} does not accept --yes")
    if tunnel and command != "up":
        raise LaunchError(f"{command} does not accept --tunnel")
    return command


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


@dataclass(frozen=True)
class StagingTokens:
    registry_user: str
    registry_password: str
    tunnel_id: str | None
    connector_token: str | None


def _is_jwt(value: str) -> bool:
    parts = value.split(".")
    return value.startswith("eyJ") and len(parts) == 3 and all(parts)


def _b64url_json(value: str) -> dict[str, object]:
    pad = "=" * ((4 - len(value) % 4) % 4)
    raw = base64.urlsafe_b64decode(value + pad)
    data = json.loads(raw.decode("utf-8"))
    if not isinstance(data, dict):
        raise LaunchError("Cloudflare connector token payload must be a JSON object")
    return data


def connector_credentials(token: str) -> dict[str, str]:
    """Return cloudflared credentials.json fields from a compact or JWT tunnel token."""
    payload: dict[str, object]
    if _is_jwt(token):
        payload = _b64url_json(token.split(".")[1])
    elif token.startswith("eyJ"):
        try:
            payload = _b64url_json(token)
        except (ValueError, json.JSONDecodeError) as error:
            raise LaunchError("Cloudflare connector token is not valid base64 JSON") from error
    else:
        raise LaunchError("Cloudflare connector token must be a JWT or compact credentials blob")
    account = payload.get("a")
    secret = payload.get("s")
    tunnel = payload.get("t")
    if not isinstance(account, str) or not account:
        raise LaunchError("Cloudflare connector token is missing the account tag")
    if not isinstance(secret, str) or not secret:
        raise LaunchError("Cloudflare connector token is missing the tunnel secret")
    if not isinstance(tunnel, str) or not UUID_PATTERN.fullmatch(tunnel):
        raise LaunchError("Cloudflare connector token is missing a tunnel UUID")
    return {
        "AccountTag": account,
        "TunnelSecret": secret,
        "TunnelID": tunnel.lower(),
    }


def _is_connector_token(value: str) -> bool:
    if _is_jwt(value):
        return True
    if not value.startswith("eyJ"):
        return False
    try:
        connector_credentials(value)
    except LaunchError:
        return False
    return True


def parse_tokens(path: Path) -> StagingTokens:
    if not path.is_file():
        raise LaunchError(f"Staging token file not found: {path}")
    mode = path.stat().st_mode
    if mode & (stat.S_IRWXG | stat.S_IRWXO):
        path.chmod(0o600)
    text = path.read_text(encoding="utf-8")
    section = ""
    registry_user = ""
    registry_password = ""
    tunnel_id: str | None = None
    connector_token: str | None = None
    for raw in text.splitlines():
        stripped = raw.strip()
        if not stripped:
            continue
        if stripped.startswith("#"):
            lowered = stripped.lower()
            if "gitlab" in lowered:
                section = "gitlab"
            elif "cloudflare" in lowered or "tunnel" in lowered:
                section = "tunnel"
            else:
                section = ""
            continue
        if section == "gitlab":
            if not registry_user:
                registry_user = stripped
            elif not registry_password:
                registry_password = stripped
            else:
                raise LaunchError("Staging token file has extra GitLab registry lines")
        elif section == "tunnel":
            if UUID_PATTERN.fullmatch(stripped):
                value = stripped.lower()
                if tunnel_id is not None and tunnel_id != value:
                    raise LaunchError("Staging token file names more than one Cloudflare tunnel UUID")
                tunnel_id = value
            elif _is_connector_token(stripped):
                if connector_token is not None:
                    raise LaunchError("Staging token file has extra Cloudflare connector tokens")
                connector_token = stripped
                token_id = connector_credentials(stripped)["TunnelID"]
                if tunnel_id is not None and tunnel_id != token_id:
                    raise LaunchError("Cloudflare tunnel UUID does not match the connector token")
                tunnel_id = token_id
            else:
                raise LaunchError(
                    "Cloudflare tunnel value must be a connector token or a tunnel UUID"
                )
        else:
            raise LaunchError("Staging token file has a value outside a known section")
    if not registry_user or not registry_password:
        raise LaunchError("Staging token file is missing GitLab registry pull credentials")
    return StagingTokens(
        registry_user=registry_user,
        registry_password=registry_password,
        tunnel_id=tunnel_id,
        connector_token=connector_token,
    )


def split_digest_ref(ref: str) -> tuple[str, str]:
    match = DIGEST_REF_PATTERN.fullmatch(ref)
    if match is None:
        raise LaunchError(f"Image reference is not a digest pin: {ref}")
    return match.group(1), f"sha256:{match.group(2)}"


def load_release(path: Path) -> dict[str, object]:
    if not path.is_file():
        raise LaunchError(
            f"Release descriptor not found: {path}. Pass --release with the "
            "GitLab image-release/release.json artifact, or copy it to "
            "deploy/.k3d/staging/release.json."
        )
    try:
        data = json.loads(path.read_text(encoding="utf-8"))
    except json.JSONDecodeError as error:
        raise LaunchError(f"Release descriptor is not JSON: {path}") from error
    if not isinstance(data, dict):
        raise LaunchError("Release descriptor must be a JSON object")
    descriptor = _descriptor_module()
    version = data.get("version")
    if not isinstance(version, str):
        raise LaunchError("Release descriptor must name a version")
    match = descriptor.VERSION.match(version)
    if match is None:
        raise LaunchError(f"invalid release version: {version!r}")
    preview = match.group(2) is not None
    try:
        return descriptor.validate_descriptor(data, version, preview)
    except descriptor.ReleaseError as error:
        raise LaunchError(str(error)) from error


def rewrite_staging_images(kustomization: Path, backend_ref: str, frontend_ref: str) -> None:
    if not kustomization.is_file():
        raise LaunchError(f"Staging overlay kustomization not found: {kustomization}")
    backend_name, backend_digest = split_digest_ref(backend_ref)
    frontend_name, frontend_digest = split_digest_ref(frontend_ref)
    original = kustomization.read_text(encoding="utf-8")
    if PLACEHOLDER_REGISTRY not in original:
        raise LaunchError(
            f"{kustomization} does not contain placeholder registry images to rewrite"
        )
    rewritten = original
    rewritten = _replace_image_entry(
        rewritten,
        name="dev.sharewise.local/backend",
        new_name=backend_name,
        digest=backend_digest,
    )
    rewritten = _replace_image_entry(
        rewritten,
        name="dev.sharewise.local/frontend",
        new_name=frontend_name,
        digest=frontend_digest,
    )
    if PLACEHOLDER_REGISTRY in rewritten:
        raise LaunchError("Rewritten staging overlay still names the placeholder registry")
    kustomization.write_text(rewritten, encoding="utf-8")


def _replace_image_entry(text: str, *, name: str, new_name: str, digest: str) -> str:
    pattern = re.compile(
        rf"(  - name: {re.escape(name)}\n    newName: )[^\n]+(\n    digest: )sha256:[0-9a-f]{{64}}"
    )
    replaced, count = pattern.subn(rf"\g<1>{new_name}\g<2>{digest}", text, count=1)
    if count != 1:
        raise LaunchError(f"Staging overlay is missing image entry {name}")
    return replaced


def plan(
    command: str,
    *,
    checkout: Path | None = None,
    cluster: str | None = None,
    confirm: bool = False,
    tunnel: bool = False,
    release_file: Path | None = None,
    tokens_file: Path | None = None,
    versions_file: Path | None = None,
) -> dict[str, object]:
    admitted_command = resolve_command(command, confirm=confirm, tunnel=tunnel)
    admitted_cluster = resolve_cluster(cluster)
    root = default_checkout() if checkout is None else checkout.resolve()
    bindings = host_bindings()
    validate_host_ports(bindings, reserved=staging_reserved_ports())
    versions = load_versions(versions_path(root) if versions_file is None else versions_file)
    cloudflared_image = versions.get("CLOUDFLARED_IMAGE", "")
    if tunnel:
        if not isinstance(cloudflared_image, str) or "@sha256:" not in cloudflared_image:
            raise LaunchError(
                "CLOUDFLARED_IMAGE must be digest-pinned in deploy/k3d/versions.env before --tunnel"
            )
    release_path = default_release_path(root) if release_file is None else release_file
    tokens_path = default_tokens_path(root) if tokens_file is None else tokens_file
    images: dict[str, dict[str, str]] = {}
    release_meta: dict[str, str] = {}
    if admitted_command in COMMANDS_REQUIRING_RELEASE:
        document = load_release(release_path)
        raw_images = document["images"]
        if not isinstance(raw_images, dict):
            raise LaunchError("Release descriptor images must be an object")
        for role, image in raw_images.items():
            if not isinstance(image, dict):
                raise LaunchError(f"Release descriptor {role} image must be an object")
            images[str(role)] = {
                "ref": str(image["ref"]),
                "target": str(image["target"]),
            }
        if document.get("version"):
            release_meta["version"] = str(document["version"])
        if document.get("commit"):
            release_meta["commit"] = str(document["commit"])
    return {
        "command": admitted_command,
        "checkout": str(root),
        "cluster": admitted_cluster,
        "servers": 1,
        "agents": 0,
        "api_url": f"https://{TLS_SAN}:{STAGING_API_PORT}",
        "tls_san": TLS_SAN,
        "application_host": APPLICATION_HOST,
        "application_connect_host": APPLICATION_CONNECT_HOST,
        "application_namespace": APPLICATION_NAMESPACE,
        "staging_iam_issuer": STAGING_IAM_ISSUER,
        "kubeconfig": str(kubeconfig_path(root)),
        "developer_kubeconfig": str(developer_kubeconfig_path(root)),
        "state_dir": str(state_dir(root)),
        "reset_command": "staging-k3d.sh destroy --yes",
        "overlay": str(root / "deploy" / "cluster" / "overlays" / "staging"),
        "tunnel_overlay": str(root / "deploy" / "cluster" / "overlays" / STAGING_TUNNEL_OVERLAY),
        "staging_tunnel_origin": STAGING_TUNNEL_ORIGIN,
        "tokens_path": str(tokens_path),
        "release_path": str(release_path),
        "k3d_version": versions["K3D_VERSION"],
        "kubectl_version": versions["KUBECTL_VERSION"],
        "k3s_image": versions["K3S_IMAGE"],
        "cloudflared_image": cloudflared_image,
        "kubeconfig_update_default": False,
        "kubeconfig_switch_context": False,
        "k3s_args": [f"--tls-san={TLS_SAN}@server:0"],
        "destructive": admitted_command in DESTRUCTIVE_COMMANDS,
        "tunnel": tunnel,
        "host_bindings": {
            label: binding.as_host_port() for label, binding in bindings.items()
        },
        "images": images,
        "release": release_meta,
    }


def build_parser() -> argparse.ArgumentParser:
    parser = argparse.ArgumentParser(
        description="Resolve ShareWise isolated staging k3d launch decisions"
    )
    parser.add_argument("command", help="up, down, destroy, status, logs or smoke")
    parser.add_argument(
        "--yes",
        action="store_true",
        help="Confirm a destructive command. Required for destroy.",
    )
    parser.add_argument(
        "--tunnel",
        action="store_true",
        help="Run optional cloudflared against Traefik. Staging origin stays localhost.",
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
        "--release",
        type=Path,
        default=None,
        help="Release descriptor JSON. Defaults to deploy/.k3d/staging/release.json.",
    )
    parser.add_argument(
        "--tokens",
        type=Path,
        default=None,
        help="Gitignored token file. Defaults to deploy/.k3d/staging.tokens.",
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
        tunnel=args.tunnel,
        release_file=args.release,
        tokens_file=args.tokens,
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

"""Pinned Flux controller install and staging GitOps bootstrap."""

from __future__ import annotations

import hashlib
import os
import sys
import tempfile
import urllib.request
from collections.abc import Mapping
from pathlib import Path

_K3D = Path(__file__).resolve().parent
if str(_K3D) not in sys.path:
    sys.path.insert(0, str(_K3D))

from infra import cluster_dir  # noqa: E402
from launch import load_versions, versions_path  # noqa: E402
from runtime import (  # noqa: E402
    ClusterError,
    Execute,
    _kubectl,
    _kubectl_apply_text,
    inspect_namespaced,
    progress,
)


def _sha256(path: Path) -> str:
    digest = hashlib.sha256()
    with path.open("rb") as handle:
        for chunk in iter(lambda: handle.read(1024 * 1024), b""):
            digest.update(chunk)
    return digest.hexdigest()


def _cached_flux_manifest(plan: Mapping[str, object], versions: Mapping[str, str]) -> Path:
    cache = Path(str(plan["state_dir"])) / "cache"
    cache.mkdir(parents=True, exist_ok=True)
    dest = cache / f"flux-{versions['FLUX_VERSION']}.yaml"
    expected = versions["FLUX_INSTALL_SHA256"]
    if dest.is_file() and _sha256(dest) == expected:
        return dest
    url = versions["FLUX_INSTALL_URL"]
    if not url.startswith("https://github.com/fluxcd/flux2/releases/download/"):
        raise ClusterError("Flux install URL is not the pinned GitHub release")
    tmp = dest.with_suffix(".yaml.partial")
    try:
        urllib.request.urlretrieve(url, tmp)
        actual = _sha256(tmp)
        if actual != expected:
            raise ClusterError(
                f"Flux install checksum mismatch: expected {expected}, got {actual}"
            )
        tmp.replace(dest)
    finally:
        if tmp.exists():
            tmp.unlink(missing_ok=True)
    return dest


def ensure_flux(
    plan: Mapping[str, object],
    tools: Mapping[str, str],
    run: Execute,
) -> None:
    if inspect_namespaced(plan, tools, run, "deployment", "source-controller", "flux-system"):
        _wait_flux(plan, tools, run)
        return
    versions = load_versions(versions_path(Path(str(plan["checkout"]))))
    for key in ("FLUX_VERSION", "FLUX_INSTALL_URL", "FLUX_INSTALL_SHA256"):
        if key not in versions or not versions[key]:
            raise ClusterError(f"Missing required version key: {key}")
    manifest = _cached_flux_manifest(plan, versions)
    progress(f"Installing Flux {versions['FLUX_VERSION']}")
    _kubectl(plan, tools, run, ["apply", "-f", str(manifest)])
    _wait_flux(plan, tools, run)


def _wait_flux(
    plan: Mapping[str, object],
    tools: Mapping[str, str],
    run: Execute,
) -> None:
    for name in (
        "source-controller",
        "kustomize-controller",
        "helm-controller",
        "notification-controller",
    ):
        _kubectl(
            plan,
            tools,
            run,
            [
                "-n",
                "flux-system",
                "rollout",
                "status",
                f"deployment/{name}",
                "--timeout=180s",
            ],
        )


def flux_overlay(checkout: Path) -> Path:
    return cluster_dir(checkout) / "flux" / "staging"


def git_secret_path(checkout: Path) -> Path:
    return Path(str(checkout)).resolve() / "deploy" / ".k3d" / "flux-git"


def _apply_git_secret(
    plan: Mapping[str, object],
    tools: Mapping[str, str],
    run: Execute,
) -> None:
    path = Path(str(plan["flux_git"]))
    if not path.is_file():
        raise ClusterError(
            f"Missing Flux Git credential file at {path}. Write a GitLab deploy-token "
            "username on the first line and the token on the second, mode 0600."
        )
    lines = [line.strip() for line in path.read_text(encoding="utf-8").splitlines() if line.strip()]
    if len(lines) != 2:
        raise ClusterError(f"{path} must contain a username line and a password line")
    username, password = lines[0], lines[1]
    kube = ["--kubeconfig", str(plan["kubeconfig"])]
    progress("Applying flux-system/flux-git")
    with tempfile.TemporaryDirectory() as temp:
        user_file = Path(temp) / "username"
        pass_file = Path(temp) / "password"
        user_file.write_text(username, encoding="utf-8")
        pass_file.write_text(password, encoding="utf-8")
        os.chmod(user_file, 0o600)
        os.chmod(pass_file, 0o600)
        rendered = run([
            tools["kubectl"], *kube, "create", "secret", "generic", "flux-git",
            "-n", "flux-system",
            "--from-file", f"username={user_file}",
            "--from-file", f"password={pass_file}",
            "--dry-run=client", "-o", "yaml",
        ])
    if rendered.returncode != 0:
        detail = (rendered.stderr or rendered.stdout).strip() or f"exit {rendered.returncode}"
        raise ClusterError(f"failed to render flux-git: {detail}")
    _kubectl_apply_text(
        plan, tools, run, rendered.stdout, "apply flux-git", extra_args=("--server-side",),
    )


def _apply_age_secret(
    plan: Mapping[str, object],
    tools: Mapping[str, str],
    run: Execute,
    environ: Mapping[str, str],
) -> None:
    override = environ.get("SOPS_AGE_KEY_FILE")
    key = Path(override) if override else Path(str(plan["age_key"]))
    if not key.is_file():
        raise ClusterError(
            f"Staging age key not found at {key}. Generate one with "
            "age-keygen -pq=false -o deploy/.k3d/sops-age-staging.key"
        )
    kube = ["--kubeconfig", str(plan["kubeconfig"])]
    progress("Applying flux-system/sops-age")
    rendered = run([
        tools["kubectl"], *kube, "create", "secret", "generic", "sops-age",
        "-n", "flux-system",
        "--from-file", f"age.agekey={key}",
        "--dry-run=client", "-o", "yaml",
    ])
    if rendered.returncode != 0:
        detail = (rendered.stderr or rendered.stdout).strip() or f"exit {rendered.returncode}"
        raise ClusterError(f"failed to render sops-age: {detail}")
    _kubectl_apply_text(
        plan, tools, run, rendered.stdout, "apply sops-age", extra_args=("--server-side",),
    )


def bootstrap_flux(
    plan: Mapping[str, object],
    tools: Mapping[str, str],
    run: Execute,
    environ: Mapping[str, str],
) -> None:
    ensure_flux(plan, tools, run)
    overlay = Path(str(plan["flux_overlay"]))
    if not (overlay / "kustomization.yaml").is_file():
        raise ClusterError(f"Flux staging declarations are missing at {overlay}")
    _apply_git_secret(plan, tools, run)
    _apply_age_secret(plan, tools, run, environ)
    progress(f"Applying {overlay}")
    _kubectl(plan, tools, run, ["apply", "-k", str(overlay)])
    progress(
        "Flux owns staging. Manual overlay apply is retired. "
        "Commit reviewed secrets.enc.yaml to the infrastructure repository "
        "and add it to cluster/overlays/staging before SOPS decryption can "
        "create environment Secrets."
    )

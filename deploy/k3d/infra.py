"""Resolve the gitignored nested ShareWise infrastructure checkout.

The application repository does not twin-maintain cluster manifests. Tooling
selects an explicit checkout, reports missing inputs, and never fetches or
rebases it.
"""

from __future__ import annotations

import os
import subprocess
import sys
from collections.abc import Mapping
from pathlib import Path

_K3D = Path(__file__).resolve().parent
if str(_K3D) not in sys.path:
    sys.path.insert(0, str(_K3D))

from launch import LaunchError  # noqa: E402

INFRA_ENV = "SHAREWISE_INFRA_CHECKOUT"
CLONE_URL = "git@gitlab.gwdg.de:min-favs/infrastructure.git"
MARKER = "cluster/base/kustomization.yaml"
DEVCONTAINER_CHECKOUT = "/workspace/deploy/.infra/infrastructure"


def _is_infra_root(path: Path) -> bool:
    return (path / MARKER).is_file()


def resolve_infra_checkout(
    app_root: Path,
    *,
    environ: Mapping[str, str] | None = None,
) -> Path:
    """Return the worktree named by SHAREWISE_INFRA_CHECKOUT. Missing or invalid input fails closed."""
    env = os.environ if environ is None else environ
    raw = env.get(INFRA_ENV)
    if raw is None or not str(raw).strip():
        raise LaunchError(
            f"{INFRA_ENV} is unset. Clone {CLONE_URL} and set {INFRA_ENV} to that "
            f"worktree so {MARKER} exists. The Dev Container default is {DEVCONTAINER_CHECKOUT}."
        )
    path = Path(str(raw).strip()).expanduser()
    if not path.is_absolute():
        path = app_root.resolve() / path
    try:
        path = path.resolve()
        exists = path.is_dir()
        marked = _is_infra_root(path)
    except (OSError, RuntimeError) as error:
        raise LaunchError(
            f"{INFRA_ENV}={raw} is not a ShareWise infrastructure checkout"
        ) from error
    if not exists:
        raise LaunchError(f"{INFRA_ENV}={path} does not exist")
    if not marked:
        raise LaunchError(
            f"{INFRA_ENV}={path} is not a ShareWise infrastructure checkout "
            f"(missing {MARKER})"
        )
    return path


def cluster_dir(app_root: Path, *, environ: Mapping[str, str] | None = None) -> Path:
    return resolve_infra_checkout(app_root, environ=environ) / "cluster"


def workload_components(cluster: Path) -> list[Path]:
    """The components that the k3d workloads need; an older infrastructure checkout lacks some."""
    components = [cluster / "components" / name for name in ("broker", "messaging-gateway")]
    for component in components:
        if not (component / "kustomization.yaml").is_file():
            raise LaunchError(f"Missing component at {component}. Update the infrastructure checkout.")
    return components


def infra_identity(path: Path) -> tuple[str, str]:
    """Return HEAD and the porcelain worktree status of the infrastructure checkout."""
    path = path.resolve()
    toplevel = subprocess.run(
        ["git", "-C", str(path), "rev-parse", "--show-toplevel"],
        text=True, capture_output=True, check=False,
    )
    if toplevel.returncode != 0:
        raise LaunchError(f"Cannot read the infrastructure revision from {path}")
    git_root = Path(toplevel.stdout.strip()).resolve()
    if git_root != path:
        raise LaunchError(
            f"{path} is not an infrastructure git worktree (git root is {git_root})"
        )
    revision = subprocess.run(
        ["git", "-C", str(path), "rev-parse", "HEAD"],
        text=True, capture_output=True, check=False,
    )
    if revision.returncode != 0:
        raise LaunchError(f"Cannot read the infrastructure revision from {path}")
    dirty = subprocess.run(
        ["git", "-C", str(path), "status", "--porcelain"],
        text=True, capture_output=True, check=False,
    )
    if dirty.returncode != 0:
        raise LaunchError(f"Cannot read the infrastructure worktree status from {path}")
    return revision.stdout.strip(), dirty.stdout


def describe_identity(path: Path) -> str:
    try:
        revision, dirty = infra_identity(path)
    except LaunchError:
        return f"{path} (unrevisioned)"
    return f"{revision}{' (dirty)' if dirty else ''}"

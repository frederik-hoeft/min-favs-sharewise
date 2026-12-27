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
NESTED_DIR = Path("deploy") / ".infra"
MARKER = "cluster/base/kustomization.yaml"


def _is_infra_root(path: Path) -> bool:
    return (path / MARKER).is_file()


def default_candidates(app_root: Path) -> tuple[Path, ...]:
    nested = app_root.resolve() / NESTED_DIR
    return (nested, nested / "sharewise-infra")


def resolve_infra_checkout(
    app_root: Path,
    *,
    environ: Mapping[str, str] | None = None,
) -> Path:
    """Return the infrastructure worktree. Missing or invalid input fails closed."""
    env = os.environ if environ is None else environ
    override = env.get(INFRA_ENV)
    if override:
        path = Path(override).expanduser()
        if not path.is_absolute():
            path = app_root.resolve() / path
        path = path.resolve()
        if not _is_infra_root(path):
            raise LaunchError(
                f"{INFRA_ENV}={path} is not a ShareWise infrastructure checkout "
                f"(missing {MARKER})"
            )
        return path
    found: list[Path] = []
    for candidate in default_candidates(app_root):
        if _is_infra_root(candidate):
            resolved = candidate.resolve()
            if resolved not in found:
                found.append(resolved)
    if not found:
        raise LaunchError(
            "Missing infrastructure checkout. Clone "
            "git@gitlab.gwdg.de:min-favs/infrastructure.git to "
            f"deploy/.infra/sharewise-infra so {MARKER} exists, or set {INFRA_ENV}."
        )
    if len(found) > 1:
        raise LaunchError(
            "Multiple infrastructure checkouts found ("
            + ", ".join(str(path) for path in found)
            + f"). Set {INFRA_ENV} to the intended worktree."
        )
    return found[0]


def cluster_dir(app_root: Path, *, environ: Mapping[str, str] | None = None) -> Path:
    return resolve_infra_checkout(app_root, environ=environ) / "cluster"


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

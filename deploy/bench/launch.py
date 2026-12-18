#!/usr/bin/env python3
"""Resolve benchmark Compose project, paths and client-network attachment.

Decisions live here so the launcher shell cannot reimplement them. A rejected
project name fails before any container CLI invocation is possible.
"""

from __future__ import annotations

import argparse
import json
import os
import re
import sys
from collections.abc import Mapping
from pathlib import Path


DEFAULT_PROJECT = "sharewise-local-bench"
PROJECT_PATTERN = re.compile(r"^sharewise-local-bench[a-z0-9_-]*$")
EDGE_NETWORK = "edge"
FORBIDDEN_SERVICES = ("backend", "frontend", "postgres")
FORBIDDEN_NETWORKS = ("data",)


class LaunchError(ValueError):
    """The requested benchmark project or checkout cannot be used."""


def resolve_project(name: str | None) -> str:
    """Admit only the dedicated bench prefix. Smoke, local and other names fail."""
    project = DEFAULT_PROJECT if name is None or name == "" else name
    if not PROJECT_PATTERN.fullmatch(project):
        raise LaunchError(
            f"Benchmark project must use the reserved {DEFAULT_PROJECT} prefix: {project}"
        )
    return project


def resolve_paths(harness: Path, sut: Path | None = None) -> dict[str, Path]:
    """Compose files come from the system under test; reports stay in the harness."""
    harness_root = harness.resolve()
    sut_root = harness_root if sut is None else sut.resolve()
    return {
        "harness": harness_root,
        "sut": sut_root,
        "compose_dir": sut_root / "deploy",
        "report_dir": harness_root / "deploy" / ".local" / "bench",
    }


def client_attachment(project: str) -> dict[str, object]:
    """Attach a new client container to the project's edge network only."""
    admitted = resolve_project(project)
    return {
        "project": admitted,
        "network_labels": {
            "com.docker.compose.project": admitted,
            "com.docker.compose.network": EDGE_NETWORK,
        },
        "forbidden_services": list(FORBIDDEN_SERVICES),
        "forbidden_networks": list(FORBIDDEN_NETWORKS),
        "teardown_project": admitted,
        "invoke_sut_cleanup": False,
    }


def plan(
    *,
    harness: Path,
    sut: Path | None = None,
    project: str | None = None,
    environ: Mapping[str, str] | None = None,
) -> dict[str, object]:
    env = os.environ if environ is None else environ
    name = project if project is not None else env.get("SHAREWISE_COMPOSE_BENCH_PROJECT")
    admitted = resolve_project(name)
    paths = resolve_paths(harness, sut)
    attachment = client_attachment(admitted)
    return {
        "project": admitted,
        "compose_dir": str(paths["compose_dir"]),
        "report_dir": str(paths["report_dir"]),
        "harness": str(paths["harness"]),
        "sut": str(paths["sut"]),
        **attachment,
    }


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description="Resolve ShareWise benchmark launch decisions")
    parser.add_argument(
        "--harness",
        type=Path,
        default=Path(__file__).resolve().parents[2],
        help="Harness checkout (owns the report directory)",
    )
    parser.add_argument(
        "--sut",
        type=Path,
        default=None,
        help="System-under-test checkout (owns Compose files). Defaults to the harness.",
    )
    try:
        args = parser.parse_args(argv)
        document = plan(harness=args.harness, sut=args.sut)
    except LaunchError as error:
        print(error, file=sys.stderr)
        return 2
    json.dump(document, sys.stdout, indent=2, sort_keys=True)
    sys.stdout.write("\n")
    return 0


if __name__ == "__main__":
    sys.exit(main())

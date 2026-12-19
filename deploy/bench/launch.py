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
from collections.abc import Mapping, Sequence
from pathlib import Path

_BENCH = Path(__file__).resolve().parent
if str(_BENCH) not in sys.path:
    sys.path.insert(0, str(_BENCH))

import summary as accounting  # noqa: E402
from scenarios import CATALOG, DEFAULT as DEFAULT_SCENARIO  # noqa: E402
from scenarios import UnknownScenario, load as load_scenario  # noqa: E402


DEFAULT_PROJECT = "sharewise-local-bench"
PROJECT_PATTERN = re.compile(r"^sharewise-local-bench[a-z0-9_-]*$")
EDGE_NETWORK = "edge"
FORBIDDEN_SERVICES = ("backend", "frontend", "postgres")
FORBIDDEN_NETWORKS = ("data",)


class LaunchError(ValueError):
    """The requested benchmark project or checkout cannot be used."""


def catalog_names() -> list[str]:
    """Catalog names in declaration order."""
    return list(CATALOG)


def report_file(scenario: str) -> str:
    """Host report file for a catalog scenario."""
    return f"{scenario}.result.json"


def resolve_scenario(name: str | None, environ: Mapping[str, str] | None = None) -> str:
    """Admit only catalog names. Unknown values fail before any container CLI invocation."""
    env = os.environ if environ is None else environ
    resolved = name if name not in (None, "") else env.get("SHAREWISE_BENCH_SCENARIO")
    if resolved is None or resolved == "":
        resolved = DEFAULT_SCENARIO
    try:
        return load_scenario(resolved).NAME
    except UnknownScenario as error:
        raise LaunchError(str(error)) from error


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
    scenario: str | None = None,
    environ: Mapping[str, str] | None = None,
) -> dict[str, object]:
    env = os.environ if environ is None else environ
    name = project if project is not None else env.get("SHAREWISE_COMPOSE_BENCH_PROJECT")
    admitted = resolve_project(name)
    admitted_scenario = resolve_scenario(scenario, env)
    try:
        parameters = accounting.parse_parameters({**dict(env), "SHAREWISE_BENCH_SCENARIO": admitted_scenario})
    except accounting.ParameterError as error:
        raise LaunchError(str(error)) from error
    paths = resolve_paths(harness, sut)
    attachment = client_attachment(admitted)
    return {
        "project": admitted,
        "scenario": admitted_scenario,
        "report_file": report_file(admitted_scenario),
        "client_timeout_seconds": int(parameters["client_timeout_seconds"]),
        "compose_dir": str(paths["compose_dir"]),
        "report_dir": str(paths["report_dir"]),
        "harness": str(paths["harness"]),
        "sut": str(paths["sut"]),
        **attachment,
    }


def compose_volume_names(document: Mapping[str, object]) -> list[str]:
    """Resolved volume names from `docker compose config --format json`."""
    volumes = document.get("volumes")
    if not isinstance(volumes, Mapping) or not volumes:
        raise LaunchError("Compose configuration did not declare named volumes")
    names: list[str] = []
    for key, spec in volumes.items():
        if isinstance(spec, Mapping):
            name = spec.get("name")
            if isinstance(name, str) and name:
                names.append(name)
                continue
        if isinstance(key, str) and key:
            names.append(key)
    if not names:
        raise LaunchError("Compose configuration did not resolve named volumes")
    return names


def compose_identity(document: Mapping[str, object]) -> tuple[str, str]:
    """Project name and public host from `docker compose config --format json`."""
    name = document.get("name")
    project = name if isinstance(name, str) else ""
    services = document.get("services")
    host = ""
    if isinstance(services, Mapping):
        for service in services.values():
            if not isinstance(service, Mapping):
                continue
            environment = service.get("environment")
            found = _environment_value(environment, "SHAREWISE_PUBLIC_HOST")
            if found:
                host = found
    return project, host


def _environment_value(environment: object, key: str) -> str:
    if isinstance(environment, Mapping):
        value = environment.get(key)
        return value if isinstance(value, str) else ""
    if isinstance(environment, Sequence) and not isinstance(environment, (str, bytes)):
        prefix = f"{key}="
        for item in environment:
            if isinstance(item, str) and item.startswith(prefix):
                return item[len(prefix):]
    return ""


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
    parser.add_argument(
        "--scenario",
        default=None,
        help="Named workload scenario. Defaults to hot-spread or SHAREWISE_BENCH_SCENARIO.",
    )
    parser.add_argument(
        "--list-scenarios",
        action="store_true",
        help="Print catalog names in declaration order and exit.",
    )
    parser.add_argument(
        "--compose-identity",
        action="store_true",
        help="Read compose config JSON on stdin and print project name and public host.",
    )
    parser.add_argument(
        "--compose-volumes",
        action="store_true",
        help="Read compose config JSON on stdin and print resolved volume names.",
    )
    try:
        args = parser.parse_args(argv)
        if args.list_scenarios:
            sys.stdout.write("\n".join(catalog_names()) + "\n")
            return 0
        if args.compose_identity:
            project_name, public_host = compose_identity(json.load(sys.stdin))
            sys.stdout.write(f"{project_name}\n{public_host}\n")
            return 0
        if args.compose_volumes:
            names = compose_volume_names(json.load(sys.stdin))
            if names:
                sys.stdout.write("\n".join(names) + "\n")
            return 0
        document = plan(harness=args.harness, sut=args.sut, scenario=args.scenario)
    except LaunchError as error:
        print(error, file=sys.stderr)
        return 2
    json.dump(document, sys.stdout, indent=2, sort_keys=True)
    sys.stdout.write("\n")
    return 0


if __name__ == "__main__":
    sys.exit(main())

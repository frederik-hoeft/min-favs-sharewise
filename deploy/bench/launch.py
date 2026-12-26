#!/usr/bin/env python3
"""Resolve benchmark scenario, report path and client timeout.

Decisions live here so the launcher shell cannot reimplement them.
"""

from __future__ import annotations

import argparse
import json
import os
import sys
from collections.abc import Mapping
from pathlib import Path

_BENCH = Path(__file__).resolve().parent
if str(_BENCH) not in sys.path:
    sys.path.insert(0, str(_BENCH))

import summary as accounting  # noqa: E402
from scenarios import CATALOG, DEFAULT as DEFAULT_SCENARIO  # noqa: E402
from scenarios import UnknownScenario, load as load_scenario  # noqa: E402


class LaunchError(ValueError):
    """The requested benchmark scenario or checkout cannot be used."""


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


def resolve_paths(harness: Path) -> dict[str, Path]:
    """Reports come from the same application checkout as the launcher."""
    harness_root = harness.resolve()
    return {
        "harness": harness_root,
        "report_dir": harness_root / "deploy" / ".local" / "bench",
    }


def plan(
    *,
    harness: Path,
    scenario: str | None = None,
    environ: Mapping[str, str] | None = None,
) -> dict[str, object]:
    env = os.environ if environ is None else environ
    admitted_scenario = resolve_scenario(scenario, env)
    try:
        parameters = accounting.parse_parameters({**dict(env), "SHAREWISE_BENCH_SCENARIO": admitted_scenario})
    except accounting.ParameterError as error:
        raise LaunchError(str(error)) from error
    paths = resolve_paths(harness)
    return {
        "scenario": admitted_scenario,
        "report_file": report_file(admitted_scenario),
        "client_timeout_seconds": int(parameters["client_timeout_seconds"]),
        "report_dir": str(paths["report_dir"]),
        "harness": str(paths["harness"]),
    }


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description="Resolve ShareWise benchmark launch decisions")
    parser.add_argument(
        "--harness",
        type=Path,
        default=Path(__file__).resolve().parents[2],
        help="Application checkout (owns manifests, images and the report directory)",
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
    try:
        args = parser.parse_args(argv)
        if args.list_scenarios:
            sys.stdout.write("\n".join(catalog_names()) + "\n")
            return 0
        document = plan(harness=args.harness, scenario=args.scenario)
    except LaunchError as error:
        print(error, file=sys.stderr)
        return 2
    json.dump(document, sys.stdout, indent=2, sort_keys=True)
    sys.stdout.write("\n")
    return 0


if __name__ == "__main__":
    sys.exit(main())

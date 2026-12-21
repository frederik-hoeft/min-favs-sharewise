#!/usr/bin/env python3
"""Disposable k3d origin for the P9.1a benchmark client."""

from __future__ import annotations

import argparse
import os
import subprocess
import sys
from pathlib import Path

_K3D = Path(__file__).resolve().parent
if str(_K3D) not in sys.path:
    sys.path.insert(0, str(_K3D))

import importlib.util

from cluster import ClusterError, execute, progress  # noqa: E402
from disposable import (  # noqa: E402
    DISPOSABLE_NAMESPACE,
    claim_disposable_origin,
    compatible_sut,
    delete_bench_job,
    deploy,
    occupied_namespaces,
    origin_plan,
    retire_existing_report,
    run_bench_job,
    teardown,
    tools_for,
)
from launch import LaunchError  # noqa: E402

_BENCH_LAUNCH = _K3D.parent / "bench" / "launch.py"
_BENCH_SPEC = importlib.util.spec_from_file_location("sharewise_bench_launch", _BENCH_LAUNCH)
bench_launch = importlib.util.module_from_spec(_BENCH_SPEC)
assert _BENCH_SPEC.loader is not None
sys.modules["sharewise_bench_launch"] = bench_launch
_BENCH_SPEC.loader.exec_module(bench_launch)


def usage() -> str:
    return """Usage: deploy/scripts/bench-k3d.sh [--sut DIR] [--keep] [--scenario NAME | --run-all]

  --sut DIR       System-under-test checkout. Defaults to this harness repository.
  --keep          Preserve the disposable k3d namespaces after the client exits.
  --scenario NAME Named workload (default hot-spread). Unknown names fail before deploy.
  --run-all       Run every catalog scenario sequentially, each with its own report file.

Reports are written under the harness checkout's deploy/.local/bench/<scenario>.result.json.
"""


def git_identity(sut: Path) -> tuple[str, bool]:
    revision = subprocess.run(
        ["git", "-C", str(sut), "rev-parse", "HEAD"],
        text=True, capture_output=True, check=False,
    )
    if revision.returncode != 0:
        raise ClusterError(f"Cannot read the system-under-test revision from {sut}")
    dirty = subprocess.run(
        ["git", "-C", str(sut), "status", "--porcelain"],
        text=True, capture_output=True, check=False,
    )
    if dirty.returncode != 0:
        raise ClusterError(f"Cannot read the system-under-test worktree status from {sut}")
    return revision.stdout.strip(), bool(dirty.stdout.strip())


def run_one(*, sut: Path, scenario: str | None, keep: bool) -> int:
    harness = Path(__file__).resolve().parents[2]
    try:
        compatible_sut(sut)
        bench_plan = bench_launch.plan(harness=harness, sut=sut, scenario=scenario)
    except (LaunchError, ClusterError, bench_launch.LaunchError) as error:
        print(error, file=sys.stderr)
        return 2
    try:
        document = origin_plan(harness=harness, sut=sut)
    except (LaunchError, ClusterError) as error:
        print(error, file=sys.stderr)
        return 2
    environ = os.environ
    owned = False
    status = 0
    interrupted = False
    report_file = Path(str(bench_plan["report_dir"])) / str(bench_plan["report_file"])
    try:
        tools = tools_for(document, environ)
        progress(f"Benchmarking {bench_plan['scenario']} on k3d")
        tag = claim_disposable_origin(document, environ=environ)
        owned = True
        retire_existing_report(report_file)
        deploy(document, environ=environ, tag=tag, claimed=True)
        revision, dirty = git_identity(sut)
        extra_env = {
            "SHAREWISE_BENCH_REVISION": revision,
            "SHAREWISE_BENCH_DIRTY": "true" if dirty else "false",
            "SHAREWISE_BENCH_SCENARIO": str(bench_plan["scenario"]),
        }
        for name in (
            "SHAREWISE_BENCH_GROUPS",
            "SHAREWISE_BENCH_USERS",
            "SHAREWISE_BENCH_SETUP_EXPENSES",
            "SHAREWISE_BENCH_SETUP_SETTLEMENTS",
            "SHAREWISE_BENCH_HOT_EXPENSES",
            "SHAREWISE_BENCH_HOT_SETTLEMENTS",
            "SHAREWISE_BENCH_HOT_GROUPS",
            "SHAREWISE_BENCH_HOT_WORKERS",
            "SHAREWISE_BENCH_CONCURRENCY",
            "SHAREWISE_BENCH_WARMUP_SECONDS",
            "SHAREWISE_BENCH_DURATION_SECONDS",
            "SHAREWISE_BENCH_MAX_ERROR_RATE",
        ):
            value = os.environ.get(name)
            if value:
                extra_env[name] = value
        run_bench_job(
            document,
            environ=environ,
            tag=tag,
            extra_env=extra_env,
            report_file=report_file,
            timeout_seconds=int(bench_plan["client_timeout_seconds"]),
            client_dir=harness / "deploy" / "bench",
        )
        print(f"Wrote {report_file}")
    except KeyboardInterrupt:
        interrupted = True
        status = 1
        print("Interrupted; cleaning up disposable namespaces.", file=sys.stderr)
    except (LaunchError, ClusterError) as error:
        print(error, file=sys.stderr)
        owned = owned or (isinstance(error, ClusterError) and error.claimed)
        status = 1 if isinstance(error, ClusterError) else 2
    finally:
        if owned:
            try:
                delete_bench_job(document, environ=environ)
            except ClusterError as error:
                print(error, file=sys.stderr)
                if status == 0:
                    status = 1
            if keep:
                print(f"Disposable namespace {DISPOSABLE_NAMESPACE} retained (--keep).")
            else:
                progress("Removing disposable namespaces")
                try:
                    teardown(document, environ=environ)
                    leftover = occupied_namespaces(document, tools, execute)
                    if leftover:
                        raise ClusterError(
                            f"Cleanup left namespaces: {', '.join(leftover)}"
                        )
                except ClusterError as error:
                    print(error, file=sys.stderr)
                    if status == 0:
                        status = 1
    if interrupted:
        raise KeyboardInterrupt
    return status


def run_all(*, sut: Path, keep: bool) -> int:
    if os.environ.get("SHAREWISE_BENCH_SCENARIO"):
        print("SHAREWISE_BENCH_SCENARIO cannot be set with --run-all.", file=sys.stderr)
        return 2
    names: list[str] = bench_launch.catalog_names()
    if not names or not names[0]:
        print("Benchmark catalog is empty", file=sys.stderr)
        return 1
    last: str = names[-1]
    for name in names:
        status: int = run_one(sut=sut, scenario=name, keep=(keep and name == last))
        if status != 0:
            return status
    return 0


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(usage=usage(), add_help=False, allow_abbrev=False)
    parser.add_argument("--sut", default=None)
    parser.add_argument("--keep", action="store_true")
    parser.add_argument("--scenario", default=None)
    parser.add_argument("--run-all", action="store_true")
    parser.add_argument("-h", "--help", action="store_true")
    args = parser.parse_args(argv)
    if args.help:
        print(usage())
        return 0
    harness = Path(__file__).resolve().parents[2]
    sut = Path(args.sut).resolve() if args.sut else harness
    if not sut.is_dir():
        print(f"System-under-test is not a directory: {sut}", file=sys.stderr)
        return 2
    if args.run_all:
        if args.scenario is not None:
            print("Use --run-all or --scenario, not both.", file=sys.stderr)
            return 2
        return run_all(sut=sut, keep=args.keep)
    return run_one(sut=sut, scenario=args.scenario, keep=args.keep)


if __name__ == "__main__":
    sys.exit(main())

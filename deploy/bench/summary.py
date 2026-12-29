"""Benchmark sample accounting: parameters, measured-window summary, redaction.

Pure functions with no Docker, sockets or Compose. Latency percentiles use the
nearest-rank method on the ascending successful measured latencies.
"""

from __future__ import annotations

import json
import math
import os
import re
import sys
from collections.abc import Mapping, Sequence
from pathlib import Path
from typing import Any

_BENCH = Path(__file__).resolve().parent
if str(_BENCH) not in sys.path:
    sys.path.insert(0, str(_BENCH))

from scenarios import ALL, DEFAULT, HOT, SPREAD, UnknownScenario  # noqa: E402
from scenarios import load as load_scenario  # noqa: E402


SETUP = "setup"
WARMUP = "warmup"
MEASURED = "measured"
SUCCESS = "success"
HTTP_ERROR = "http_error"
TIMEOUT = "timeout"
PERCENTILE_METHOD = "nearest-rank"
SETUP_TIMEOUT_SECONDS = 60.0
CLIENT_TIMEOUT_SLACK_SECONDS = 120.0
WINDOWS = frozenset({SETUP, WARMUP, MEASURED})
SERIES = frozenset({HOT, SPREAD, ALL})
OUTCOMES = frozenset({SUCCESS, HTTP_ERROR, TIMEOUT})
PERCENTILES = (50, 95, 99)

_SECRET_KEY = re.compile(
    r"password|cookie|access[_-]?token|attestation|invitation",
    re.IGNORECASE,
)
_JWT = re.compile(r"^[A-Za-z0-9_-]+\.[A-Za-z0-9_-]+\.[A-Za-z0-9_-]+$")


class ParameterError(ValueError):
    """A resolved benchmark parameter is outside the specification's bounds."""


def client_timeout_seconds(groups: int, warmup_seconds: float, duration_seconds: float) -> int:
    """Outer client watchdog: per-group setup waits plus the timed windows and slack."""
    return int(math.ceil(
        groups * SETUP_TIMEOUT_SECONDS + warmup_seconds + duration_seconds + CLIENT_TIMEOUT_SLACK_SECONDS
    ))


def parse_parameters(environ: Mapping[str, str] | None = None) -> dict[str, Any]:
    """Resolve specification defaults and environment overrides."""
    env = os.environ if environ is None else environ
    raw_name = env.get("SHAREWISE_BENCH_SCENARIO")
    name = DEFAULT if raw_name is None or raw_name == "" else raw_name
    try:
        scenario = load_scenario(name)
    except UnknownScenario as error:
        raise ParameterError(str(error)) from error
    groups = _int(env, "SHAREWISE_BENCH_GROUPS", scenario.SEED_GROUPS, minimum=scenario.MIN_GROUPS)
    users = _int(env, "SHAREWISE_BENCH_USERS", scenario.SEED_USERS, minimum=scenario.MIN_USERS)
    hot_groups = _int(env, "SHAREWISE_BENCH_HOT_GROUPS", 2, minimum=2)
    hot_workers = _int(env, "SHAREWISE_BENCH_HOT_WORKERS", 2, minimum=2)
    concurrency = _int(env, "SHAREWISE_BENCH_CONCURRENCY", 4, positive=True)
    if scenario.NAME == "multi-hot" and hot_groups >= groups:
        raise ParameterError("SHAREWISE_BENCH_HOT_GROUPS must be less than the group count")
    if concurrency >= 2:
        if scenario.NAME in {"hot-spread", "read-heavy", "write-heavy"} and concurrency <= hot_workers:
            raise ParameterError(
                "SHAREWISE_BENCH_CONCURRENCY must exceed SHAREWISE_BENCH_HOT_WORKERS so the spread series has a worker"
            )
        if scenario.NAME == "multi-hot" and concurrency <= hot_groups:
            raise ParameterError(
                "SHAREWISE_BENCH_CONCURRENCY must exceed SHAREWISE_BENCH_HOT_GROUPS so the spread series has a worker"
            )
    warmup_seconds = _positive_number(env, "SHAREWISE_BENCH_WARMUP_SECONDS", 60)
    duration_seconds = _positive_number(env, "SHAREWISE_BENCH_DURATION_SECONDS", 180)
    return {
        "scenario": scenario.NAME,
        "series": list(scenario.SERIES),
        "groups": groups,
        "users": users,
        "setup_expenses": _int(env, "SHAREWISE_BENCH_SETUP_EXPENSES", 2, minimum=0),
        "setup_settlements": _int(env, "SHAREWISE_BENCH_SETUP_SETTLEMENTS", 1, minimum=0),
        "hot_expenses": _int(env, "SHAREWISE_BENCH_HOT_EXPENSES", 8, minimum=0),
        "hot_settlements": _int(env, "SHAREWISE_BENCH_HOT_SETTLEMENTS", 4, minimum=0),
        "hot_groups": hot_groups,
        "hot_workers": hot_workers,
        "concurrency": concurrency,
        "warmup_seconds": warmup_seconds,
        "duration_seconds": duration_seconds,
        "max_error_rate_percent": _non_negative_number(env, "SHAREWISE_BENCH_MAX_ERROR_RATE", 1),
        "setup_timeout_seconds": SETUP_TIMEOUT_SECONDS,
        "client_timeout_seconds": client_timeout_seconds(groups, warmup_seconds, duration_seconds),
    }


def nearest_rank(sorted_values: Sequence[float], percent: float) -> float:
    """Return the nearest-rank percentile from an ascending non-empty sequence."""
    if not sorted_values:
        raise ParameterError("nearest-rank percentile requires a non-empty series")
    if percent <= 0 or percent > 100:
        raise ParameterError("percentile must be in (0, 100]")
    rank = max(1, math.ceil(percent / 100.0 * len(sorted_values)))
    return float(sorted_values[min(rank, len(sorted_values)) - 1])


def invalidate_report(report: dict[str, Any]) -> dict[str, Any]:
    """Mark the run and every declared series as failed."""
    report["ok"] = False
    for name in report.get("parameters", {}).get("series") or ():
        series = report.get(name)
        if isinstance(series, dict):
            series["ok"] = False
    return report


def summarize(
    samples: Sequence[Mapping[str, Any]],
    *,
    launcher: str,
    revision: str,
    dirty: bool,
    parameters: Mapping[str, Any],
    infra_revision: str | None = None,
    infra_dirty: bool = False,
) -> dict[str, Any]:
    """Build a report whose throughput, latency and error rate use measured samples only."""
    duration = float(parameters["duration_seconds"])
    ceiling = float(parameters["max_error_rate_percent"]) / 100.0
    series_names = tuple(parameters.get("series") or (HOT, SPREAD))
    if not series_names:
        raise ParameterError("a scenario must declare at least one series")
    report: dict[str, Any] = {
        "launcher": launcher,
        "scenario": parameters.get("scenario") or DEFAULT,
        "revision": revision,
        "dirty": bool(dirty),
        "percentile_method": PERCENTILE_METHOD,
        "parameters": dict(parameters),
    }
    if infra_revision is not None:
        report["infra_revision"] = infra_revision
        report["infra_dirty"] = bool(infra_dirty)
    ok = True
    for name in series_names:
        series = _summarize_series(_measured(samples, name), duration, ceiling)
        report[name] = series
        ok = ok and bool(series["ok"])
    report["ok"] = ok
    return report


def redact(value: Any) -> Any:
    """Replace passwords, cookies, access tokens, attestation JWTs and invitation tokens."""
    if isinstance(value, dict):
        return {
            key: "[redacted]" if _SECRET_KEY.search(str(key)) else redact(item)
            for key, item in value.items()
        }
    if isinstance(value, list):
        return [redact(item) for item in value]
    if isinstance(value, str) and _JWT.fullmatch(value):
        return "[redacted]"
    return value


def report_json(report: Mapping[str, Any]) -> str:
    """Serialize a report after redaction. Credential material must not appear."""
    return json.dumps(redact(report), indent=2, sort_keys=True) + "\n"


def _measured(samples: Sequence[Mapping[str, Any]], series: str) -> list[Mapping[str, Any]]:
    measured: list[Mapping[str, Any]] = []
    for sample in samples:
        window = sample.get("window")
        name = sample.get("series")
        if window != MEASURED or name != series:
            continue
        outcome = sample.get("outcome")
        if outcome not in OUTCOMES:
            raise ParameterError(f"unknown sample outcome: {outcome!r}")
        measured.append(sample)
    return measured


def _summarize_series(
    samples: Sequence[Mapping[str, Any]],
    duration: float,
    ceiling: float,
) -> dict[str, Any]:
    requests = len(samples)
    successes = 0
    http_errors = 0
    timeouts = 0
    latencies: list[float] = []
    for sample in samples:
        outcome = sample["outcome"]
        if outcome == SUCCESS:
            successes += 1
            latencies.append(float(sample["latency_seconds"]))
        elif outcome == TIMEOUT:
            timeouts += 1
        else:
            http_errors += 1
    errors = http_errors + timeouts
    error_rate = (errors / requests) if requests else 1.0
    timeout_rate = (timeouts / requests) if requests else 0.0
    empty = successes == 0
    series: dict[str, Any] = {
        "requests": requests,
        "successes": successes,
        "errors": errors,
        "http_errors": http_errors,
        "timeouts": timeouts,
        "error_rate": error_rate,
        "timeout_rate": timeout_rate,
        "throughput": (successes / duration) if duration > 0 else 0.0,
        "ok": (not empty) and error_rate <= ceiling,
    }
    if empty:
        series["latency"] = None
    else:
        latencies.sort()
        series["latency"] = {
            "method": PERCENTILE_METHOD,
            "unit": "seconds",
            "p50": nearest_rank(latencies, 50),
            "p95": nearest_rank(latencies, 95),
            "p99": nearest_rank(latencies, 99),
        }
    return series


def _int(
    env: Mapping[str, str],
    name: str,
    default: int,
    *,
    minimum: int | None = None,
    positive: bool = False,
) -> int:
    raw = env.get(name)
    if raw is None or raw == "":
        value = default
    else:
        try:
            value = int(raw, 10)
        except ValueError as error:
            raise ParameterError(f"{name} must be an integer") from error
    if positive and value <= 0:
        raise ParameterError(f"{name} must be positive")
    if minimum is not None and value < minimum:
        raise ParameterError(f"{name} must be at least {minimum}")
    return value


def _positive_number(env: Mapping[str, str], name: str, default: float) -> float:
    value = _number(env, name, default)
    if value <= 0:
        raise ParameterError(f"{name} must be positive")
    return value


def _non_negative_number(env: Mapping[str, str], name: str, default: float) -> float:
    value = _number(env, name, default)
    if value < 0:
        raise ParameterError(f"{name} must be non-negative")
    return value


def _number(env: Mapping[str, str], name: str, default: float) -> float:
    raw = env.get(name)
    if raw is None or raw == "":
        value = float(default)
    else:
        try:
            value = float(raw)
        except ValueError as error:
            raise ParameterError(f"{name} must be a number") from error
    if not math.isfinite(value):
        raise ParameterError(f"{name} must be finite")
    return value

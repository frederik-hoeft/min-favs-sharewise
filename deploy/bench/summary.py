"""Benchmark sample accounting: parameters, measured-window summary, redaction.

Pure functions with no Docker, sockets or Compose. Latency percentiles use the
nearest-rank method on the ascending successful measured latencies.
"""

from __future__ import annotations

import json
import math
import os
import re
from collections.abc import Mapping, Sequence
from typing import Any


SETUP = "setup"
WARMUP = "warmup"
MEASURED = "measured"
HOT = "hot"
SPREAD = "spread"
SUCCESS = "success"
HTTP_ERROR = "http_error"
TIMEOUT = "timeout"
PERCENTILE_METHOD = "nearest-rank"
WINDOWS = frozenset({SETUP, WARMUP, MEASURED})
SERIES = frozenset({HOT, SPREAD})
OUTCOMES = frozenset({SUCCESS, HTTP_ERROR, TIMEOUT})
PERCENTILES = (50, 95, 99)

_SECRET_KEY = re.compile(
    r"password|cookie|access[_-]?token|attestation|invitation",
    re.IGNORECASE,
)
_JWT = re.compile(r"^[A-Za-z0-9_-]+\.[A-Za-z0-9_-]+\.[A-Za-z0-9_-]+$")


class ParameterError(ValueError):
    """A resolved benchmark parameter is outside the specification's bounds."""


def parse_parameters(environ: Mapping[str, str] | None = None) -> dict[str, Any]:
    """Resolve specification defaults and environment overrides."""
    env = os.environ if environ is None else environ
    groups = _int(env, "SHAREWISE_BENCH_GROUPS", 4, minimum=2)
    users = _int(env, "SHAREWISE_BENCH_USERS", 4, minimum=2)
    return {
        "groups": groups,
        "users": users,
        "setup_expenses": _int(env, "SHAREWISE_BENCH_SETUP_EXPENSES", 2, minimum=0),
        "setup_settlements": _int(env, "SHAREWISE_BENCH_SETUP_SETTLEMENTS", 1, minimum=0),
        "hot_expenses": _int(env, "SHAREWISE_BENCH_HOT_EXPENSES", 8, minimum=0),
        "hot_settlements": _int(env, "SHAREWISE_BENCH_HOT_SETTLEMENTS", 4, minimum=0),
        "concurrency": _int(env, "SHAREWISE_BENCH_CONCURRENCY", 4, positive=True),
        "warmup_seconds": _positive_number(env, "SHAREWISE_BENCH_WARMUP_SECONDS", 15),
        "duration_seconds": _positive_number(env, "SHAREWISE_BENCH_DURATION_SECONDS", 60),
        "max_error_rate_percent": _non_negative_number(env, "SHAREWISE_BENCH_MAX_ERROR_RATE", 1),
    }


def nearest_rank(sorted_values: Sequence[float], percent: float) -> float:
    """Return the nearest-rank percentile from an ascending non-empty sequence."""
    if not sorted_values:
        raise ParameterError("nearest-rank percentile requires a non-empty series")
    if percent <= 0 or percent > 100:
        raise ParameterError("percentile must be in (0, 100]")
    rank = max(1, math.ceil(percent / 100.0 * len(sorted_values)))
    return float(sorted_values[min(rank, len(sorted_values)) - 1])


def summarize(
    samples: Sequence[Mapping[str, Any]],
    *,
    launcher: str,
    revision: str,
    dirty: bool,
    parameters: Mapping[str, Any],
) -> dict[str, Any]:
    """Build a report whose throughput, latency and error rate use measured samples only."""
    duration = float(parameters["duration_seconds"])
    ceiling = float(parameters["max_error_rate_percent"]) / 100.0
    hot = _summarize_series(_measured(samples, HOT), duration, ceiling)
    spread = _summarize_series(_measured(samples, SPREAD), duration, ceiling)
    return {
        "launcher": launcher,
        "revision": revision,
        "dirty": bool(dirty),
        "percentile_method": PERCENTILE_METHOD,
        "parameters": dict(parameters),
        "hot": hot,
        "spread": spread,
        "ok": bool(hot["ok"] and spread["ok"]),
    }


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

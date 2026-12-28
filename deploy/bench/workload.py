"""Public-ingress benchmark workload driven through an injected transport.

Setup, warmup and measurement stay in this module. Unit tests inject a fake;
the live client supplies curl. This module does not open sockets or import the
Compose smoke.
"""

from __future__ import annotations

import base64
import json
import re
import secrets
import sys
import threading
import time
from collections.abc import Callable, Mapping, Sequence
from dataclasses import dataclass, field
from pathlib import Path
from typing import Any, Protocol


_BENCH = Path(__file__).resolve().parent
if str(_BENCH) not in sys.path:
    sys.path.insert(0, str(_BENCH))

import summary as accounting  # noqa: E402
from scenarios import BALANCES, EXPENSE, HISTORY, SETTLEMENT  # noqa: E402
from scenarios import load as load_scenario  # noqa: E402


REVISION = re.compile(r"^[0-7][0-9a-f]{15}$")
SETUP_TIMEOUT_SECONDS = 60.0
EXPENSE_AMOUNT_MINOR = 1000
SETTLEMENT_AMOUNT_MINOR = 100
DISPLAY_NAME = "Bench participant"


class WorkloadError(RuntimeError):
    """Setup or post-window verification failed; a diagnostic report may be attached."""

    def __init__(self, message: str, report: dict[str, Any] | None = None):
        super().__init__(message)
        self.report = report


class Transport(Protocol):
    def request(
        self,
        method: str,
        path: str,
        *,
        json_body: dict[str, Any] | None = None,
        bearer: str | None = None,
        attestation: str | None = None,
        cookie: str | None = None,
        csrf: str | None = None,
        origin: str | None = None,
    ) -> "HttpResponse":
        """Perform one public HTTPS call. Timeouts set timed_out instead of raising."""


@dataclass(frozen=True)
class HttpResponse:
    status: int
    body: dict[str, Any] | None
    latency_seconds: float
    timed_out: bool = False


@dataclass
class Session:
    email: str
    password: str
    user_id: str
    access_token: str
    session_id: str
    cookie: str
    attestations: dict[str, str] = field(default_factory=dict)
    refresh_lock: threading.RLock = field(default_factory=threading.RLock)


@dataclass
class Clock:
    monotonic: Callable[[], float] = time.monotonic
    sleep: Callable[[float], None] = time.sleep


def assign_group(
    worker_index: int,
    iteration: int,
    groups: Sequence[str],
    concurrency: int,
    hot_workers: int = 2,
) -> tuple[str, str]:
    """Default hot-spread assignment; named scenarios supply their own assign()."""
    return load_scenario("hot-spread").assign(
        worker_index, iteration, groups, concurrency, 1, hot_workers,
    )


def run(
    *,
    parameters: Mapping[str, Any],
    transport: Transport,
    clock: Clock,
    identities: Sequence[tuple[str, str]],
    origin: str,
    launcher: str,
    revision: str,
    dirty: bool,
    setup_timeout_seconds: float | None = None,
    infra_revision: str | None = None,
    infra_dirty: bool = False,
) -> dict[str, Any]:
    """Execute setup, discarded warmup, the measured mix and the post-window revision check."""
    samples: list[dict[str, Any]] = []
    scenario = load_scenario(str(parameters["scenario"]))
    if setup_timeout_seconds is None:
        setup_timeout_seconds = float(parameters.get("setup_timeout_seconds") or SETUP_TIMEOUT_SECONDS)

    def finish(ok_required: bool) -> dict[str, Any]:
        report = accounting.summarize(
            samples,
            launcher=launcher,
            revision=revision,
            dirty=dirty,
            parameters=parameters,
            infra_revision=infra_revision,
            infra_dirty=infra_dirty,
        )
        if not report["ok"] or not ok_required:
            accounting.invalidate_report(report)
            if ok_required:
                raise WorkloadError("measured series empty or error rate above the ceiling", report)
            return report
        return report

    try:
        accounts, workers, groups, setup_revisions = _setup(
            parameters, scenario, transport, clock, identities, origin, samples, setup_timeout_seconds,
        )
        _drive(parameters, scenario, transport, clock, accounts, workers, groups, origin, samples)
        _assert_progress(transport, accounts[0], scenario, groups, setup_revisions, origin, parameters, samples)
    except WorkloadError as error:
        raise WorkloadError(str(error), finish(ok_required=False)) from None
    return finish(ok_required=True)


def _setup(parameters, scenario, transport, clock, identities, origin, samples, setup_timeout):
    if len(identities) != parameters["users"]:
        raise WorkloadError("identity count must match SHAREWISE_BENCH_USERS")
    accounts = [_register(transport, origin, email, password, samples) for email, password in identities]
    owner = accounts[0]
    groups = [_create_group(transport, owner, origin, index, samples) for index in range(parameters["groups"])]
    for group_id in groups:
        _fill_membership(transport, accounts, group_id, origin, samples)
        owner.attestations[group_id] = _attest(transport, owner, group_id, origin, samples)
        _wait_actors(transport, owner, group_id, accounts, origin, clock, setup_timeout, samples)
        for session in accounts[1:]:
            session.attestations[group_id] = _attest(transport, session, group_id, origin, samples)
    setup_revisions: dict[str, str] = {}
    members = [item.user_id for item in accounts]
    for index, group_id in enumerate(groups):
        expenses, settlements = scenario.history(index, parameters)
        for _ in range(expenses):
            _expense(transport, owner, group_id, members, origin, samples, accounting.SETUP)
        for _ in range(settlements):
            _settlement(transport, owner, group_id, accounts, origin, samples, accounting.SETUP)
        body = _finance_ok(transport, owner, "GET", _finance(group_id, "balances"), origin, samples, accounting.SETUP)
        setup_revisions[group_id] = _require_revision(body.get("revision") if body else None)
    concurrency = int(parameters["concurrency"])
    workers = list(accounts[:concurrency])
    while len(workers) < concurrency:
        email, password = identities[len(workers) % len(identities)]
        extra = _login(transport, origin, email, password, samples)
        for group_id in groups:
            extra.attestations[group_id] = _attest(transport, extra, group_id, origin, samples)
        workers.append(extra)
    return accounts, workers, groups, setup_revisions


def _drive(parameters, scenario, transport, clock, accounts, workers, groups, origin, samples):
    warmup = float(parameters["warmup_seconds"])
    duration = float(parameters["duration_seconds"])
    concurrency = int(parameters["concurrency"])
    hot_groups = int(parameters.get("hot_groups", 1))
    hot_workers = int(parameters.get("hot_workers", 2))
    timing = {"measure_at": 0.0, "ends_at": 0.0}
    def arm_window() -> None:
        started = clock.monotonic()
        timing["measure_at"] = started + warmup
        timing["ends_at"] = started + warmup + duration
    failures: list[BaseException] = []
    members = [item.user_id for item in accounts]
    def worker_loop(worker_index: int, *, wait: threading.Barrier | None) -> None:
        try:
            if wait is not None:
                wait.wait()
            iteration = 0
            session = workers[worker_index]
            ends_at = timing["ends_at"]
            measure_at = timing["measure_at"]
            while clock.monotonic() < ends_at:
                group_id, series = scenario.assign(
                    worker_index, iteration, groups, concurrency, hot_groups, hot_workers,
                )
                for operation in scenario.OPERATIONS:
                    now = clock.monotonic()
                    if now >= ends_at:
                        return
                    window = accounting.WARMUP if now < measure_at else accounting.MEASURED
                    _perform(
                        operation, transport, session, group_id, members, accounts, origin, samples, window, series,
                    )
                iteration += 1
                time.sleep(0)
        except Exception as error:
            failures.append(error)

    if concurrency == 1:
        arm_window()
        worker_loop(0, wait=None)
        if failures:
            raise WorkloadError(str(failures[0])) from failures[0]
        return
    ready = threading.Barrier(concurrency, action=arm_window)
    threads = [
        threading.Thread(target=worker_loop, args=(index,), kwargs={"wait": ready}, name=f"sharewise-bench-{index}")
        for index in range(concurrency)
    ]
    for thread in threads:
        thread.start()
    for thread in threads:
        thread.join()
    if failures:
        raise WorkloadError(str(failures[0])) from failures[0]


def _perform(operation, transport, session, group_id, members, sessions, origin, samples, window, series):
    if operation == EXPENSE:
        _expense(transport, session, group_id, members, origin, samples, window, series)
        return
    if operation == SETTLEMENT:
        _settlement(transport, session, group_id, sessions, origin, samples, window, series)
        return
    if operation == BALANCES:
        _measured_finance(transport, session, group_id, "balances", origin, samples, window, series)
        return
    if operation == HISTORY:
        _measured_finance(transport, session, group_id, "history", origin, samples, window, series)
        return
    raise WorkloadError(f"unsupported scenario operation {operation!r}")


def _assert_progress(transport, session, scenario, groups, setup_revisions, origin, parameters, samples):
    representatives = scenario.representatives(groups, parameters)
    if not representatives:
        raise WorkloadError("scenario declared no post-window groups")
    for group_id in representatives.values():
        for resource in ("balances", "history"):
            response = _authed(
                transport, session, "GET", _finance(group_id, resource), origin,
                attestation=session.attestations.get(group_id),
                samples=samples, window=accounting.SETUP,
            )
            if response.timed_out or response.status != 200 or not isinstance(response.body, dict):
                raise WorkloadError(f"post-window {resource} for {group_id} was not HTTP 200")
            current = _require_revision(response.body.get("revision"))
            if int(current, 16) <= int(setup_revisions[group_id], 16):
                raise WorkloadError(f"post-window revision for {group_id} did not advance")


def _cookie_key(label: str) -> str:
    return f"{label}-{secrets.token_hex(8)}"


def _register(transport, origin, email, password, samples) -> Session:
    cookie = _cookie_key("register")
    csrf = _csrf(transport, origin, cookie=cookie)
    response = _call(
        transport, "POST", "/api/iam/v1/auth/register",
        json_body={"email": email, "password": password, "displayName": DISPLAY_NAME},
        origin=origin, csrf=csrf, cookie=cookie,
    )
    _record(samples, accounting.SETUP, accounting.SPREAD, response)
    if response.timed_out or response.status != 201 or not isinstance(response.body, dict):
        raise WorkloadError("registration failed")
    token = response.body.get("accessToken")
    session_id = response.body.get("sessionId")
    if not isinstance(token, str) or not isinstance(session_id, str):
        raise WorkloadError("registration did not return a session")
    return Session(email, password, _jwt_sub(token), token, str(session_id), cookie=cookie)


def _login(transport, origin, email, password, samples) -> Session:
    cookie = _cookie_key("login")
    csrf = _csrf(transport, origin, cookie=cookie)
    response = _call(
        transport, "POST", "/api/iam/v1/auth/login",
        json_body={"email": email, "password": password},
        origin=origin, csrf=csrf, cookie=cookie,
    )
    _record(samples, accounting.SETUP, accounting.SPREAD, response)
    if response.timed_out or response.status != 200 or not isinstance(response.body, dict):
        raise WorkloadError("login failed")
    token = response.body.get("accessToken")
    session_id = response.body.get("sessionId")
    if not isinstance(token, str) or not isinstance(session_id, str):
        raise WorkloadError("login did not return a session")
    return Session(email, password, _jwt_sub(token), token, str(session_id), cookie=cookie)


def _jwt_sub(token: str) -> str:
    parts = token.split(".")
    if len(parts) != 3:
        raise WorkloadError("access token is not a compact JWT")
    padded = parts[1] + "=" * (-len(parts[1]) % 4)
    try:
        claims = json.loads(base64.urlsafe_b64decode(padded))
    except (ValueError, json.JSONDecodeError) as error:
        raise WorkloadError("access token payload is not JSON") from error
    subject = claims.get("sub")
    if not isinstance(subject, str) or not subject:
        raise WorkloadError("access token has no subject")
    return subject


def _csrf(transport, origin, cookie: str | None = None) -> str:
    response = _call(transport, "GET", "/api/iam/v1/auth/csrf", origin=origin, cookie=cookie)
    token = response.body.get("token") if isinstance(response.body, dict) else None
    if response.timed_out or response.status != 200 or not isinstance(token, str) or not token:
        raise WorkloadError(
            f"IAM CSRF bootstrap failed (timeout={response.timed_out} HTTP {response.status})"
        )
    return token


def _create_group(transport, owner, origin, index, samples) -> str:
    response = _authed(
        transport, owner, "POST", "/api/groups/v1/groups", origin,
        json_body={"name": f"Bench group {index}"}, samples=samples, window=accounting.SETUP,
    )
    if response.status != 201 or not isinstance(response.body, dict) or not isinstance(response.body.get("id"), str):
        raise WorkloadError("group creation failed")
    return response.body["id"]


def _fill_membership(transport, sessions, group_id, origin, samples) -> None:
    owner = sessions[0]
    remaining = len(sessions) - 1
    if remaining == 0:
        return
    issued = _authed(
        transport, owner, "POST", f"/api/groups/v1/groups/{group_id}/invitations", origin,
        json_body={"maxUses": remaining}, samples=samples, window=accounting.SETUP,
    )
    token = issued.body.get("token") if issued.body else None
    if issued.status != 201 or not isinstance(token, str) or not token:
        raise WorkloadError("invitation creation failed")
    for member in sessions[1:]:
        redeemed = _authed(
            transport, member, "POST", "/api/groups/v1/invitations/redeem", origin,
            json_body={"token": token}, samples=samples, window=accounting.SETUP,
        )
        if redeemed.status != 200:
            raise WorkloadError("invitation redemption failed")


def _wait_actors(transport, owner, group_id, sessions, origin, clock, timeout, samples) -> None:
    deadline = clock.monotonic() + timeout
    expected = {session.user_id: "active" for session in sessions}
    observed: Any = None
    while clock.monotonic() < deadline:
        response = _call(
            transport, "GET", _finance(group_id, "actors"),
            bearer=owner.access_token, attestation=owner.attestations.get(group_id), origin=origin,
        )
        _record(samples, accounting.SETUP, accounting.HOT if group_id else accounting.SPREAD, response)
        if response.timed_out:
            observed = "timeout"
        elif response.status == 409 and isinstance(response.body, dict) and response.body.get("code") == "finance_group_not_ready":
            observed = "finance_group_not_ready"
        elif response.status == 200 and isinstance(response.body, dict):
            states = {item.get("userId"): item.get("status") for item in response.body.get("items", [])}
            if states == expected:
                return
            observed = states
        else:
            raise WorkloadError(f"actors probe failed: HTTP {response.status}")
        clock.sleep(1)
    raise WorkloadError(f"membership projection timed out; last observed {observed}")


def _attest(transport, session, group_id, origin, samples) -> str:
    response = _authed(
        transport, session, "POST", "/api/groups/v1/domain-principal/attestations", origin,
        json_body={"kind": "membership", "scope": group_id}, samples=samples, window=accounting.SETUP,
    )
    token = response.body.get("attestation") if response.body else None
    if response.status != 200 or not isinstance(token, str) or token.count(".") != 2:
        raise WorkloadError("attestation issuance failed")
    return token


def _expense(transport, session, group_id, participant_ids, origin, samples, window, series=None):
    body = {
        "name": "Bench dinner",
        "totalAmountMinor": EXPENSE_AMOUNT_MINOR,
        "splitStrategy": "equal",
        "participantIds": list(participant_ids),
    }
    _measured_or_setup(
        transport, session, "POST", _finance(group_id, "expenses"), origin, samples, window, series,
        json_body=body, expected=201,
    )


def _settlement(transport, session, group_id, sessions, origin, samples, window, series=None):
    sender = session.user_id
    recipient = next(item.user_id for item in sessions if item.user_id != sender)
    body = {"senderId": sender, "recipientId": recipient, "amountMinor": SETTLEMENT_AMOUNT_MINOR}
    _measured_or_setup(
        transport, session, "POST", _finance(group_id, "settlements"), origin, samples, window, series,
        json_body=body, expected=201,
    )


def _finance_ok(transport, session, method, path, origin, samples, window):
    response = _authed(
        transport, session, method, path, origin,
        attestation=session.attestations.get(_group_from_path(path)),
        samples=samples, window=window,
    )
    if response.status != 200:
        raise WorkloadError(f"{method} {path} failed during setup")
    return response.body


def _measured_finance(transport, session, group_id, resource, origin, samples, window, series):
    _measured_or_setup(
        transport, session, "GET", _finance(group_id, resource), origin, samples, window, series, expected=200,
    )


def _measured_or_setup(transport, session, method, path, origin, samples, window, series, *, json_body=None, expected: int):
    attestation = None if "/finance/" not in path else session.attestations.get(_group_from_path(path))
    response = _authed(
        transport, session, method, path, origin, json_body=json_body, attestation=attestation,
        samples=samples, window=window, series=series,
    )
    if window == accounting.SETUP and (response.timed_out or response.status != expected):
        raise WorkloadError(f"setup {method} {path} failed")


def _authed(transport, session, method, path, origin, *, json_body=None, attestation=None, samples, window, series=None):
    current_attestation = attestation
    response = _call(
        transport, method, path, json_body=json_body, bearer=session.access_token,
        attestation=current_attestation, cookie=session.cookie, origin=origin,
    )
    recoveries = 0
    while response.status == 401 and not response.timed_out and recoveries < 2:
        code = response.body.get("code") if isinstance(response.body, dict) else None
        with session.refresh_lock:
            if code in {"attestation_required", "invalid_attestation"} and "/finance/" in path:
                group_id = _group_from_path(path)
                session.attestations[group_id] = _attest(transport, session, group_id, origin, samples)
                current_attestation = session.attestations[group_id]
            else:
                _refresh(transport, session, origin, samples)
            response = _call(
                transport, method, path, json_body=json_body, bearer=session.access_token,
                attestation=current_attestation, cookie=session.cookie, origin=origin,
            )
        recoveries += 1
    _record(samples, window, series or accounting.SPREAD, response)
    return response


def _refresh(transport, session, origin, samples) -> None:
    csrf = _csrf(transport, origin, cookie=session.cookie)
    response = _call(
        transport, "POST", "/api/iam/v1/auth/refresh",
        json_body={"expectedSessionId": session.session_id},
        cookie=session.cookie, csrf=csrf, origin=origin,
    )
    _record(samples, accounting.SETUP, accounting.SPREAD, response)
    if response.timed_out or response.status != 200 or not isinstance(response.body, dict):
        raise WorkloadError("access token refresh failed")
    token = response.body.get("accessToken")
    if not isinstance(token, str):
        raise WorkloadError("refresh did not return an access token")
    session.access_token = token


def _call(transport, method, path, **kwargs) -> HttpResponse:
    return transport.request(method, path, **kwargs)


def _finance(group_id: str, resource: str) -> str:
    return f"/api/finance/v1/groups/{group_id}/{resource}"


def _group_from_path(path: str) -> str:
    parts = path.split("/")
    return parts[5] if len(parts) > 5 else ""


def _require_revision(value: object) -> str:
    if not isinstance(value, str) or not REVISION.fullmatch(value):
        raise WorkloadError(f"revision {value!r} is not a 16-digit hexadecimal token")
    return value


def _record(samples, window, series, response: HttpResponse) -> None:
    if response.timed_out:
        outcome = accounting.TIMEOUT
    elif 200 <= response.status < 300:
        outcome = accounting.SUCCESS
    else:
        outcome = accounting.HTTP_ERROR
    samples.append({
        "window": window,
        "series": series,
        "latency_seconds": response.latency_seconds,
        "outcome": outcome,
    })

"""Daemon-free workload driver tests. No sockets, Docker, or api-http-smoke import."""

import base64
import json
import sys
import threading
import time
import unittest
from pathlib import Path
import importlib.util


BENCH = Path(__file__).resolve().parents[1] / "bench"
for name in ("summary", "workload"):
    spec = importlib.util.spec_from_file_location(name, BENCH / f"{name}.py")
    module = importlib.util.module_from_spec(spec)
    sys.modules[name] = module
    spec.loader.exec_module(module)

workload = sys.modules["workload"]
summary = sys.modules["summary"]


def jwt_for(user_id: str) -> str:
    header = base64.urlsafe_b64encode(b'{"alg":"ES256"}').decode().rstrip("=")
    payload = base64.urlsafe_b64encode(json.dumps({"sub": user_id}).encode()).decode().rstrip("=")
    return f"{header}.{payload}.sig"


def hex_revision(value: int) -> str:
    return f"{value:016x}"


class FakeClock:
    def __init__(self):
        self.now = 0.0
        self.lock = threading.Lock()

    def monotonic(self):
        with self.lock:
            return self.now

    def sleep(self, seconds):
        with self.lock:
            self.now += seconds
        time.sleep(0)


class FakeApi:
    """In-memory public API. Records calls; never opens a socket."""

    def __init__(self, clock: FakeClock, *, actors_not_ready=0, fail_register=False, measured_error=None,
                 timeout_path=None, expire_once=False, expire_attestation_once=False, post_revision=None):
        self.clock = clock
        self.calls = []
        self.actors_not_ready = actors_not_ready
        self.fail_register = fail_register
        self.measured_error = measured_error
        self.timeout_path = timeout_path
        self.expire_once = expire_once
        self.expire_attestation_once = expire_attestation_once
        self.post_revision = post_revision
        self.users = []
        self.accounts = {}
        self.session_n = 0
        self.groups = {}
        self.revisions = {}
        self.invitations = {}
        self.csrf = 0
        self.refreshes = 0
        self.lock = threading.Lock()

    def request(self, method, path, *, json_body=None, bearer=None, attestation=None, cookie=None,
                csrf=None, origin=None):
        self.clock.sleep(0.01)
        with self.lock:
            return self._request(method, path, json_body, bearer, attestation, cookie, csrf, origin)

    def _request(self, method, path, json_body, bearer, attestation, cookie, csrf, origin):
        self.calls.append((method, path, json_body, bearer, attestation))
        if self.timeout_path and path.endswith(self.timeout_path):
            return workload.HttpResponse(0, None, 0.01, timed_out=True)
        if path.endswith("/auth/csrf") and method == "GET":
            self.csrf += 1
            return self._ok(200, {"token": f"csrf-{self.csrf}"})
        if path.endswith("/auth/register") and method == "POST":
            if self.fail_register:
                return self._ok(500, {"code": "unavailable"})
            user_id = f"00000000-0000-7000-8000-00000000000{len(self.users)}"
            self.users.append(user_id)
            self.accounts[json_body["email"]] = user_id
            self.session_n += 1
            return self._ok(201, {
                "accessToken": jwt_for(user_id),
                "tokenType": "Bearer",
                "sessionId": f"session-{self.session_n}",
            })
        if path.endswith("/auth/login") and method == "POST":
            user_id = self.accounts[json_body["email"]]
            self.session_n += 1
            return self._ok(200, {
                "accessToken": jwt_for(user_id),
                "tokenType": "Bearer",
                "sessionId": f"session-{self.session_n}",
            })
        if path.endswith("/auth/refresh") and method == "POST":
            self.refreshes += 1
            user_id = self._user(bearer) or self.users[0]
            return self._ok(200, {
                "accessToken": jwt_for(user_id),
                "tokenType": "Bearer",
                "sessionId": json_body.get("expectedSessionId") if json_body else "session-1",
            })
        if path.endswith("/groups/v1/groups") and method == "POST":
            group_id = f"11111111-1111-7111-8111-11111111111{len(self.groups)}"
            self.groups[group_id] = {"members": [self._user(bearer)], "token": f"invite-{group_id}"}
            self.revisions[group_id] = 0
            return self._ok(201, {"id": group_id, "name": json_body["name"]})
        if path.endswith("/invitations") and method == "POST":
            group_id = path.split("/")[-2]
            self.invitations[self.groups[group_id]["token"]] = group_id
            return self._ok(201, {"token": self.groups[group_id]["token"], "invitation": {"id": "inv-1"}})
        if path.endswith("/invitations/redeem") and method == "POST":
            group_id = self.invitations[json_body["token"]]
            member = self._user(bearer)
            if member not in self.groups[group_id]["members"]:
                self.groups[group_id]["members"].append(member)
            return self._ok(200, {"groupId": group_id, "outcome": "joined"})
        if path.endswith("/domain-principal/attestations") and method == "POST":
            return self._ok(200, {"attestation": jwt_for("attestation")})
        if "/finance/v1/groups/" in path:
            return self._finance(method, path, json_body, bearer, attestation)
        raise AssertionError(f"unexpected {method} {path}")

    def _finance(self, method, path, json_body, bearer, attestation):
        group_id = path.split("/")[5]
        resource = path.rsplit("/", 1)[-1]
        if resource == "actors" and method == "GET":
            if self.actors_not_ready > 0:
                self.actors_not_ready -= 1
                return self._ok(409, {"code": "finance_group_not_ready"})
            items = [{"userId": user_id, "status": "active"} for user_id in self.groups[group_id]["members"]]
            return self._ok(200, {"groupId": group_id, "revision": hex_revision(self.revisions[group_id]), "items": items})
        if self.expire_once and resource == "history" and method == "GET":
            self.expire_once = False
            return self._ok(401, {"code": "authentication_required"})
        if self.expire_attestation_once and resource == "history" and method == "GET":
            self.expire_attestation_once = False
            return self._ok(401, {"code": "invalid_attestation"})
        if self.measured_error and resource == self.measured_error:
            return self._ok(500, {"code": "unavailable"})
        if method == "POST" and resource in ("expenses", "settlements"):
            if resource == "expenses":
                assert json_body["splitStrategy"] == "equal"
                assert json_body["participantIds"] == self.groups[group_id]["members"]
            else:
                assert json_body["senderId"] != json_body["recipientId"]
                assert json_body["amountMinor"] > 0
            if attestation is None:
                return self._ok(401, {"code": "attestation_required"})
            self.revisions[group_id] += 1
            return self._ok(201, {"groupId": group_id, "revision": hex_revision(self.revisions[group_id])})
        if method == "GET" and resource in ("balances", "history"):
            if attestation is None:
                return self._ok(401, {"code": "attestation_required"})
            revision = self.post_revision if self.post_revision is not None else hex_revision(self.revisions[group_id])
            return self._ok(200, {"groupId": group_id, "revision": revision})
        raise AssertionError(f"unexpected finance {method} {path}")

    def _user(self, bearer):
        if not bearer:
            return None
        return workload._jwt_sub(bearer)

    def _ok(self, status, body):
        return workload.HttpResponse(status, body, 0.01)


def parameters(scenario="hot-spread", **overrides):
    values = summary.parse_parameters({
        "SHAREWISE_BENCH_SCENARIO": scenario,
        "SHAREWISE_BENCH_GROUPS": "2",
        "SHAREWISE_BENCH_USERS": "2",
        "SHAREWISE_BENCH_SETUP_EXPENSES": "1",
        "SHAREWISE_BENCH_SETUP_SETTLEMENTS": "1",
        "SHAREWISE_BENCH_HOT_EXPENSES": "2",
        "SHAREWISE_BENCH_HOT_SETTLEMENTS": "1",
        "SHAREWISE_BENCH_CONCURRENCY": "4",
        "SHAREWISE_BENCH_WARMUP_SECONDS": "0.2",
        "SHAREWISE_BENCH_DURATION_SECONDS": "0.4",
        "SHAREWISE_BENCH_MAX_ERROR_RATE": "50",
    })
    values.update(overrides)
    return values


def identities():
    return [("one@example.invalid", "password-one"), ("two@example.invalid", "password-two")]


def execute(api, clock, params=None):
    return workload.run(
        parameters=params or parameters(),
        transport=api,
        clock=workload.Clock(clock.monotonic, clock.sleep),
        identities=identities(),
        origin="https://sharewise.test",
        launcher="compose",
        revision="abc1234",
        dirty=False,
        setup_timeout_seconds=5,
    )


class AssignGroupTests(unittest.TestCase):
    def test_hot_worker_and_round_robin_and_single_worker_alternate(self):
        groups = ["hot", "a", "b"]
        self.assertEqual(workload.assign_group(0, 0, groups, 3), ("hot", summary.HOT))
        self.assertEqual(workload.assign_group(1, 0, groups, 3), ("hot", summary.HOT))
        self.assertEqual(workload.assign_group(2, 0, groups, 3)[1], summary.SPREAD)
        self.assertNotEqual(workload.assign_group(2, 0, groups, 3)[0], "hot")
        self.assertEqual(workload.assign_group(0, 0, groups, 1), ("hot", summary.HOT))
        self.assertEqual(workload.assign_group(0, 1, groups, 1)[1], summary.SPREAD)


class WorkloadDriverTests(unittest.TestCase):
    def test_happy_path_discards_warmup_and_separates_series(self):
        clock = FakeClock()
        api = FakeApi(clock, actors_not_ready=1)
        report = execute(api, clock)
        self.assertTrue(report["ok"])
        self.assertEqual(report["launcher"], "compose")
        self.assertEqual(report["scenario"], "hot-spread")
        self.assertGreater(report["hot"]["successes"], 0)
        self.assertGreater(report["spread"]["successes"], 0)
        actor_calls = [call for call in api.calls if call[1].endswith("/actors")]
        self.assertGreaterEqual(len(actor_calls), 3)
        expenses = [call for call in api.calls if call[0] == "POST" and call[1].endswith("/expenses")]
        self.assertTrue(all(call[2]["splitStrategy"] == "equal" for call in expenses))
        settlements = [call for call in api.calls if call[0] == "POST" and call[1].endswith("/settlements")]
        self.assertTrue(all(call[2]["senderId"] != call[2]["recipientId"] for call in settlements))
        for call in settlements:
            caller = workload._jwt_sub(call[3])
            self.assertIn(caller, (call[2]["senderId"], call[2]["recipientId"]))
        self.assertNotIn("password-one", json.dumps(report))

    def test_setup_failure_is_not_a_successful_measured_series(self):
        clock = FakeClock()
        api = FakeApi(clock, fail_register=True)
        with self.assertRaises(workload.WorkloadError) as raised:
            execute(api, clock)
        self.assertIsNotNone(raised.exception.report)
        self.assertFalse(raised.exception.report["ok"])
        self.assertFalse(raised.exception.report["hot"]["ok"])
        self.assertFalse(raised.exception.report["spread"]["ok"])
        self.assertEqual(raised.exception.report["hot"]["successes"], 0)
        self.assertEqual(raised.exception.report["spread"]["successes"], 0)
        self.assertFalse(any("/finance/" in call[1] for call in api.calls))

    def test_measured_http_error_counts_and_can_fail_the_ceiling(self):
        clock = FakeClock()
        api = FakeApi(clock, measured_error="history")
        with self.assertRaises(workload.WorkloadError) as raised:
            execute(api, clock, parameters(max_error_rate_percent=1))
        report = raised.exception.report
        self.assertFalse(report["ok"])
        self.assertFalse(report["hot"]["ok"])
        self.assertFalse(report["spread"]["ok"])
        self.assertGreater(report["hot"]["errors"] + report["spread"]["errors"], 0)

    def test_measured_timeout_is_an_error_not_a_success(self):
        clock = FakeClock()
        api = FakeApi(clock, timeout_path="/history")
        with self.assertRaises(workload.WorkloadError) as raised:
            execute(api, clock, parameters(max_error_rate_percent=1))
        self.assertGreater(raised.exception.report["hot"]["timeouts"] + raised.exception.report["spread"]["timeouts"], 0)

    def test_refresh_happens_only_on_401(self):
        clock = FakeClock()
        api = FakeApi(clock, expire_once=True)
        report = execute(api, clock)
        self.assertTrue(report["ok"])
        self.assertEqual(api.refreshes, 1)

    def test_expired_attestation_is_reissued(self):
        clock = FakeClock()
        api = FakeApi(clock, expire_attestation_once=True)
        report = execute(api, clock)
        self.assertTrue(report["ok"])
        attestations = [call for call in api.calls if call[1].endswith("/domain-principal/attestations")]
        self.assertGreaterEqual(len(attestations), 5)
        self.assertEqual(api.refreshes, 0)

    def test_post_window_requires_a_strictly_greater_revision(self):
        clock = FakeClock()
        api = FakeApi(clock, post_revision=hex_revision(0))
        with self.assertRaises(workload.WorkloadError) as raised:
            execute(api, clock)
        self.assertIn("did not advance", str(raised.exception))

    def test_extra_workers_log_in_as_existing_users(self):
        clock = FakeClock()
        api = FakeApi(clock)
        report = execute(api, clock)
        self.assertTrue(report["ok"])
        logins = [call for call in api.calls if call[1].endswith("/auth/login")]
        self.assertEqual(len(logins), 2)

    def test_measured_window_does_not_start_an_operation_after_the_deadline(self):
        clock = FakeClock()
        api = FakeApi(clock)
        original_sleep = api.clock.sleep
        def slow_sleep(seconds):
            original_sleep(0.3 if seconds == 0.01 else seconds)
        api.clock.sleep = slow_sleep
        report = execute(
            api, clock, parameters("independent", warmup_seconds=0.05, duration_seconds=0.5, concurrency=1),
        )
        self.assertTrue(report["ok"])
        measured = report["all"]["successes"]
        self.assertGreater(measured, 0)
        self.assertLess(measured, 12)

    def test_independent_uses_a_single_series(self):
        clock = FakeClock()
        api = FakeApi(clock)
        report = execute(api, clock, parameters("independent"))
        self.assertTrue(report["ok"])
        self.assertEqual(report["scenario"], "independent")
        self.assertGreater(report["all"]["successes"], 0)
        self.assertNotIn("hot", report)
        self.assertNotIn("spread", report)

    def test_does_not_import_the_smoke(self):
        self.assertNotIn("api_http_smoke", sys.modules)
        source = (BENCH / "workload.py").read_text()
        self.assertNotIn("api-http-smoke", source)
        self.assertNotIn("api_http_smoke", source)


if __name__ == "__main__":
    unittest.main()

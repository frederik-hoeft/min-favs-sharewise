"""The broker journey's evidence and its fault proxy, without a cluster (P93C-T16)."""

from __future__ import annotations

import base64
import contextlib
import http.client
import http.server
import io
import json
from pathlib import Path
import shutil
import ssl
import subprocess
import sys
import tempfile
import threading
from types import SimpleNamespace
import unittest
from unittest.mock import patch

ROOT = Path(__file__).resolve().parents[2]
K3D = ROOT / "deploy" / "k3d"
for entry in (K3D, K3D / "origin" / "fault-proxy"):
    if str(entry) not in sys.path:
        sys.path.insert(0, str(entry))

import broker_journey  # noqa: E402
import runtime  # noqa: E402
import proxy  # noqa: E402
from broker_journey import Account, Attempt, ClusterError, Journey, Projection  # noqa: E402

GROUP = "018f8706-7b6e-7acc-9061-c3e78a1be410"
PATH = f"/api/finance/v1/groups/{GROUP}/internal/events/group-created"


def attempt(event: str, outcome: str, lost: bool = False, group: str = GROUP, at: float = 0) -> Attempt:
    return Attempt(event, group, "group-created", "{}", outcome, lost, at)


class EvidenceTests(unittest.TestCase):
    def test_the_lost_answer_must_have_committed_and_be_redelivered_as_a_no_op(self) -> None:
        other = attempt("e2", "COMMITTED")
        lost = attempt("e1", "COMMITTED", lost=True)
        self.assertEqual(lost, broker_journey.require_lost_answer_repeated(
            [lost, other, attempt("e1", "NO_OP", at=30)], GROUP))
        for attempts in ([other], [lost, other], [lost, attempt("e1", "COMMITTED", at=30)],
                         [lost, attempt("e1", "NO_OP", at=1)],
                         [attempt("e1", "NO_OP", lost=True), attempt("e1", "NO_OP", at=30)],
                         [attempt("e1", "COMMITTED", lost=True, group="elsewhere"), attempt("e1", "NO_OP", at=30)]):
            with self.subTest(attempts=attempts), self.assertRaises(ClusterError):
                broker_journey.require_lost_answer_repeated(attempts, GROUP)

    def test_only_successful_projection_requests_of_the_group_count(self) -> None:
        def line(group: str, route: str, status: int) -> str:
            return (f'10.42.0.7 - - [31/Dec/2026:12:00:00 +0000] "POST /api/finance/v1/groups/{group}/internal/events/'
                    f'{route} HTTP/1.1" {status} 120\n')
        log = (line(GROUP, "member-added", 200) + line(GROUP, "group-created", 200) + line(GROUP, "member-added", 503)
               + line("018f8706-7b6e-7acc-9061-c3e78a1be411", "member-removed", 200))
        self.assertEqual(["group-created", "member-added"], broker_journey.routes_in_access_log(log, GROUP))

    def journey(self, projection: Projection, members: list[str], revision: int) -> Journey:
        def sql(statement: str) -> str:
            if "finance.groups" in statement:
                return json.dumps({"root": projection.root, "actors": projection.actors or None})
            return str(revision) if "membership_revision" in statement else json.dumps(members)
        return Journey({}, {}, sql)

    def test_the_projection_must_match_the_expectation_and_group_management(self) -> None:
        owner, guest = Account("u1", ""), Account("u2", "")
        expected = {owner: (True, 1), guest: (False, 3)}
        observed = Projection("open", {"u1": (True, 1), "u2": (False, 3)})
        self.journey(observed, ["u1"], 3).await_projection(GROUP, expected, timeout=0)
        for projection, members, revision in (
                (Projection(), ["u1"], 3), (Projection("provisioning", observed.actors), ["u1"], 3),
                (Projection("open", {"u1": (True, 1)}), ["u1"], 3), (observed, ["u1", "u2"], 3),
                (observed, ["u1"], 4)):
            with self.subTest(projection=projection, members=members), self.assertRaises(ClusterError):
                self.journey(projection, members, revision).await_projection(GROUP, expected, timeout=0)

    def test_an_unavailable_receiver_needs_new_attempts_and_facts_in_the_retry_queue(self) -> None:
        waiting = {broker_journey.QUEUE: 0, broker_journey.RETRY: 2, broker_journey.DEAD_LETTERS: 0}
        unconsumed = {broker_journey.QUEUE: 2, broker_journey.RETRY: 0, broker_journey.DEAD_LETTERS: 0}
        # Attempts seen before the outage, during it, after the restart, and at the next retry.
        for counts, depths, passes in (((1, 3, 3, 5), waiting, True), ((1, 3, 3, 3), waiting, False),
                                       ((1, 1), waiting, False), ((1, 3, 3, 5), unconsumed, False)):
            journey = Journey({}, {}, lambda _: json.dumps({"root": None, "actors": None}))
            remaining = list(counts)
            with self.subTest(counts=counts, depths=depths), patch.multiple(
                    journey, create=True, kubectl=lambda *_: "", create_group=lambda *_: GROUP, depths=lambda: depths,
                    unreachable_receiver_attempts=lambda: remaining.pop(0), await_projection=lambda *_, **__: None,
                    await_settled=lambda: None), patch.object(broker_journey, "_wait_pods_gone"), \
                    patch.object(broker_journey, "eventually", lambda _, probe, **__: probe()):
                with contextlib.nullcontext() if passes else self.assertRaises(AssertionError):
                    broker_journey.unavailable_receiver(journey, Account("u1", ""))

    def test_settled_requires_empty_queues_and_no_dead_letter(self) -> None:
        for main, retry, dead, settled in ((0, 0, 0, True), (1, 0, 0, False), (0, 1, 0, False), (0, 0, 1, False)):
            depths = {broker_journey.QUEUE: main, broker_journey.RETRY: retry, broker_journey.DEAD_LETTERS: dead}
            journey = Journey({}, {}, lambda _: "")
            ticks = iter(range(0, 1000, 100))
            wait = broker_journey.eventually
            with self.subTest(depths=depths), patch.object(journey, "depths", lambda: depths), \
                    patch.object(broker_journey, "eventually", lambda description, probe: wait(
                        description, probe, pause=lambda _: None, clock=lambda: next(ticks))):
                with contextlib.nullcontext() if settled else self.assertRaises(ClusterError):
                    journey.await_settled()


@unittest.skipUnless(shutil.which("openssl"), "openssl is not available")
class FaultProxyTests(unittest.TestCase):
    def setUp(self) -> None:
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.directory = Path(temp.name)
        self.certificate, key = self.directory / "tls.crt", self.directory / "tls.key"
        subprocess.run(
            ["openssl", "req", "-x509", "-newkey", "ec", "-pkeyopt", "ec_paramgen_curve:P-256", "-nodes",
             "-keyout", str(key), "-out", str(self.certificate), "-subj", "/CN=localhost", "-days", "1",
             "-addext", "subjectAltName=DNS:localhost"], check=True, capture_output=True)
        self.received: list[dict[str, str | None]] = []
        test = self

        class Finance(http.server.BaseHTTPRequestHandler):
            def do_POST(self) -> None:
                body = self.rfile.read(int(self.headers["Content-Length"])).decode()
                test.received.append({"path": self.path, "authorization": self.headers["Authorization"], "body": body})
                status = 200 if "Bearer" in (self.headers["Authorization"] or "") else 401
                answer = b'{"outcome":"COMMITTED"}'
                self.send_response(status)
                self.send_header("Content-Type", "application/json")
                self.send_header("Content-Length", str(len(answer)))
                self.end_headers()
                self.wfile.write(answer)

            def log_message(self, *_: object) -> None:
                pass

        finance = http.server.ThreadingHTTPServer(("localhost", 0), Finance)
        tls = ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER)
        tls.load_cert_chain(self.certificate, key)
        finance.socket = tls.wrap_socket(finance.socket, server_side=True)
        self.proxy = proxy.serve(f"https://localhost:{finance.server_port}", str(self.certificate), str(key),
                                 str(self.certificate), ("localhost", 0))
        for server in (finance, self.proxy):
            threading.Thread(target=server.serve_forever, daemon=True).start()
            self.addCleanup(server.server_close)
            self.addCleanup(server.shutdown)
        self.marker = self.directory / "lose-next"
        marker = patch.object(proxy, "LOSE_NEXT", self.marker)
        marker.start()
        self.addCleanup(marker.stop)

    def post(self, bearer: str = "Bearer secret") -> tuple[int, str]:
        connection = http.client.HTTPSConnection("localhost", self.proxy.server_port, timeout=10,
                                                 context=ssl.create_default_context(cafile=str(self.certificate)))
        try:
            connection.request("POST", PATH, json.dumps({"eventId": "e1", "groupId": GROUP}),
                               {"Authorization": bearer, "Content-Type": "application/json"})
            response = connection.getresponse()
            return response.status, response.read().decode()
        finally:
            connection.close()

    def test_forwards_the_request_and_loses_only_the_chosen_answer_after_the_commit(self) -> None:
        output = io.StringIO()
        with contextlib.redirect_stdout(output):
            self.assertEqual((200, '{"outcome":"COMMITTED"}'), self.post())
            self.marker.touch()
            # A refused request committed nothing, so it does not use up the marker.
            self.assertEqual(401, self.post(bearer="none")[0])
            with self.assertRaises((http.client.RemoteDisconnected, ConnectionError, ssl.SSLError)):
                self.post()
            self.assertEqual(200, self.post()[0])
        self.assertEqual({"path": PATH, "authorization": "Bearer secret",
                          "body": json.dumps({"eventId": "e1", "groupId": GROUP})}, self.received[0])
        self.assertEqual(4, len(self.received))
        attempts = broker_journey.parse_attempts("a line from kubectl\n" + output.getvalue())
        self.assertEqual([("COMMITTED", False), (None, False), ("COMMITTED", True), ("COMMITTED", False)],
                         [(item.outcome, item.lost) for item in attempts])
        self.assertEqual(("e1", GROUP, "group-created"), (attempts[0].event, attempts[0].group, attempts[0].route))
        self.assertNotIn("secret", output.getvalue())
        self.assertIsNone(attempts[0].signer)
        self.assertLessEqual(attempts[0].at, attempts[3].at)

    def test_names_the_signing_certificate_of_a_credential(self) -> None:
        pem = self.certificate.read_text()
        der = ssl.PEM_cert_to_DER_cert(pem)
        header = base64.urlsafe_b64encode(json.dumps({"x5c": [base64.b64encode(der).decode()]}).encode()).decode()
        journey = Journey({}, {}, lambda _: "")
        # The Secret may hold the chain; the leaf comes first.
        chain = base64.b64encode((pem + pem.replace("A", "B")).encode()).decode()
        with patch.object(journey, "kubectl", lambda *_: chain):
            self.assertEqual(journey.signing_leaf(), proxy.signer(f"Bearer {header.rstrip('=')}.claims.signature"))
        for other in (None, "", "Bearer secret", "Bearer e30.claims.signature"):
            self.assertIsNone(proxy.signer(other))


class WiringTests(unittest.TestCase):
    def test_the_duplicate_is_published_without_the_password_in_the_kubectl_arguments(self) -> None:
        calls: list[tuple[tuple[str, ...], str | None]] = []
        journey = Journey({}, {}, lambda _: "")
        journey.kubectl = lambda *_: "cGFzc3dvcmQ="  # type: ignore[method-assign]
        journey.exec = lambda _, *args, stdin=None: calls.append((args, stdin))  # type: ignore[method-assign]
        journey.publish_again(Attempt("e1", GROUP, "group-created", '{"eventId":"e1"}', "COMMITTED", False))
        (args, stdin), = calls
        self.assertEqual('password\n{"eventId":"e1"}', stdin)
        self.assertNotIn("password", [arg for arg in args if not arg.startswith("IFS=")])

    def test_the_smoke_build_removes_exactly_the_local_listener(self) -> None:
        dockerfile = (ROOT / "src/backend/sharewise/Dockerfile").read_text(encoding="utf-8")
        listener = "finance/src/main/java/de/hsh/favs/sharewise/finance/internal/events/GroupEventListener.java"
        self.assertIn(f"rm {listener} ", dockerfile)
        self.assertTrue((ROOT / "src/backend/sharewise" / listener).is_file(), "D2 removes this build with the listener")
        self.assertTrue(dockerfile.rstrip().endswith("FROM runtime AS production"))

    def test_teardown_reclaims_the_smoke_build(self) -> None:
        plan = {"checkout": str(ROOT)}
        with patch.object(broker_journey, "invoke", return_value=SimpleNamespace(returncode=0)) as build:
            image = broker_journey.build_without_local_listener(
                Journey(plan, {"docker": "docker"}, lambda _: ""), "smoke-1")
        self.assertIn(image, runtime.disposable_image_refs(plan, "smoke-1"))
        self.assertIn("broker-only-smoke", build.call_args.args[1])


if __name__ == "__main__":
    unittest.main()

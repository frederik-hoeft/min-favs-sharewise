"""Broker topology tool contract (P9.3a, D3 to D5; P93A-T09), without a running broker."""

import base64
import contextlib
import hashlib
import http.client
import importlib.util
import io
import json
import os
import stat
from pathlib import Path
import tempfile
import unittest
import urllib.parse

ROOT = Path(__file__).resolve().parents[2]
SPEC = importlib.util.spec_from_file_location("broker", ROOT / "deploy/rabbitmq/broker.py")
broker = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(broker)
TOPOLOGY = broker.load_topology()


class FakeResponse(io.BytesIO):
    def __enter__(self):
        return self

    def __exit__(self, *exc):
        return False


class FakeBroker:
    """Records requests and serves GETs from an in-memory topology."""

    def __init__(self, exchanges=(), queues=(), bindings=()):
        self.requests = []
        self.state = {"exchanges": list(exchanges), "queues": list(queues), "bindings": list(bindings)}

    def __call__(self, request, timeout):
        path = urllib.parse.unquote(urllib.parse.urlparse(request.full_url).path)
        body = json.loads(request.data) if request.data else None
        self.requests.append((request.get_method(), path, body, request.get_header("Authorization")))
        if request.get_method() == "GET":
            kind = path.split("/")[2]
            return FakeResponse(json.dumps(self.state[kind]).encode())
        return FakeResponse(b"")


def complete_state():
    return dict(
        exchanges=[{"name": e["name"], "type": e["type"], "durable": True} for e in TOPOLOGY["exchanges"]],
        queues=[{"name": q["name"], "durable": True, "arguments": q["arguments"]} for q in TOPOLOGY["queues"]],
        bindings=[{**b, "destination_type": "queue"} for b in TOPOLOGY["bindings"]])


def api(fake):
    return broker.ManagementApi("http://broker:15672", "user", "secret", opener=fake)


class RenderTests(unittest.TestCase):
    """Deployments import the rendered definitions on broker boot (D5, declarative)."""

    def setUp(self):
        self._dir = tempfile.TemporaryDirectory()
        self.root = Path(self._dir.name)
        self.secrets = self.root / "identities"
        self.secrets.mkdir()
        for identity in TOPOLOGY["identities"]:
            (self.secrets / identity["name"]).write_text(identity["name"] + "-secret\n")
        self.admin = self.root / "admin"
        self.admin.mkdir()
        (self.admin / "password").write_text("admin-secret\n")

    def tearDown(self):
        self._dir.cleanup()

    @staticmethod
    def matches(stored_hash, password):
        raw = base64.b64decode(stored_hash)
        salt, digest = raw[:4], raw[4:]
        return digest == hashlib.sha256(salt + password.encode()).digest()

    def rendered(self):
        return broker.render(TOPOLOGY, "admin-secret", self.secrets)

    def test_password_hash_uses_rabbitmq_sha256_format(self):
        stored = broker.password_hash("secret", salt=b"\x01\x02\x03\x04")
        raw = base64.b64decode(stored)
        self.assertEqual(36, len(raw))
        self.assertEqual(b"\x01\x02\x03\x04", raw[:4])
        self.assertTrue(self.matches(stored, "secret"))
        self.assertFalse(self.matches(stored, "other"))

    def test_every_identity_and_the_administrator_get_hashed_passwords_only(self):
        definitions = self.rendered()
        users = {user["name"]: user for user in definitions["users"]}
        expected = {identity["name"] for identity in TOPOLOGY["identities"]} | {"sharewise-admin"}
        self.assertEqual(expected, set(users))
        self.assertEqual(["administrator"], users["sharewise-admin"]["tags"])
        self.assertEqual(["monitoring"], users["topology-check"]["tags"])
        for name, user in users.items():
            password = "admin-secret" if name == "sharewise-admin" else name + "-secret"
            self.assertEqual("rabbit_password_hashing_sha256", user["hashing_algorithm"])
            self.assertTrue(self.matches(user["password_hash"], password), name)
            self.assertNotIn("password", user)
        self.assertNotIn("-secret", json.dumps(definitions), "no plaintext password is written")

    def test_salts_differ_between_users(self):
        hashes = [base64.b64decode(user["password_hash"])[:4] for user in self.rendered()["users"]]
        self.assertEqual(len(hashes), len(set(hashes)))

    def test_topology_and_permissions_match_the_topology_file(self):
        definitions = self.rendered()
        vhost = TOPOLOGY["vhost"]
        self.assertEqual([vhost], [v["name"] for v in definitions["vhosts"]])
        self.assertEqual({(e["name"], e["type"]) for e in TOPOLOGY["exchanges"]},
                         {(e["name"], e["type"]) for e in definitions["exchanges"]})
        self.assertTrue(all(e["durable"] and not e["auto_delete"] and e["vhost"] == vhost
                            for e in definitions["exchanges"]))
        self.assertEqual({q["name"]: q["arguments"] for q in TOPOLOGY["queues"]},
                         {q["name"]: q["arguments"] for q in definitions["queues"]})
        self.assertTrue(all(q["durable"] and not q["auto_delete"] for q in definitions["queues"]))
        self.assertEqual({(b["source"], b["destination"], b["routing_key"]) for b in TOPOLOGY["bindings"]},
                         {(b["source"], b["destination"], b["routing_key"])
                          for b in definitions["bindings"] if b["destination_type"] == "queue"})
        permissions = {p["user"]: p for p in definitions["permissions"]}
        for identity in TOPOLOGY["identities"]:
            granted = permissions[identity["name"]]
            self.assertEqual((identity["configure"], identity["write"], identity["read"]),
                             (granted["configure"], granted["write"], granted["read"]))
        self.assertEqual(".*", permissions["sharewise-admin"]["configure"])
        topic = {(t["user"], t["exchange"], t["write"], t["read"]) for t in definitions["topic_permissions"]}
        expected = {(i["name"], t["exchange"], t["write"], t["read"])
                    for i in TOPOLOGY["identities"] for t in i["topic"]}
        self.assertEqual(expected, topic)

    def test_missing_or_empty_identity_secret_fails(self):
        (self.secrets / "topology-check").write_text("  \n")
        with self.assertRaises(broker.BrokerError):
            self.rendered()
        (self.secrets / "topology-check").unlink()
        with self.assertRaises(OSError):
            self.rendered()

    def test_cli_writes_a_private_file_and_never_prints_secrets(self):
        output = self.root / "out" / "definitions.json"
        stdout, stderr = io.StringIO(), io.StringIO()
        with contextlib.redirect_stdout(stdout), contextlib.redirect_stderr(stderr):
            status = broker.main(["render", "--password-file", str(self.admin / "password"),
                                  "--secrets-dir", str(self.secrets), "--output", str(output)])
        self.assertEqual(0, status)
        self.assertEqual(0o600, stat.S_IMODE(os.stat(output).st_mode))
        self.assertNotIn("secret", stdout.getvalue() + stderr.getvalue())
        definitions = json.loads(output.read_text())
        self.assertEqual(len(TOPOLOGY["identities"]) + 1, len(definitions["users"]))
        self.assertEqual([], [p.name for p in output.parent.iterdir() if p.name.startswith(".")])

    def test_cli_render_failure_exits_2_without_writing(self):
        (self.secrets / "iam-publisher").unlink()
        output = self.root / "definitions.json"
        with contextlib.redirect_stderr(io.StringIO()):
            status = broker.main(["render", "--password-file", str(self.admin / "password"),
                                  "--secrets-dir", str(self.secrets), "--output", str(output)])
        self.assertEqual(2, status)
        self.assertFalse(output.exists())


class ExitCodeTests(unittest.TestCase):
    """Callers retry only while the broker is unreachable (exit code 3)."""

    def run_main(self, opener_error):
        def opener(request, timeout):
            raise opener_error

        original = broker.ManagementApi.__init__

        def patched(self, base_url, user, password, opener_arg=None):
            original(self, base_url, user, password, opener=opener)

        with tempfile.TemporaryDirectory() as directory:
            password = Path(directory, "password")
            password.write_text("secret")
            broker.ManagementApi.__init__ = patched
            try:
                with contextlib.redirect_stderr(io.StringIO()):
                    return broker.main(["check", "--url", "http://broker:15672", "--user", "u",
                                        "--password-file", str(password)])
            finally:
                broker.ManagementApi.__init__ = original

    def test_connection_errors_and_503_are_retryable(self):
        self.assertEqual(3, self.run_main(urllib.error.URLError("connection refused")))
        self.assertEqual(3, self.run_main(urllib.error.HTTPError("http://b", 503, "unavailable", {}, None)))
        self.assertEqual(3, self.run_main(http.client.IncompleteRead(b"")))
        self.assertEqual(3, self.run_main(ConnectionResetError()))

    def test_truncated_json_is_retryable(self):
        class Response:
            def __enter__(self):
                return self

            def __exit__(self, *exc):
                return False

            def read(self):
                return b'{"name": '

        api = broker.ManagementApi("http://broker:15672", "u", "p", opener=lambda request, timeout: Response())
        with self.assertRaises(broker.BrokerUnreachable):
            api.request("GET", "/api/overview")

    def test_authentication_and_other_http_errors_are_permanent(self):
        self.assertEqual(2, self.run_main(urllib.error.HTTPError("http://b", 401, "unauthorized", {}, None)))
        self.assertEqual(2, self.run_main(urllib.error.HTTPError("http://b", 400, "bad request", {}, None)))


class TopologyFileTests(unittest.TestCase):
    def test_every_subscription_has_retry_redeliver_and_dead_letter_paths(self):
        bindings = {(b["source"], b["destination"], b["routing_key"]) for b in TOPOLOGY["bindings"]}
        for queue in ("groups.iam-user-projection", "finance.group-projection"):
            self.assertIn(("sharewise.redeliver", queue, queue), bindings)
            self.assertIn(("sharewise.retry", queue + ".retry", queue), bindings)
            self.assertIn(("sharewise.dead-letter", queue + ".dead-letter", queue), bindings)
            arguments = {q["name"]: q["arguments"] for q in TOPOLOGY["queues"]}
            for name in (queue, queue + ".retry", queue + ".dead-letter"):
                self.assertEqual(-1, arguments[name]["x-delivery-limit"], name)
            self.assertEqual("at-least-once", arguments[queue]["x-dead-letter-strategy"])
            self.assertEqual("reject-publish", arguments[queue + ".retry"]["x-overflow"])
            self.assertNotIn("x-message-ttl", arguments[queue])
            self.assertNotIn("x-message-ttl", arguments[queue + ".dead-letter"])

    def test_no_runtime_identity_may_configure_or_use_the_default_exchange(self):
        for identity in TOPOLOGY["identities"]:
            self.assertEqual("^$", identity["configure"], identity["name"])
            # RabbitMQ authorizes the default exchange under the name amq.default.
            self.assertNotRegex("amq.default", identity["write"], identity["name"])


class ApplyTests(unittest.TestCase):
    def test_applies_every_resource_with_passwords_from_files(self):
        fake = FakeBroker()
        with tempfile.TemporaryDirectory() as secrets:
            for identity in TOPOLOGY["identities"]:
                Path(secrets, identity["name"]).write_text(identity["name"] + "-pw\n")
            broker.apply(api(fake), TOPOLOGY, Path(secrets))

        paths = [(method, path) for method, path, _, _ in fake.requests]
        self.assertIn(("PUT", "/api/vhosts/sharewise"), paths)
        self.assertEqual(len(TOPOLOGY["queues"]), sum(1 for _, p in paths if p.startswith("/api/queues/")))
        self.assertEqual(len(TOPOLOGY["bindings"]), sum(1 for _, p in paths if p.startswith("/api/bindings/")))
        users = {path: body for method, path, body, _ in fake.requests if path.startswith("/api/users/")}
        self.assertEqual("iam-publisher-pw", users["/api/users/iam-publisher"]["password"])
        self.assertEqual("monitoring", users["/api/users/topology-check"]["tags"])

    def test_refuses_empty_secrets(self):
        with tempfile.TemporaryDirectory() as secrets:
            for identity in TOPOLOGY["identities"]:
                Path(secrets, identity["name"]).write_text("\n")
            with self.assertRaises(broker.BrokerError):
                broker.apply(api(FakeBroker()), TOPOLOGY, Path(secrets))


class CheckTests(unittest.TestCase):
    def test_complete_topology_is_ready(self):
        self.assertEqual([], broker.check(api(FakeBroker(**complete_state())), TOPOLOGY))

    def test_missing_binding_fails_even_if_a_catch_all_queue_matches(self):
        state = complete_state()
        state["bindings"] = [b for b in state["bindings"]
                             if b["destination"] != "finance.group-projection"
                             or b["source"] != "sharewise.groups.events"
                             or b["routing_key"] != "groups.member-added.v1"]
        state["queues"].append({"name": "diagnostics", "durable": True, "arguments": {}})
        state["bindings"].append({"source": "sharewise.groups.events", "destination": "diagnostics",
                                  "routing_key": "#", "destination_type": "queue"})

        problems = broker.check(api(FakeBroker(**state)), TOPOLOGY)

        self.assertEqual(["binding sharewise.groups.events -> finance.group-projection "
                          "(groups.member-added.v1) missing"], problems)

    def test_changed_queue_arguments_are_reported(self):
        state = complete_state()
        state["queues"][0] = {**state["queues"][0], "arguments": {"x-queue-type": "classic"}}

        self.assertEqual(1, len(broker.check(api(FakeBroker(**state)), TOPOLOGY)))


class ReplayTests(unittest.TestCase):
    def test_moves_dead_letters_with_confirmed_one_off_shovel(self):
        fake = FakeBroker()

        name = broker.replay(api(fake), TOPOLOGY, "groups.iam-user-projection", "p@ss/word",
                             "rabbitmq", 5672, now=lambda: 1700000000)

        method, path, body, _ = fake.requests[0]
        self.assertEqual("replay-groups.iam-user-projection-1700000000", name)
        self.assertEqual(("PUT", f"/api/parameters/shovel/sharewise/{name}"), (method, path))
        value = body["value"]
        self.assertEqual("groups.iam-user-projection.dead-letter", value["src-queue"])
        self.assertEqual(("sharewise.redeliver", "groups.iam-user-projection"),
                         (value["dest-exchange"], value["dest-exchange-key"]))
        self.assertEqual("on-confirm", value["ack-mode"])
        self.assertEqual("queue-length", value["src-delete-after"])
        self.assertTrue(value["src-predeclared"])
        self.assertIn("sharewise-operator:p%40ss%2Fword@rabbitmq:5672/sharewise", value["src-uri"])

    def test_rejects_unknown_queues(self):
        with self.assertRaises(broker.BrokerError):
            broker.replay(api(FakeBroker()), TOPOLOGY, "sharewise.retry", "pw", "rabbitmq", 5672)


if __name__ == "__main__":
    unittest.main()

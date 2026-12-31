"""Broker Secrets for local and disposable k3d namespaces (P9.3a/b)."""

from __future__ import annotations

import base64
import json
import re
from pathlib import Path
import sys
import tempfile
from types import SimpleNamespace
import unittest

ROOT = Path(__file__).resolve().parents[2]
sys.path.insert(0, str(ROOT / "deploy" / "k3d"))

import brokerstate  # noqa: E402
from runtime import ClusterError  # noqa: E402


class FakeCluster:
    """Answers kubectl get/create/delete for Secrets and PVCs and records created values."""

    def __init__(self, present: dict[tuple[str, str], dict[str, str]]):
        self.objects = dict(present)
        self.created: list[str] = []
        self.deleted: list[str] = []
        self.restarted: list[str] = []

    def __call__(self, argv):
        args = argv[argv.index("--kubeconfig") + 2:] if "--kubeconfig" in argv else argv[1:]
        if args[:2] == ["create", "secret"]:
            name = args[3]
            values = {}
            for index, arg in enumerate(args):
                if arg == "--from-file":
                    path = Path(args[index + 1])
                    values[path.name] = path.read_text(encoding="utf-8")
            self.objects[("secret", name)] = values
            self.created.append(name)
            return SimpleNamespace(returncode=0, stdout="", stderr="")
        if args[:1] == ["delete"]:
            self.objects.pop((args[1], args[2]), None)
            self.deleted.append(args[2])
            return SimpleNamespace(returncode=0, stdout="", stderr="")
        if args[:2] == ["rollout", "restart"]:
            self.restarted.append(args[2])
            return SimpleNamespace(returncode=0, stdout="", stderr="")
        if args[:2] == ["rollout", "status"]:
            self.restarted.append("waited:" + args[2])
            return SimpleNamespace(returncode=0, stdout="", stderr="")
        if args[:1] == ["get"]:
            key = (args[1], args[2])
            if key not in self.objects:
                return SimpleNamespace(returncode=1, stdout="", stderr=f'{key[0]} "{key[1]}" not found')
            if "-o" in args:
                data = {k: base64.b64encode(v.encode()).decode() for k, v in self.objects[key].items()}
                return SimpleNamespace(returncode=0, stdout=json.dumps({"data": data}), stderr="")
            return SimpleNamespace(returncode=0, stdout=key[1], stderr="")
        return SimpleNamespace(returncode=0, stdout="", stderr="")


class EnsureBrokerSecretsTests(unittest.TestCase):
    def setUp(self) -> None:
        self._state = tempfile.TemporaryDirectory()
        self.plan = {"state_dir": self._state.name, "kubeconfig": "/tmp/kubeconfig",
                     "launcher": "deploy/scripts/k3d.sh", "action": "up"}
        self.tools = {"kubectl": "kubectl"}

    def tearDown(self) -> None:
        self._state.cleanup()

    def ensure(self, cluster: FakeCluster) -> None:
        brokerstate.ensure_broker_secrets(self.plan, self.tools, cluster, "sharewise")

    def test_fresh_namespace_gets_admin_and_identity_secrets(self) -> None:
        cluster = FakeCluster({})
        self.ensure(cluster)

        self.assertEqual(["sharewise-broker-admin", "sharewise-broker-identities"], cluster.created)
        identities = cluster.objects[("secret", "sharewise-broker-identities")]
        self.assertEqual(set(brokerstate.IDENTITIES), set(identities))
        values = [*identities.values(), cluster.objects[("secret", "sharewise-broker-admin")]["password"]]
        self.assertEqual(len(values), len(set(values)), "every password is distinct")
        self.assertTrue(all(len(value) == 64 for value in values))
        self.assertEqual([], list(Path(self._state.name).iterdir()), "no password file is left behind")

    def test_complete_secrets_are_kept_and_nothing_restarts(self) -> None:
        identities = {identity: identity + "-pw" for identity in brokerstate.IDENTITIES}
        cluster = FakeCluster({("secret", "sharewise-broker-admin"): {"password": "a"},
                               ("secret", "sharewise-broker-identities"): identities,
                               ("statefulset", "rabbitmq"): {}, ("deployment", "backend"): {}})
        self.ensure(cluster)

        self.assertEqual([], cluster.created)
        self.assertEqual([], cluster.deleted)
        self.assertEqual([], cluster.restarted)

    def test_lost_admin_secret_is_regenerated_even_with_broker_data(self) -> None:
        # The broker imports the administrator from its definitions on every boot, so an
        # existing data volume no longer pins the old password.
        identities = {identity: identity + "-pw" for identity in brokerstate.IDENTITIES}
        cluster = FakeCluster({("secret", "sharewise-broker-identities"): identities,
                               ("pvc", "data-rabbitmq-0"): {}, ("statefulset", "rabbitmq"): {}})
        self.ensure(cluster)

        self.assertEqual(["sharewise-broker-admin"], cluster.created)
        self.assertEqual(["statefulset/rabbitmq", "waited:statefulset/rabbitmq"], cluster.restarted)

    def test_existing_admin_password_is_never_replaced(self) -> None:
        cluster = FakeCluster({("secret", "sharewise-broker-admin"): {"password": "kept"}})
        self.ensure(cluster)

        self.assertEqual(["sharewise-broker-identities"], cluster.created)
        self.assertEqual("kept", cluster.objects[("secret", "sharewise-broker-admin")]["password"])

    def test_incomplete_identities_are_regenerated(self) -> None:
        cluster = FakeCluster({("secret", "sharewise-broker-admin"): {"password": "a"},
                               ("secret", "sharewise-broker-identities"): {"topology-check": "x"}})
        self.ensure(cluster)

        self.assertEqual(["sharewise-broker-identities"], cluster.deleted)
        self.assertEqual(["sharewise-broker-identities"], cluster.created)
        identities = cluster.objects[("secret", "sharewise-broker-identities")]
        self.assertEqual(set(brokerstate.IDENTITIES), set(identities))
        self.assertNotEqual("x", identities["topology-check"])
        self.assertEqual([], cluster.restarted, "nothing runs yet, nothing to restart")

    def test_regenerated_secrets_restart_the_broker_and_then_its_clients(self) -> None:
        cluster = FakeCluster({("secret", "sharewise-broker-admin"): {"password": "a"},
                               ("secret", "sharewise-broker-identities"): {"topology-check": "x"},
                               ("statefulset", "rabbitmq"): {}, ("deployment", "backend"): {},
                               ("deployment", "finance-messaging-gateway"): {}})
        self.ensure(cluster)

        self.assertEqual(["statefulset/rabbitmq", "waited:statefulset/rabbitmq", "deployment/backend",
                          "deployment/finance-messaging-gateway"], cluster.restarted)

    def test_fully_missing_identities_restart_the_broker_and_then_the_backend(self) -> None:
        # Deleting the whole identity Secret while broker and backend run (P3 of the PR review).
        cluster = FakeCluster({("secret", "sharewise-broker-admin"): {"password": "kept"},
                               ("statefulset", "rabbitmq"): {}, ("deployment", "backend"): {}})
        self.ensure(cluster)

        self.assertEqual(["sharewise-broker-identities"], cluster.created)
        self.assertEqual([], cluster.deleted)
        self.assertEqual(set(brokerstate.IDENTITIES),
                         set(cluster.objects[("secret", "sharewise-broker-identities")]))
        self.assertEqual("kept", cluster.objects[("secret", "sharewise-broker-admin")]["password"])
        self.assertEqual(["statefulset/rabbitmq", "waited:statefulset/rabbitmq", "deployment/backend"],
                         cluster.restarted)

    def test_empty_identity_value_counts_as_missing(self) -> None:
        identities = {identity: identity + "-pw" for identity in brokerstate.IDENTITIES}
        identities["groups-iam-consumer"] = ""
        cluster = FakeCluster({("secret", "sharewise-broker-admin"): {"password": "a"},
                               ("secret", "sharewise-broker-identities"): identities})
        self.ensure(cluster)

        self.assertEqual(["sharewise-broker-identities"], cluster.created)

    @unittest.skipUnless((ROOT / "deploy" / "rabbitmq" / "topology.json").is_file(),
                         "topology.json arrives with P9.3a (MR !86)")
    def test_identities_match_the_topology(self) -> None:
        topology = json.loads((ROOT / "deploy" / "rabbitmq" / "topology.json").read_text(encoding="utf-8"))
        self.assertEqual({identity["name"] for identity in topology["identities"]}, set(brokerstate.IDENTITIES))

    def test_passwords_never_appear_in_kubectl_arguments(self) -> None:
        calls = []
        inner = FakeCluster({})

        def recording(argv):
            calls.append(list(argv))
            return inner(argv)

        brokerstate.ensure_broker_secrets(self.plan, self.tools, recording, "sharewise")

        passwords = set(inner.objects[("secret", "sharewise-broker-identities")].values())
        for argv in calls:
            self.assertFalse(passwords & set(argv))


class WiringTests(unittest.TestCase):
    def test_local_and_disposable_namespaces_provision_and_wait_for_the_broker(self) -> None:
        k3d = ROOT / "deploy" / "k3d"
        self.assertIn("ensure_broker_secrets(plan, tools, run, ns)", (k3d / "appstate.py").read_text(encoding="utf-8"))
        self.assertIn("ensure_broker_secrets(plan, tools, run, namespace)",
                      (k3d / "disposable.py").read_text(encoding="utf-8"))
        self.assertIn('"statefulset/rabbitmq"', (k3d / "runtime.py").read_text(encoding="utf-8"))
        self.assertIn("components/broker", (k3d / "origin" / "kustomization.yaml").read_text(encoding="utf-8"))


if __name__ == "__main__":
    unittest.main()


class BackendExecTests(unittest.TestCase):
    """Every exec into the backend names its container.

    Without an explicit container, kubectl prints "Defaulted container ..." on stderr as soon as
    the pod has more than one container, and the launchers append stderr to the command output.
    """

    def test_every_backend_exec_names_the_backend_container(self) -> None:
        k3d = ROOT / "deploy" / "k3d"
        for path in sorted(k3d.glob("*.py")):
            text = path.read_text(encoding="utf-8")
            compact = " ".join(text.replace('"', " ").replace(",", " ").split())
            for match in re.finditer(r"exec deploy/backend", compact):
                index = match.start()
                window = compact[index:index + 60]
                self.assertIn("deploy/backend -c backend", window, f"{path.name}: {window}")

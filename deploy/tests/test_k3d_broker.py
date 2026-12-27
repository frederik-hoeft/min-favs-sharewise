"""Broker Secrets for local and disposable k3d namespaces (P9.3a/b)."""

from __future__ import annotations

import base64
import json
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

    def test_fresh_namespace_gets_all_secrets_with_aligned_backend_copies(self) -> None:
        cluster = FakeCluster({})
        self.ensure(cluster)

        self.assertEqual(["sharewise-broker-admin", "sharewise-broker-identities", "sharewise-broker-backend"],
                         cluster.created)
        identities = cluster.objects[("secret", "sharewise-broker-identities")]
        backend = cluster.objects[("secret", "sharewise-broker-backend")]
        self.assertEqual(set(brokerstate.IDENTITIES), set(identities))
        for identity in brokerstate.BACKEND_IDENTITIES:
            self.assertEqual(identities[identity], backend[f"sharewise.messaging.broker.{identity}.password"])
        values = [*identities.values(), cluster.objects[("secret", "sharewise-broker-admin")]["password"]]
        self.assertEqual(len(values), len(set(values)), "every password is distinct")
        self.assertTrue(all(len(value) == 64 for value in values))
        self.assertEqual([], list(Path(self._state.name).iterdir()), "no password file is left behind")

    def test_complete_secrets_are_kept(self) -> None:
        cluster = FakeCluster({("secret", "sharewise-broker-admin"): {"password": "a"},
                               ("secret", "sharewise-broker-identities"): {"iam-publisher": "x"},
                               ("secret", "sharewise-broker-backend"): {"k": "x"},
                               ("pvc", "data-rabbitmq-0"): {}})
        self.ensure(cluster)

        self.assertEqual([], cluster.created)

    def test_broker_data_without_admin_secret_is_refused(self) -> None:
        cluster = FakeCluster({("pvc", "data-rabbitmq-0"): {}})

        with self.assertRaises(ClusterError) as raised:
            self.ensure(cluster)

        self.assertIn("data-rabbitmq-0", str(raised.exception))
        self.assertEqual([], cluster.created)

    def test_lost_backend_copy_is_rebuilt_from_the_identities(self) -> None:
        identities = {identity: identity + "-pw" for identity in brokerstate.IDENTITIES}
        cluster = FakeCluster({("secret", "sharewise-broker-admin"): {"password": "a"},
                               ("secret", "sharewise-broker-identities"): identities,
                               ("pvc", "data-rabbitmq-0"): {}})
        self.ensure(cluster)

        self.assertEqual(["sharewise-broker-backend"], cluster.created)
        self.assertEqual("groups-iam-consumer-pw", cluster.objects[("secret", "sharewise-broker-backend")]
                         ["sharewise.messaging.broker.groups-iam-consumer.password"])

    def test_lost_identities_regenerate_and_replace_the_backend_copy(self) -> None:
        cluster = FakeCluster({("secret", "sharewise-broker-admin"): {"password": "a"},
                               ("secret", "sharewise-broker-backend"): {"stale": "old"},
                               ("pvc", "data-rabbitmq-0"): {}})
        self.ensure(cluster)

        self.assertEqual(["sharewise-broker-backend"], cluster.deleted)
        self.assertEqual(["sharewise-broker-identities", "sharewise-broker-backend"], cluster.created)
        identities = cluster.objects[("secret", "sharewise-broker-identities")]
        backend = cluster.objects[("secret", "sharewise-broker-backend")]
        self.assertEqual(identities["iam-publisher"], backend["sharewise.messaging.broker.iam-publisher.password"])
        self.assertNotIn("stale", backend)

    def test_identities_without_backend_identity_are_refused(self) -> None:
        cluster = FakeCluster({("secret", "sharewise-broker-admin"): {"password": "a"},
                               ("secret", "sharewise-broker-identities"): {"topology-check": "x"}})

        with self.assertRaises(ClusterError):
            self.ensure(cluster)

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

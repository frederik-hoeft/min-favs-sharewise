"""Traefik HelmChartConfig merge and monitoring install isolation."""

from __future__ import annotations

from pathlib import Path
from types import SimpleNamespace
import tempfile
import unittest
from unittest.mock import patch

ROOT = Path(__file__).resolve().parents[2]
import sys

sys.path.insert(0, str(ROOT / "deploy"))
from k3d.cluster import ClusterError, _up  # noqa: E402
from k3d.disposable import (  # noqa: E402
    DISPOSABLE_CLIENT_NAMESPACE,
    DISPOSABLE_NAMESPACE,
    teardown,
)
from k3d.monitoring import (  # noqa: E402
    _recover_interrupted_release,
    load_chart_pin,
)
from k3d.traefik import (  # noqa: E402
    helmchartconfig_yaml,
    merge_traefik_values,
)

K3D = ROOT / "deploy" / "k3d"
INFRA = ROOT / "deploy" / ".infra" / "infrastructure"
INFRA_METRICS = INFRA / "cluster" / "components" / "traefik-metrics" / "values.yaml"


def require_infra_metrics() -> None:
    if not INFRA_METRICS.is_file():
        raise unittest.SkipTest("infrastructure checkout is not present")


class TraefikMergeTests(unittest.TestCase):
    def test_developer_values_include_metrics_and_disposable_ports(self) -> None:
        require_infra_metrics()
        metrics = INFRA_METRICS.read_text(encoding="utf-8")
        disposable = (K3D / "traefik-disposable-ports.yaml").read_text(encoding="utf-8")
        marker = "valuesContent: |-\n"
        extra = "\n".join(
            line[4:] if line.startswith("    ") else line
            for line in disposable.split(marker, 1)[1].splitlines()
        )
        merged = merge_traefik_values(metrics, extra + "\n")
        self.assertIn("metrics:", merged)
        self.assertIn("port: 9100", merged)
        self.assertIn("allowExternalNameServices: true", merged)
        self.assertIn("allowCrossNamespace: false", merged)
        self.assertIn("smokeweb:", merged)
        self.assertIn("grafanaweb:", merged)
        self.assertIn("port: 18183", merged)
        self.assertIn("fixturewebsecure:", merged)
        self.assertIn("port: 9444", merged)
        document = helmchartconfig_yaml(merged)
        self.assertIn("name: traefik", document)
        self.assertIn("namespace: kube-system", document)
        self.assertEqual(document.count("kind: HelmChartConfig"), 1)

    def test_staging_values_omit_disposable_ports(self) -> None:
        require_infra_metrics()
        metrics = INFRA_METRICS.read_text(encoding="utf-8")
        merged = merge_traefik_values(metrics, None)
        self.assertIn("port: 9100", merged)
        self.assertIn("allowExternalNameServices: true", merged)
        self.assertIn("allowCrossNamespace: false", merged)
        self.assertNotIn("smokeweb", merged)
        self.assertNotIn("grafanaweb", merged)
        self.assertNotIn("fixturewebsecure", merged)

    def test_metrics_values_without_ports_fail_closed(self) -> None:
        with self.assertRaisesRegex(Exception, "must declare metrics and ports"):
            merge_traefik_values("metrics:\n  prometheus:\n    enabled: true\n", None)

    def test_unknown_top_level_keys_fail_closed(self) -> None:
        with self.assertRaisesRegex(Exception, "unsupported keys"):
            merge_traefik_values(
                "metrics:\n  prometheus:\n    enabled: true\n"
                "ports:\n  metrics:\n    port: 9100\n"
                "additionalArguments:\n  - --ping\n",
                None,
            )

    def test_staging_merge_matches_infra_helmchartconfig(self) -> None:
        require_infra_metrics()
        metrics = INFRA_METRICS.read_text(encoding="utf-8")
        config = (
            INFRA / "cluster" / "components" / "traefik-metrics" / "helmchartconfig.yaml"
        ).read_text(encoding="utf-8")
        merged = merge_traefik_values(metrics, None)
        document = helmchartconfig_yaml(merged)
        self.assertEqual(document, config if config.endswith("\n") else config + "\n")


class MonitoringInstallTests(unittest.TestCase):
    def test_up_reports_monitoring_failure_and_still_finishes(self) -> None:
        recorded: list[str] = []

        def fake_progress(message: str) -> None:
            recorded.append(message)

        plan = {
            "checkout": str(ROOT),
            "state_dir": tempfile.mkdtemp(),
            "cluster": "sharewise-local-k3d",
            "developer_iam_issuer": "https://localhost:28443",
            "kubeconfig": "/tmp/missing-kubeconfig",
            "probe_namespace": "sharewise-probes",
            "images": [],
        }
        with (
            patch("k3d.cluster.cluster_dir"),
            patch("k3d.cluster.k3d_config_text", return_value="apiVersion: k3d.io/v1alpha5\n"),
            patch("k3d.cluster._bring_up_cluster"),
            patch("k3d.cluster._write_kubeconfig"),
            patch("k3d.cluster.ensure_cert_manager"),
            patch("k3d.cluster._build_images", return_value="abc"),
            patch("k3d.cluster._apply_probes"),
            patch("k3d.cluster._kubectl", return_value=""),
            patch("k3d.cluster._require_running_build"),
            patch("k3d.cluster._ensure_ingress_ports"),
            patch("k3d.cluster.apply_traefik_config"),
            patch("k3d.cluster._ensure_local_secrets"),
            patch("k3d.cluster._apply_modulith"),
            patch("k3d.cluster._read_last_build_id", return_value=""),
            patch("k3d.cluster._write_last_build_id"),
            patch(
                "k3d.cluster.ensure_monitoring",
                side_effect=ClusterError("helm exploded"),
            ),
            patch("k3d.cluster.progress", fake_progress),
        ):
            _up(plan, {"docker": "docker", "k3d": "k3d", "kubectl": "kubectl"}, lambda argv: None, Path("/var/run/docker.sock"), {})
        self.assertTrue(any("application is ready" in item for item in recorded))
        self.assertTrue(any("Cluster ready" in item for item in recorded))


class ChartPinTests(unittest.TestCase):
    def test_load_chart_pin_reads_infra_file(self) -> None:
        pin_file = INFRA / "cluster" / "monitoring" / "chart.env"
        if not pin_file.is_file():
            raise unittest.SkipTest("infrastructure checkout is not present")
        pin = load_chart_pin(INFRA / "cluster")
        self.assertEqual(pin["KUBE_PROMETHEUS_STACK_CHART"], "kube-prometheus-stack")
        self.assertEqual(pin["KUBE_PROMETHEUS_STACK_VERSION"], "96.11.0")
        self.assertEqual(
            pin["KUBE_PROMETHEUS_STACK_SHA256"],
            "ac896d7acdda6d1e90abef05eb2006720c225deeb0eff77ac204b1ae65b61e03",
        )

    def test_load_chart_pin_does_not_require_k3d_keys(self) -> None:
        with tempfile.TemporaryDirectory() as temp:
            cluster = Path(temp) / "cluster"
            pin_dir = cluster / "monitoring"
            pin_dir.mkdir(parents=True)
            (pin_dir / "chart.env").write_text(
                "KUBE_PROMETHEUS_STACK_CHART=kube-prometheus-stack\n"
                "KUBE_PROMETHEUS_STACK_VERSION=96.11.0\n"
                "KUBE_PROMETHEUS_STACK_REPO=https://prometheus-community.github.io/helm-charts\n"
                "KUBE_PROMETHEUS_STACK_SHA256="
                "ac896d7acdda6d1e90abef05eb2006720c225deeb0eff77ac204b1ae65b61e03\n",
                encoding="utf-8",
            )
            pin = load_chart_pin(cluster)
            self.assertEqual(pin["KUBE_PROMETHEUS_STACK_VERSION"], "96.11.0")


class HelmRecoveryTests(unittest.TestCase):
    def test_pending_install_is_uninstalled_before_retry(self) -> None:
        recorded: list[list[str]] = []

        def run(argv: list[str]) -> SimpleNamespace:
            recorded.append(list(argv))
            if "status" in argv:
                return SimpleNamespace(
                    returncode=0,
                    stdout='{"info":{"status":"pending-install"}}',
                    stderr="",
                )
            return SimpleNamespace(returncode=0, stdout="", stderr="")

        _recover_interrupted_release(
            {"kubeconfig": "/tmp/kubeconfig"},
            "helm",
            run,
        )
        joined = [" ".join(argv) for argv in recorded]
        self.assertTrue(any("status" in item for item in joined))
        self.assertTrue(any("uninstall" in item for item in joined))
        self.assertFalse(any("rollback" in item for item in joined))

    def test_pending_upgrade_is_rolled_back_before_retry(self) -> None:
        recorded: list[list[str]] = []

        def run(argv: list[str]) -> SimpleNamespace:
            recorded.append(list(argv))
            if "status" in argv:
                return SimpleNamespace(
                    returncode=0,
                    stdout='{"info":{"status":"pending-upgrade"}}',
                    stderr="",
                )
            return SimpleNamespace(returncode=0, stdout="", stderr="")

        _recover_interrupted_release(
            {"kubeconfig": "/tmp/kubeconfig"},
            "helm",
            run,
        )
        joined = [" ".join(argv) for argv in recorded]
        self.assertTrue(any("rollback" in item for item in joined))
        self.assertFalse(any("uninstall" in item for item in joined))

    def test_missing_release_is_left_for_install(self) -> None:
        recorded: list[list[str]] = []

        def run(argv: list[str]) -> SimpleNamespace:
            recorded.append(list(argv))
            return SimpleNamespace(
                returncode=1,
                stdout="",
                stderr="Error: release: not found",
            )

        _recover_interrupted_release(
            {"kubeconfig": "/tmp/kubeconfig"},
            "helm",
            run,
        )
        self.assertEqual(len(recorded), 1)
        self.assertIn("status", recorded[0])


class MonitoringIsolationTests(unittest.TestCase):
    def test_disposable_teardown_only_deletes_smoke_namespaces(self) -> None:
        recorded: list[list[str]] = []

        def run(argv: list[str]) -> SimpleNamespace:
            recorded.append(list(argv))
            return SimpleNamespace(returncode=0, stdout="", stderr="")

        with patch(
            "k3d.disposable.require_tool_versions",
            return_value={"kubectl": "kubectl", "docker": "docker", "k3d": "k3d"},
        ):
            teardown(
                {"kubeconfig": "/tmp/missing-kubeconfig", "image_tag": ""},
                environ={},
                run=run,
            )
        deleted = [
            argv[argv.index("namespace") + 1]
            for argv in recorded
            if "delete" in argv and "namespace" in argv
        ]
        self.assertEqual(
            deleted,
            [DISPOSABLE_CLIENT_NAMESPACE, DISPOSABLE_NAMESPACE],
        )
        self.assertNotIn("monitoring", deleted)

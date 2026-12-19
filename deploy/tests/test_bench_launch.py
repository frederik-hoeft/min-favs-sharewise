"""Daemon-free launch decisions for the modulith benchmark (P91A-T01, P91A-T04)."""

import importlib.util
from pathlib import Path
import tempfile
import unittest


MODULE = Path(__file__).resolve().parents[1] / "bench" / "launch.py"
SPEC = importlib.util.spec_from_file_location("bench_launch", MODULE)
launch = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(launch)


class ResolveProjectTests(unittest.TestCase):
    def test_default_project_is_the_bench_prefix(self):
        self.assertEqual(launch.resolve_project(None), "sharewise-local-bench")
        self.assertEqual(launch.resolve_project(""), "sharewise-local-bench")
        self.assertEqual(launch.resolve_project("sharewise-local-bench2"), "sharewise-local-bench2")

    def test_rejects_smoke_local_and_unrelated_names_before_any_cli(self):
        for name in (
            "sharewise-local-smoke",
            "sharewise-local-smoke2",
            "sharewise-local",
            "sharewise-local-other",
            "sharewise",
            "sharewise-local-bench;rm",
        ):
            with self.subTest(name=name):
                with self.assertRaises(launch.LaunchError):
                    launch.resolve_project(name)


class ResolvePathsTests(unittest.TestCase):
    def test_other_checkout_supplies_compose_files_and_harness_keeps_the_report(self):
        with tempfile.TemporaryDirectory() as harness_name, tempfile.TemporaryDirectory() as sut_name:
            harness = Path(harness_name)
            sut = Path(sut_name)
            paths = launch.resolve_paths(harness, sut)
            self.assertEqual(paths["compose_dir"], sut.resolve() / "deploy")
            self.assertEqual(paths["report_dir"], harness.resolve() / "deploy" / ".local" / "bench")
            self.assertEqual(paths["sut"], sut.resolve())
            self.assertEqual(paths["harness"], harness.resolve())

    def test_default_system_under_test_is_the_harness_checkout(self):
        with tempfile.TemporaryDirectory() as harness_name:
            harness = Path(harness_name)
            paths = launch.resolve_paths(harness)
            self.assertEqual(paths["compose_dir"], harness.resolve() / "deploy")
            self.assertEqual(paths["report_dir"], harness.resolve() / "deploy" / ".local" / "bench")


class ClientAttachmentTests(unittest.TestCase):
    def test_client_joins_only_the_project_edge_network(self):
        attachment = launch.client_attachment("sharewise-local-bench")
        self.assertEqual(attachment["network_labels"]["com.docker.compose.network"], "edge")
        self.assertEqual(
            attachment["network_labels"]["com.docker.compose.project"],
            "sharewise-local-bench",
        )
        self.assertEqual(attachment["forbidden_services"], ["backend", "frontend", "postgres"])
        self.assertEqual(attachment["forbidden_networks"], ["data"])
        self.assertEqual(attachment["teardown_project"], "sharewise-local-bench")
        self.assertFalse(attachment["invoke_sut_cleanup"])

    def test_attachment_rejects_a_non_bench_project(self):
        with self.assertRaises(launch.LaunchError):
            launch.client_attachment("sharewise-local-smoke")


class PlanCliTests(unittest.TestCase):
    def test_plan_reads_project_override_and_serializes_paths(self):
        with tempfile.TemporaryDirectory() as harness_name, tempfile.TemporaryDirectory() as sut_name:
            harness = Path(harness_name)
            sut = Path(sut_name)
            document = launch.plan(
                harness=harness,
                sut=sut,
                environ={"SHAREWISE_COMPOSE_BENCH_PROJECT": "sharewise-local-bench-ci"},
            )
            self.assertEqual(document["project"], "sharewise-local-bench-ci")
            self.assertEqual(document["scenario"], "hot-spread")
            self.assertEqual(document["report_file"], "hot-spread.result.json")
            self.assertGreater(int(document["client_timeout_seconds"]), 0)
            self.assertEqual(document["compose_dir"], str(sut.resolve() / "deploy"))
            self.assertEqual(document["report_dir"], str(harness.resolve() / "deploy" / ".local" / "bench"))
            self.assertEqual(document["teardown_project"], "sharewise-local-bench-ci")
            self.assertFalse(document["invoke_sut_cleanup"])

    def test_cli_rejects_a_bad_project_without_printing_a_plan(self):
        import io
        import os
        from unittest.mock import patch
        with tempfile.TemporaryDirectory() as harness_name:
            stdout = io.StringIO()
            stderr = io.StringIO()
            with patch.dict(os.environ, {"SHAREWISE_COMPOSE_BENCH_PROJECT": "sharewise-local-smoke"}):
                with patch("sys.stdout", stdout), patch("sys.stderr", stderr):
                    status = launch.main(["--harness", harness_name])
            self.assertEqual(status, 2)
            self.assertEqual(stdout.getvalue(), "")
            self.assertIn("sharewise-local-smoke", stderr.getvalue())

    def test_unknown_scenario_is_rejected_before_a_plan_is_printed(self):
        import io
        from unittest.mock import patch
        with tempfile.TemporaryDirectory() as harness_name:
            stdout = io.StringIO()
            stderr = io.StringIO()
            with patch("sys.stdout", stdout), patch("sys.stderr", stderr):
                status = launch.main(["--harness", harness_name, "--scenario", "not-a-scenario"])
            self.assertEqual(status, 2)
            self.assertEqual(stdout.getvalue(), "")
            self.assertIn("not-a-scenario", stderr.getvalue())

    def test_compose_identity_reads_project_and_host(self):
        project, host = launch.compose_identity({
            "name": "sharewise-local",
            "services": {
                "frontend": {"environment": {"SHAREWISE_PUBLIC_HOST": "localhost"}},
            },
        })
        self.assertEqual(project, "sharewise-local")
        self.assertEqual(host, "localhost")
        quoted, from_list = launch.compose_identity({
            "name": "sharewise-local",
            "services": {
                "frontend": {"environment": ["SHAREWISE_PUBLIC_HOST=bench.example"]},
            },
        })
        self.assertEqual(from_list, "bench.example")

    def test_compose_volume_names_use_the_resolved_name(self):
        names = launch.compose_volume_names({
            "volumes": {
                "postgres_data": {"name": "sharewise-local-bench_postgres_data"},
                "tls_certs": {"name": "sharewise-local-bench_tls_certs"},
            },
        })
        self.assertEqual(
            names,
            ["sharewise-local-bench_postgres_data", "sharewise-local-bench_tls_certs"],
        )
        with self.assertRaises(launch.LaunchError):
            launch.compose_volume_names({})
        with self.assertRaises(launch.LaunchError):
            launch.compose_volume_names({"volumes": {}})

    def test_plan_resolves_a_catalog_scenario(self):
        with tempfile.TemporaryDirectory() as harness_name:
            document = launch.plan(
                harness=Path(harness_name),
                scenario="independent",
                environ={},
            )
            self.assertEqual(document["scenario"], "independent")
            self.assertEqual(document["report_file"], "independent.result.json")

    def test_list_scenarios_prints_catalog_order(self):
        import io
        from unittest.mock import patch
        stdout = io.StringIO()
        with patch("sys.stdout", stdout):
            status = launch.main(["--list-scenarios"])
        self.assertEqual(status, 0)
        self.assertEqual(
            stdout.getvalue().splitlines(),
            [
                "hot-spread",
                "independent",
                "multi-hot",
                "read-heavy",
                "write-heavy",
                "large-group",
                "many-small",
            ],
        )

    def test_plan_rejects_a_seed_below_the_scenario_minimum(self):
        with tempfile.TemporaryDirectory() as harness_name:
            with self.assertRaises(launch.LaunchError):
                launch.plan(
                    harness=Path(harness_name),
                    scenario="hot-spread",
                    environ={"SHAREWISE_BENCH_GROUPS": "1"},
                )

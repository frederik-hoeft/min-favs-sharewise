"""Daemon-free launch decisions for the modulith benchmark."""

import io
from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch
import importlib.util


MODULE = Path(__file__).resolve().parents[1] / "bench" / "launch.py"
SPEC = importlib.util.spec_from_file_location("bench_launch", MODULE)
launch = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(launch)


class ResolvePathsTests(unittest.TestCase):
    def test_reports_use_the_same_checkout(self):
        with tempfile.TemporaryDirectory() as harness_name:
            harness = Path(harness_name)
            paths = launch.resolve_paths(harness)
            self.assertEqual(paths["report_dir"], harness.resolve() / "deploy" / ".local" / "bench")
            self.assertEqual(paths["harness"], harness.resolve())
            self.assertNotIn("compose_dir", paths)
            self.assertNotIn("sut", paths)


class PlanCliTests(unittest.TestCase):
    def test_plan_serializes_report_paths_and_timeout(self):
        with tempfile.TemporaryDirectory() as harness_name:
            harness = Path(harness_name)
            document = launch.plan(harness=harness, environ={})
            self.assertEqual(document["scenario"], "hot-spread")
            self.assertEqual(document["report_file"], "hot-spread.result.json")
            self.assertGreater(int(document["client_timeout_seconds"]), 0)
            self.assertEqual(document["report_dir"], str(harness.resolve() / "deploy" / ".local" / "bench"))
            self.assertNotIn("project", document)
            self.assertNotIn("compose_dir", document)
            self.assertNotIn("sut", document)

    def test_unknown_scenario_is_rejected_before_a_plan_is_printed(self):
        with tempfile.TemporaryDirectory() as harness_name:
            stdout = io.StringIO()
            stderr = io.StringIO()
            with patch("sys.stdout", stdout), patch("sys.stderr", stderr):
                status = launch.main(["--harness", harness_name, "--scenario", "not-a-scenario"])
            self.assertEqual(status, 2)
            self.assertEqual(stdout.getvalue(), "")
            self.assertIn("not-a-scenario", stderr.getvalue())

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


if __name__ == "__main__":
    unittest.main()

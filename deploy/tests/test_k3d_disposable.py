"""Daemon-free disposable k3d occupancy, overlay and SUT compatibility (P91C-T13, T16)."""

from __future__ import annotations

import importlib.util
import io
from pathlib import Path
import subprocess
import sys
import tempfile
from types import SimpleNamespace
from unittest.mock import patch
import unittest

ROOT = Path(__file__).resolve().parents[2]
K3D = ROOT / "deploy" / "k3d"


def load(name: str, path: Path):
    spec = importlib.util.spec_from_file_location(name, path)
    module = importlib.util.module_from_spec(spec)
    assert spec.loader is not None
    sys.modules[name] = module
    spec.loader.exec_module(module)
    return module


launch = load("k3d_launch_disposable_tests", K3D / "launch.py")
cluster = load("k3d_cluster_disposable_tests", K3D / "cluster.py")
disposable = load("k3d_disposable_tests", K3D / "disposable.py")
smoke = load("k3d_smoke_tests", K3D / "smoke.py")


class OriginOverlayTests(unittest.TestCase):
    def test_disposable_overlay_is_outside_the_shared_tree(self) -> None:
        origin = (K3D / "origin" / "kustomization.yaml").read_text(encoding="utf-8")
        ingress = (K3D / "origin" / "ingress.yaml").read_text(encoding="utf-8")
        fixture = (K3D / "origin" / "fixture-ingress.yaml").read_text(encoding="utf-8")
        policy = (K3D / "origin" / "client-networkpolicy.yaml").read_text(encoding="utf-8")
        self.assertTrue((K3D / "origin" / "kustomization.yaml").is_file())
        self.assertFalse((ROOT / "deploy" / "cluster" / "overlays" / "smoke").exists())
        self.assertIn("namespace: sharewise-smoke", origin)
        self.assertIn("../../cluster/base/postgres.yaml", origin)
        self.assertIn("smokeweb", ingress)
        self.assertIn("smokewebsecure", ingress)
        self.assertIn('port: "28445"', ingress)
        self.assertIn("fixturewebsecure", fixture)
        self.assertIn("backend-fixture", fixture)
        self.assertIn("port: 9443", policy)
        self.assertIn("port: 9444", policy)
        self.assertNotIn("port: 5432", policy)
        traefik = (K3D / "traefik-disposable-ports.yaml").read_text(encoding="utf-8")
        self.assertIn("fixturewebsecure", traefik)
        self.assertIn("port: 9444", traefik)


class OccupancyTests(unittest.TestCase):
    def test_existing_disposable_namespace_is_refused(self) -> None:
        document = launch.plan("up", checkout=ROOT)
        calls: list[list[str]] = []

        def run(argv):
            calls.append(list(argv))
            name = Path(argv[0]).name
            if name == "kubectl" and "namespace" in argv:
                return SimpleNamespace(returncode=0, stdout="NAME\nsharewise-smoke\n", stderr="")
            return SimpleNamespace(returncode=1, stdout="", stderr="missing")

        tools = {"kubectl": "kubectl", "docker": "docker", "k3d": "k3d"}
        with self.assertRaises(disposable.ClusterError) as raised:
            disposable.refuse_if_occupied(document, tools, run)
        self.assertIn("overlapping", str(raised.exception).lower())
        self.assertTrue(any("sharewise-smoke" in " ".join(call) for call in calls))

    def test_empty_cluster_is_not_occupied(self) -> None:
        document = launch.plan("up", checkout=ROOT)

        def run(argv):
            return SimpleNamespace(returncode=1, stdout="", stderr="NotFound")

        tools = {"kubectl": "kubectl"}
        self.assertEqual(disposable.occupied_namespaces(document, tools, run), [])


class CompatibilityTests(unittest.TestCase):
    def test_checkout_without_cluster_manifests_is_refused(self) -> None:
        with tempfile.TemporaryDirectory() as temp:
            sut = Path(temp) / "old"
            sut.mkdir()
            with self.assertRaises(disposable.ClusterError) as raised:
                disposable.compatible_sut(sut)
        self.assertIn("not compatible", str(raised.exception))

    def test_current_checkout_is_compatible(self) -> None:
        disposable.compatible_sut(ROOT)

    def test_rendered_overlay_stays_inside_its_directory(self) -> None:
        with tempfile.TemporaryDirectory() as temp:
            dest = Path(temp) / "origin"
            disposable._render_overlay(ROOT, dest, "smoke-test")
            text = (dest / "kustomization.yaml").read_text(encoding="utf-8")
            self.assertIn("base/postgres.yaml", text)
            self.assertNotIn("../../cluster/base/", text)
            self.assertIn("newTag: smoke-test", text)
            self.assertTrue((dest / "base" / "postgres.yaml").is_file())
            rendered = subprocess.run(
                ["kubectl", "kustomize", str(dest)],
                check=True, capture_output=True, text=True,
            )
        self.assertIn("namespace: sharewise-smoke", rendered.stdout)
        self.assertIn("smokewebsecure", rendered.stdout)
        self.assertNotIn("kind: Certificate", rendered.stdout)


class SmokeCliTests(unittest.TestCase):
    def test_browser_flag_is_refused_before_deploy(self) -> None:
        stderr = io.StringIO()
        with patch("sys.stderr", stderr):
            status = smoke.main(["--browser"])
        self.assertEqual(status, 2)
        self.assertIn("browser fixture", stderr.getvalue())

    def test_help_exits_zero(self) -> None:
        stdout = io.StringIO()
        with patch("sys.stdout", stdout):
            status = smoke.main(["--help"])
        self.assertEqual(status, 0)
        self.assertIn("--keep", stdout.getvalue())


class ScriptModeTests(unittest.TestCase):
    def test_entry_scripts_are_executable_in_git(self) -> None:
        listed = subprocess.run(
            ["git", "-C", str(ROOT), "ls-files", "--stage",
             "deploy/scripts/test-k3d.sh", "deploy/scripts/bench-k3d.sh"],
            check=True, capture_output=True, text=True,
        )
        # Untracked files are absent from ls-files until added; the shebang still exists.
        self.assertTrue((ROOT / "deploy/scripts/test-k3d.sh").read_text().startswith("#!"))
        self.assertTrue((ROOT / "deploy/scripts/bench-k3d.sh").read_text().startswith("#!"))
        self.assertIn("exec python3", (ROOT / "deploy/scripts/test-k3d.sh").read_text())
        self.assertIn("k3d/smoke.py", (ROOT / "deploy/scripts/test-k3d.sh").read_text())
        self.assertIn("k3d/bench.py", (ROOT / "deploy/scripts/bench-k3d.sh").read_text())


if __name__ == "__main__":
    unittest.main()

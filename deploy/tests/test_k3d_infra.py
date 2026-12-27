"""Nested infrastructure checkout resolution (P91CP-T03)."""

from __future__ import annotations

from pathlib import Path
import shutil
import tempfile
from types import SimpleNamespace
import unittest

ROOT = Path(__file__).resolve().parents[2]
import sys

sys.path.insert(0, str(ROOT / "deploy" / "k3d"))
import cluster as k3d_cluster  # noqa: E402
import infra  # noqa: E402
import launch  # noqa: E402
import staging  # noqa: E402


class InfraCheckoutTests(unittest.TestCase):
    def test_missing_checkout_fails_closed(self) -> None:
        with tempfile.TemporaryDirectory() as temp:
            with self.assertRaises(launch.LaunchError) as raised:
                infra.resolve_infra_checkout(Path(temp), environ={})
            self.assertIn("Missing infrastructure checkout", str(raised.exception))
            self.assertIn(str(infra.DEFAULT_RELATIVE), str(raised.exception))
            self.assertNotIn("sharewise-infra", str(raised.exception))

    def test_default_checkout_uses_the_repository_name(self) -> None:
        self.assertEqual(infra.DEFAULT_CHECKOUT_NAME, "infrastructure")
        self.assertEqual(
            infra.DEFAULT_RELATIVE,
            Path("deploy") / ".infra" / "infrastructure",
        )

    def test_named_subdirectory_checkout_is_used(self) -> None:
        with tempfile.TemporaryDirectory() as temp:
            app = Path(temp) / "app"
            checkout = infra.default_checkout(app)
            base = checkout / "cluster" / "base"
            base.mkdir(parents=True)
            (base / "kustomization.yaml").write_text("kind: Kustomization\n", encoding="utf-8")
            found = infra.resolve_infra_checkout(app, environ={})
            self.assertEqual(found, checkout.resolve())

    def test_legacy_subdirectory_checkout_is_still_found(self) -> None:
        with tempfile.TemporaryDirectory() as temp:
            app = Path(temp) / "app"
            legacy = app / "deploy" / ".infra" / "sharewise-infra"
            base = legacy / "cluster" / "base"
            base.mkdir(parents=True)
            (base / "kustomization.yaml").write_text("kind: Kustomization\n", encoding="utf-8")
            found = infra.resolve_infra_checkout(app, environ={})
            self.assertEqual(found, legacy.resolve())

    def test_explicit_override_is_used(self) -> None:
        with tempfile.TemporaryDirectory() as temp:
            app = Path(temp) / "app"
            other = Path(temp) / "other"
            (other / "cluster" / "base").mkdir(parents=True)
            (other / "cluster" / "base" / "kustomization.yaml").write_text(
                "kind: Kustomization\n", encoding="utf-8"
            )
            found = infra.resolve_infra_checkout(
                app, environ={infra.INFRA_ENV: str(other)},
            )
            self.assertEqual(found, other.resolve())

    def test_invalid_override_fails_closed(self) -> None:
        with tempfile.TemporaryDirectory() as temp:
            app = Path(temp) / "app"
            missing = Path(temp) / "missing"
            with self.assertRaises(launch.LaunchError) as raised:
                infra.resolve_infra_checkout(
                    app, environ={infra.INFRA_ENV: str(missing)},
                )
            self.assertIn(infra.INFRA_ENV, str(raised.exception))

    def test_image_contexts_do_not_include_the_infra_checkout(self) -> None:
        text = (ROOT / "deploy" / "k3d" / "images.txt").read_text(encoding="utf-8")
        self.assertNotIn(".infra", text)
        self.assertNotIn("deploy/cluster", text)

    def test_devcontainer_build_excludes_runtime_trees(self) -> None:
        text = (ROOT / ".dockerignore").read_text(encoding="utf-8")
        self.assertIn("deploy/.infra/", text)
        self.assertIn("deploy/.k3d/", text)

    def test_developer_up_plan_does_not_require_infra(self) -> None:
        with tempfile.TemporaryDirectory() as temp:
            app = Path(temp) / "app"
            k3d = app / "deploy" / "k3d"
            k3d.mkdir(parents=True)
            shutil.copy(ROOT / "deploy" / "k3d" / "versions.env", k3d / "versions.env")
            shutil.copy(ROOT / "deploy" / "k3d" / "images.txt", k3d / "images.txt")
            document = launch.plan("up", checkout=app)
        self.assertEqual(document["command"], "up")

    def test_developer_up_fails_closed_without_infra_before_mutation(self) -> None:
        with tempfile.TemporaryDirectory() as temp:
            app = Path(temp) / "app"
            k3d = app / "deploy" / "k3d"
            k3d.mkdir(parents=True)
            shutil.copy(ROOT / "deploy" / "k3d" / "versions.env", k3d / "versions.env")
            shutil.copy(ROOT / "deploy" / "k3d" / "images.txt", k3d / "images.txt")
            document = launch.plan("up", checkout=app)
            calls: list[list[str]] = []

            def run(argv: list[str]) -> SimpleNamespace:
                calls.append(list(argv))
                return SimpleNamespace(returncode=0, stdout="", stderr="")

            with self.assertRaises(launch.LaunchError) as raised:
                k3d_cluster._up(
                    document,
                    {"docker": "docker", "k3d": "k3d", "kubectl": "kubectl"},
                    run,
                    Path(temp) / "docker.sock",
                )
            self.assertIn("Missing infrastructure checkout", str(raised.exception))
            self.assertEqual(calls, [])

    def test_identity_refuses_a_marker_inside_the_application_repo(self) -> None:
        with tempfile.TemporaryDirectory(dir=ROOT / "deploy" / "tests") as temp:
            root = Path(temp)
            base = root / "cluster" / "base"
            base.mkdir(parents=True)
            (base / "kustomization.yaml").write_text("kind: Kustomization\n", encoding="utf-8")
            with self.assertRaises(launch.LaunchError) as raised:
                infra.infra_identity(root)
            self.assertIn("not an infrastructure git worktree", str(raised.exception))

    def test_developer_status_plan_does_not_require_infra(self) -> None:
        with tempfile.TemporaryDirectory() as temp:
            app = Path(temp) / "app"
            k3d = app / "deploy" / "k3d"
            k3d.mkdir(parents=True)
            shutil.copy(ROOT / "deploy" / "k3d" / "versions.env", k3d / "versions.env")
            document = launch.plan("status", checkout=app)
        self.assertEqual(document["command"], "status")

    def test_flux_git_secret_uses_from_file(self) -> None:
        source = (ROOT / "deploy" / "k3d" / "flux.py").read_text(encoding="utf-8")
        self.assertIn("--from-file", source)
        self.assertNotIn("--from-literal", source)
        self.assertIn('extra_args=("--server-side",)', source)
        self.assertIn("apply flux-git", source)
        self.assertIn("apply sops-age", source)
        self.assertIn("FLUX_INSTALL_URL", source)
        self.assertIn("https://github.com/fluxcd/flux2/releases/download/", source)

    def test_staging_destroy_does_not_require_infra(self) -> None:
        with tempfile.TemporaryDirectory() as temp:
            app = Path(temp) / "app"
            k3d = app / "deploy" / "k3d"
            k3d.mkdir(parents=True)
            shutil.copy(ROOT / "deploy" / "k3d" / "versions.env", k3d / "versions.env")
            document = staging.plan(
                "destroy",
                checkout=app,
                confirm=True,
                versions_file=k3d / "versions.env",
            )
        self.assertEqual(document["command"], "destroy")
        self.assertEqual(document["overlay"], "")

    def test_ambiguous_checkouts_fail_closed(self) -> None:
        with tempfile.TemporaryDirectory() as temp:
            app = Path(temp) / "app"
            nested = app / "deploy" / ".infra"
            siblings = (
                nested / infra.DEFAULT_CHECKOUT_NAME,
                nested / "sharewise-infra",
            )
            for path in siblings:
                base = path / "cluster" / "base"
                base.mkdir(parents=True)
                (base / "kustomization.yaml").write_text("kind: Kustomization\n", encoding="utf-8")
            with self.assertRaises(launch.LaunchError) as raised:
                infra.resolve_infra_checkout(app, environ={})
            self.assertIn("Multiple infrastructure checkouts", str(raised.exception))


if __name__ == "__main__":
    unittest.main()

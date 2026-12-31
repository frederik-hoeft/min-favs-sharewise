"""Nested infrastructure checkout resolution (P91CP-T03)."""

from __future__ import annotations

from pathlib import Path
import shutil
import tempfile
from types import SimpleNamespace
from unittest.mock import patch
import unittest

ROOT = Path(__file__).resolve().parents[2]
import sys

sys.path.insert(0, str(ROOT / "deploy" / "k3d"))
import cluster as k3d_cluster  # noqa: E402
import infra  # noqa: E402
import launch  # noqa: E402
import staging  # noqa: E402


def write_marker(path: Path) -> Path:
    base = path / "cluster" / "base"
    base.mkdir(parents=True)
    (base / "kustomization.yaml").write_text("kind: Kustomization\n", encoding="utf-8")
    return path.resolve()


class InfraCheckoutTests(unittest.TestCase):
    def test_unset_and_empty_env_fail_closed(self) -> None:
        with tempfile.TemporaryDirectory() as temp:
            app = Path(temp) / "app"
            write_marker(app / "deploy" / ".infra" / "infrastructure")
            with self.assertRaises(launch.LaunchError) as raised:
                infra.resolve_infra_checkout(app, environ={})
            self.assertIn(infra.INFRA_ENV, str(raised.exception))
            self.assertIn("unset", str(raised.exception))
            with self.assertRaises(launch.LaunchError) as raised_empty:
                infra.resolve_infra_checkout(app, environ={infra.INFRA_ENV: "  "})
            self.assertIn("unset", str(raised_empty.exception))

    def test_devcontainer_compose_sets_the_explicit_checkout(self) -> None:
        compose = (ROOT / ".devcontainer" / "docker-compose.yml").read_text(encoding="utf-8")
        self.assertIn(
            f"{infra.INFRA_ENV}: {infra.DEVCONTAINER_CHECKOUT}",
            compose,
        )

    def test_explicit_valid_checkout_is_used(self) -> None:
        with tempfile.TemporaryDirectory() as temp:
            app = Path(temp) / "app"
            checkout = write_marker(Path(temp) / "infra")
            found = infra.resolve_infra_checkout(
                app, environ={infra.INFRA_ENV: str(checkout)},
            )
            self.assertEqual(found, checkout)

    def test_legacy_path_is_used_only_when_named_explicitly(self) -> None:
        with tempfile.TemporaryDirectory() as temp:
            app = Path(temp) / "app"
            legacy = write_marker(app / "deploy" / ".infra" / "sharewise-infra")
            found = infra.resolve_infra_checkout(
                app, environ={infra.INFRA_ENV: str(legacy)},
            )
            self.assertEqual(found, legacy)

    def test_unrelated_sibling_cannot_affect_selection(self) -> None:
        with tempfile.TemporaryDirectory() as temp:
            app = Path(temp) / "app"
            nested = app / "deploy" / ".infra"
            chosen = write_marker(nested / "infrastructure")
            write_marker(nested / "backup-old-non-git")
            found = infra.resolve_infra_checkout(
                app, environ={infra.INFRA_ENV: str(chosen)},
            )
            self.assertEqual(found, chosen)
            with self.assertRaises(launch.LaunchError):
                infra.resolve_infra_checkout(app, environ={})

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

            with patch.dict("os.environ", {infra.INFRA_ENV: ""}, clear=False):
                with self.assertRaises(launch.LaunchError) as raised:
                    k3d_cluster._up(
                        document,
                        {"docker": "docker", "k3d": "k3d", "kubectl": "kubectl"},
                        run,
                        Path(temp) / "docker.sock",
                        {infra.INFRA_ENV: ""},
                    )
            self.assertIn(infra.INFRA_ENV, str(raised.exception))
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

    def test_directory_without_marker_fails_closed(self) -> None:
        with tempfile.TemporaryDirectory() as temp:
            app = Path(temp) / "app"
            empty = Path(temp) / "empty"
            empty.mkdir()
            with self.assertRaises(launch.LaunchError) as raised:
                infra.resolve_infra_checkout(
                    app, environ={infra.INFRA_ENV: str(empty)},
                )
            self.assertIn("missing", str(raised.exception))

    def test_missing_directory_fails_closed(self) -> None:
        with tempfile.TemporaryDirectory() as temp:
            app = Path(temp) / "app"
            missing = Path(temp) / "missing"
            with self.assertRaises(launch.LaunchError) as raised:
                infra.resolve_infra_checkout(
                    app, environ={infra.INFRA_ENV: str(missing)},
                )
            self.assertIn("does not exist", str(raised.exception))


if __name__ == "__main__":
    unittest.main()

"""PostgreSQL monitor role provisioning for local and disposable k3d."""

from __future__ import annotations

import importlib.util
import os
from pathlib import Path
import shutil
import subprocess
import sys
import tempfile
import time
from types import SimpleNamespace
from unittest.mock import patch
import unittest

ROOT = Path(__file__).resolve().parents[2]
APPSTATE_MODULE = ROOT / "deploy" / "k3d" / "appstate.py"
SPEC = importlib.util.spec_from_file_location("k3d_appstate_monitor", APPSTATE_MODULE)
appstate = importlib.util.module_from_spec(SPEC)
assert SPEC.loader is not None
sys.modules["k3d_appstate_monitor"] = appstate
sys.path.insert(0, str(ROOT / "deploy" / "k3d"))
SPEC.loader.exec_module(appstate)
import infra  # noqa: E402

LAUNCH_MODULE = ROOT / "deploy" / "k3d" / "launch.py"
LAUNCH_SPEC = importlib.util.spec_from_file_location("k3d_launch_monitor", LAUNCH_MODULE)
launch = importlib.util.module_from_spec(LAUNCH_SPEC)
assert LAUNCH_SPEC.loader is not None
sys.modules["k3d_launch_monitor"] = launch
LAUNCH_SPEC.loader.exec_module(launch)


def _write_password(directory: Path, value: str) -> Path:
    secrets = directory / "secrets"
    secrets.mkdir(parents=True)
    path = secrets / appstate.MONITOR_PASSWORD_NAME
    path.write_bytes(value.encode("ascii"))
    return path


class MonitorRoleSqlTests(unittest.TestCase):
    def test_launcher_applies_the_infra_init_script(self) -> None:
        try:
            checkout = infra.resolve_infra_checkout(ROOT)
        except infra.LaunchError:
            self.skipTest("SHAREWISE_INFRA_CHECKOUT is unset or invalid")
        script = (
            checkout / "cluster" / "base" / "initdb" / "20-monitor-role.sh"
        ).read_text(encoding="utf-8")
        self.assertEqual(
            appstate.MONITOR_SCRIPT,
            Path("base") / "initdb" / "20-monitor-role.sh",
        )
        for snippet in (
            "CREATE ROLE sharewise_monitor LOGIN NOSUPERUSER NOCREATEDB NOCREATEROLE NOREPLICATION INHERIT",
            "GRANT pg_monitor TO sharewise_monitor",
            "GRANT CONNECT ON DATABASE",
            "ALTER ROLE sharewise_monitor PASSWORD",
            "--from-stdin",
        ):
            self.assertIn(snippet, script)


class MonitorSecretTests(unittest.TestCase):
    def test_creates_the_monitor_secret_from_the_password_file(self) -> None:
        document = launch.plan("up", checkout=ROOT)
        created: list[str] = []

        def run(argv):
            created.append(" ".join(argv))
            if "get" in argv:
                return SimpleNamespace(
                    returncode=1, stdout="", stderr='secret "sharewise-db-monitor" not found',
                )
            if "create" in argv and "sharewise-db-monitor" in argv:
                self.assertIn("--dry-run=client", argv)
                return SimpleNamespace(
                    returncode=0, stdout="apiVersion: v1\nkind: Secret\n", stderr="",
                )
            return SimpleNamespace(returncode=0, stdout="", stderr="")

        with tempfile.TemporaryDirectory() as dirname:
            assets = Path(dirname)
            _write_password(assets, "c" * 64)
            appstate.ensure_monitor_secret(
                document, {"kubectl": "kubectl"}, run, "sharewise", assets,
            )
        self.assertTrue(
            any("create secret generic sharewise-db-monitor" in item for item in created)
        )
        self.assertTrue(any("apply" in item and "-f" in item for item in created))
        self.assertTrue(any("password=" in item for item in created))
        self.assertFalse(any("c" * 64 in item for item in created))

    def test_reapplies_an_existing_monitor_secret_from_the_file(self) -> None:
        document = launch.plan("up", checkout=ROOT)
        created: list[str] = []

        def run(argv):
            created.append(" ".join(argv))
            if "create" in argv and "sharewise-db-monitor" in argv:
                return SimpleNamespace(
                    returncode=0, stdout="apiVersion: v1\nkind: Secret\n", stderr="",
                )
            return SimpleNamespace(returncode=0, stdout="sharewise-db-monitor", stderr="")

        with tempfile.TemporaryDirectory() as dirname:
            assets = Path(dirname)
            _write_password(assets, "c" * 64)
            appstate.ensure_monitor_secret(
                document, {"kubectl": "kubectl"}, run, "sharewise", assets,
            )
        self.assertTrue(any("sharewise-db-monitor" in item and "create" in item for item in created))
        self.assertTrue(any("apply" in item and "-f" in item for item in created))

    def test_invalid_monitor_password_does_not_fail_secret_ensure(self) -> None:
        document = launch.plan("up", checkout=ROOT)

        def run(argv):
            raise AssertionError(f"kubectl should not run for an invalid monitor password: {argv}")

        with tempfile.TemporaryDirectory() as dirname:
            assets = Path(dirname)
            _write_password(assets, "not-hex")
            appstate.ensure_monitor_secret(
                document, {"kubectl": "kubectl"}, run, "sharewise", assets,
            )

    def test_apply_copies_the_init_script_and_keeps_the_password_off_argv(self) -> None:
        try:
            infra.resolve_infra_checkout(ROOT)
        except infra.LaunchError:
            self.skipTest("SHAREWISE_INFRA_CHECKOUT is unset or invalid")
        document = launch.plan("up", checkout=ROOT)
        calls: list[tuple[list[str], str]] = []
        runs: list[list[str]] = []

        def pipe(argv: list[str], body: str):
            calls.append((argv, body))
            return SimpleNamespace(returncode=0, stdout="", stderr="")

        def run(argv):
            runs.append(list(argv))
            return SimpleNamespace(returncode=0, stdout="", stderr="")

        with tempfile.TemporaryDirectory() as dirname:
            assets = Path(dirname)
            password = "d" * 64
            _write_password(assets, password)
            appstate.apply_monitor_role(
                document, {"kubectl": "kubectl"}, run, "sharewise", assets, pipe=pipe,
            )
        self.assertEqual(len(calls), 2)
        self.assertTrue(any("rollout" in argv and "restart" in argv for argv in runs))
        self.assertTrue(
            any("deployment/postgres-exporter" in argv for argv in runs)
        )
        install_argv, install_body = calls[0]
        apply_argv, apply_body = calls[1]
        self.assertIn("tee", install_argv)
        self.assertIn("/tmp/20-monitor-role.sh", install_argv)
        self.assertIn("CREATE ROLE sharewise_monitor", install_body)
        self.assertNotIn(password, install_body)
        self.assertIn("--from-stdin", apply_argv)
        self.assertEqual(apply_body, password)
        self.assertNotIn(password, " ".join(str(part) for part in apply_argv))

    def test_apply_failure_does_not_raise(self) -> None:
        try:
            infra.resolve_infra_checkout(ROOT)
        except infra.LaunchError:
            self.skipTest("SHAREWISE_INFRA_CHECKOUT is unset or invalid")
        document = launch.plan("up", checkout=ROOT)

        def pipe(argv: list[str], body: str):
            return SimpleNamespace(returncode=1, stdout="", stderr="psql failed")

        with tempfile.TemporaryDirectory() as dirname:
            assets = Path(dirname)
            _write_password(assets, "d" * 64)
            appstate.apply_monitor_role(
                document, {"kubectl": "kubectl"}, lambda argv: SimpleNamespace(returncode=0, stdout="", stderr=""), "sharewise", assets, pipe=pipe,
            )


@unittest.skipUnless(shutil.which("docker"), "docker is required for a live PostgreSQL check")
class MonitorRolePostgresTests(unittest.TestCase):
    def test_monitor_login_cannot_write_or_read_business_rows(self) -> None:
        try:
            checkout = infra.resolve_infra_checkout(ROOT)
        except infra.LaunchError:
            self.skipTest("SHAREWISE_INFRA_CHECKOUT is unset or invalid")
        script = checkout / "cluster" / "base" / "initdb" / "20-monitor-role.sh"
        image = (
            "postgres:18-trixie@"
            "sha256:5bf055c7e002b432aea71501b03b09c53097f68e4456a87529efb48637fae579"
        )
        name = "sharewise-monitor-role-test"
        subprocess.run(["docker", "rm", "-f", name], check=False, capture_output=True)
        start = subprocess.run(
            [
                "docker", "run", "-d", "--name", name,
                "-e", "POSTGRES_PASSWORD=postgres",
                "-e", "POSTGRES_DB=sharewise",
                image,
            ],
            check=False, capture_output=True, text=True,
        )
        if start.returncode != 0:
            self.skipTest(start.stderr.strip() or "could not start postgres")
        try:
            ready = subprocess.CompletedProcess(["psql"], 1, "", "postgres did not start")
            for _ in range(60):
                ready = subprocess.run(
                    [
                        "docker", "exec", name, "psql", "-U", "postgres", "-d", "sharewise",
                        "-c", "SELECT 1",
                    ],
                    capture_output=True, text=True, check=False,
                )
                if ready.returncode == 0:
                    break
                time.sleep(0.5)
            else:
                self.fail(ready.stderr or "postgres did not become ready")
            copy = subprocess.run(
                ["docker", "cp", str(script), f"{name}:/tmp/20-monitor-role.sh"],
                check=False, capture_output=True, text=True,
            )
            self.assertEqual(copy.returncode, 0, copy.stderr)
            password = "e" * 64
            first = subprocess.run(
                [
                    "docker", "exec", "-e", "POSTGRES_USER=postgres", "-e", "POSTGRES_DB=sharewise",
                    "-i", name, "sh", "/tmp/20-monitor-role.sh", "--from-stdin",
                ],
                input=password, capture_output=True, text=True, check=False,
            )
            self.assertEqual(first.returncode, 0, first.stderr)
            self.assertNotIn(password, first.stdout)
            self.assertNotIn(password, first.stderr)
            second = subprocess.run(
                [
                    "docker", "exec", "-e", "POSTGRES_USER=postgres", "-e", "POSTGRES_DB=sharewise",
                    "-i", name, "sh", "/tmp/20-monitor-role.sh", "--from-stdin",
                ],
                input=password, capture_output=True, text=True, check=False,
            )
            self.assertEqual(second.returncode, 0, second.stderr)
            setup = subprocess.run(
                [
                    "docker", "exec", name, "psql", "-X", "-q", "-v", "ON_ERROR_STOP=1",
                    "-U", "postgres", "-d", "sharewise", "-c",
                    "CREATE TABLE ledger(id int); INSERT INTO ledger VALUES (1);",
                ],
                capture_output=True, text=True, check=False,
            )
            self.assertEqual(setup.returncode, 0, setup.stderr)
            denied = subprocess.run(
                [
                    "docker", "exec", "-e", f"PGPASSWORD={password}", name,
                    "psql", "-X", "-q", "-v", "ON_ERROR_STOP=1",
                    "-U", "sharewise_monitor", "-d", "sharewise", "-c",
                    "SELECT * FROM ledger; INSERT INTO ledger VALUES (2); CREATE TABLE x(id int);",
                ],
                capture_output=True, text=True, check=False,
            )
            self.assertNotEqual(denied.returncode, 0)
            self.assertNotIn(password, denied.stderr)
            stats = subprocess.run(
                [
                    "docker", "exec", "-e", f"PGPASSWORD={password}", name,
                    "psql", "-X", "-q", "-v", "ON_ERROR_STOP=1",
                    "-U", "sharewise_monitor", "-d", "sharewise", "-tAc",
                    "SELECT COUNT(*) FROM pg_stat_database WHERE datname = 'sharewise';",
                ],
                capture_output=True, text=True, check=False,
            )
            self.assertEqual(stats.returncode, 0, stats.stderr)
            self.assertEqual(stats.stdout.strip(), "1")
        finally:
            subprocess.run(["docker", "rm", "-f", name], check=False, capture_output=True)


if __name__ == "__main__":
    unittest.main()

"""PostgreSQL monitor role provisioning for local and disposable k3d."""

from __future__ import annotations

import importlib.util
import os
from pathlib import Path
import shutil
import subprocess
import sys
import tempfile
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
    def test_sql_is_idempotent_and_interpolates_a_validated_password(self) -> None:
        password = "a" * 64
        sql = appstate.monitor_role_sql(password)
        self.assertIn("CREATE ROLE sharewise_monitor", sql)
        self.assertIn("GRANT pg_monitor TO sharewise_monitor", sql)
        self.assertIn('GRANT CONNECT ON DATABASE "sharewise"', sql)
        self.assertIn(f"PASSWORD '{password}'", sql)
        self.assertIn("NOSUPERUSER", sql)
        self.assertNotIn("pg_read_all_data", sql)
        with self.assertRaises(appstate.ClusterError):
            appstate.monitor_role_sql("password")
        with self.assertRaises(appstate.ClusterError):
            appstate.monitor_role_sql(password, database="sharewise; DROP ROLE x")

    def test_sql_matches_the_initdb_script(self) -> None:
        checkout = infra.resolve_infra_checkout(ROOT)
        script = (
            checkout / "cluster" / "base" / "initdb" / "20-monitor-role.sh"
        ).read_text(encoding="utf-8")
        sql = appstate.monitor_role_sql("b" * 64)
        for snippet in (
            "CREATE ROLE sharewise_monitor LOGIN NOSUPERUSER NOCREATEDB NOCREATEROLE NOREPLICATION INHERIT",
            "GRANT pg_monitor TO sharewise_monitor",
            "GRANT CONNECT ON DATABASE",
            "ALTER ROLE sharewise_monitor PASSWORD",
        ):
            self.assertIn(snippet, script)
            self.assertIn(snippet, sql)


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
        self.assertTrue(any("password=" in item for item in created))
        self.assertFalse(any("c" * 64 in item for item in created))

    def test_skips_when_the_monitor_secret_already_exists(self) -> None:
        document = launch.plan("up", checkout=ROOT)
        created: list[str] = []

        def run(argv):
            created.append(" ".join(argv))
            return SimpleNamespace(returncode=0, stdout="sharewise-db-monitor", stderr="")

        with tempfile.TemporaryDirectory() as dirname:
            assets = Path(dirname)
            _write_password(assets, "c" * 64)
            appstate.ensure_monitor_secret(
                document, {"kubectl": "kubectl"}, run, "sharewise", assets,
            )
        self.assertFalse(any("create secret" in item for item in created))

    def test_apply_pipes_sql_and_keeps_the_password_off_argv(self) -> None:
        document = launch.plan("up", checkout=ROOT)
        captured: dict[str, object] = {}

        def pipe(argv: list[str], body: str):
            captured["argv"] = argv
            captured["body"] = body
            return SimpleNamespace(returncode=0, stdout="", stderr="")

        with tempfile.TemporaryDirectory() as dirname:
            assets = Path(dirname)
            password = "d" * 64
            _write_password(assets, password)
            appstate.apply_monitor_role(
                document, {"kubectl": "kubectl"}, lambda argv: None, "sharewise", assets, pipe=pipe,
            )
        argv = captured["argv"]
        body = captured["body"]
        assert isinstance(argv, list)
        assert isinstance(body, str)
        self.assertIn("exec", argv)
        self.assertIn("-i", argv)
        self.assertIn("psql", argv)
        self.assertNotIn(password, " ".join(str(part) for part in argv))
        self.assertIn(password, body)
        self.assertIn("GRANT pg_monitor TO sharewise_monitor", body)


@unittest.skipUnless(shutil.which("docker"), "docker is required for a live PostgreSQL check")
class MonitorRolePostgresTests(unittest.TestCase):
    def test_monitor_login_cannot_write_or_read_business_rows(self) -> None:
        checkout = infra.resolve_infra_checkout(ROOT)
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

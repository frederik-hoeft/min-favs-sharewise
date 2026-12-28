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
import unittest
from unittest.mock import patch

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
            applied = appstate.ensure_monitor_secret(
                document, {"kubectl": "kubectl"}, run, "sharewise", assets,
            )
        self.assertFalse(applied)

    def test_apply_skips_when_the_monitor_secret_was_not_applied(self) -> None:
        document = launch.plan("up", checkout=ROOT)
        document["monitor_secret_applied"] = False

        def pipe(argv: list[str], body: str):
            raise AssertionError("role SQL must not run when the Secret was not applied")

        with tempfile.TemporaryDirectory() as dirname:
            assets = Path(dirname)
            _write_password(assets, "d" * 64)
            appstate.apply_monitor_role(
                document, {"kubectl": "kubectl"}, lambda argv: None, "sharewise", assets, pipe=pipe,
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

    def test_apply_skips_when_the_password_file_is_unreadable(self) -> None:
        document = launch.plan("up", checkout=ROOT)

        def pipe(argv: list[str], body: str):
            raise AssertionError("role SQL must not run when the password file is unreadable")

        with tempfile.TemporaryDirectory() as dirname:
            assets = Path(dirname)
            password_file = _write_password(assets, "d" * 64)
            self.assertTrue(password_file.is_file())
            original = appstate.Path.read_bytes

            def read_bytes(self: Path) -> bytes:
                if self.resolve() == password_file.resolve():
                    raise PermissionError("Permission denied")
                return original(self)

            with patch.object(appstate.Path, "read_bytes", read_bytes):
                appstate.apply_monitor_role(
                    document,
                    {"kubectl": "kubectl"},
                    lambda argv: None,
                    "sharewise",
                    assets,
                    pipe=pipe,
                )

    def test_exporter_restart_oserror_does_not_raise(self) -> None:
        try:
            infra.resolve_infra_checkout(ROOT)
        except infra.LaunchError:
            self.skipTest("SHAREWISE_INFRA_CHECKOUT is unset or invalid")
        document = launch.plan("up", checkout=ROOT)

        def pipe(argv: list[str], body: str):
            return SimpleNamespace(returncode=0, stdout="", stderr="")

        def run(argv):
            if "rollout" in argv:
                raise OSError("connection refused")
            return SimpleNamespace(returncode=0, stdout="", stderr="")

        with tempfile.TemporaryDirectory() as dirname:
            assets = Path(dirname)
            _write_password(assets, "d" * 64)
            appstate.apply_monitor_role(
                document, {"kubectl": "kubectl"}, run, "sharewise", assets, pipe=pipe,
            )

    def test_exporter_restart_timeout_does_not_raise(self) -> None:
        try:
            infra.resolve_infra_checkout(ROOT)
        except infra.LaunchError:
            self.skipTest("SHAREWISE_INFRA_CHECKOUT is unset or invalid")
        document = launch.plan("up", checkout=ROOT)

        def pipe(argv: list[str], body: str):
            return SimpleNamespace(returncode=0, stdout="", stderr="")

        def run(argv):
            if "rollout" in argv:
                raise subprocess.TimeoutExpired(cmd=argv, timeout=1)
            return SimpleNamespace(returncode=0, stdout="", stderr="")

        with tempfile.TemporaryDirectory() as dirname:
            assets = Path(dirname)
            _write_password(assets, "d" * 64)
            appstate.apply_monitor_role(
                document, {"kubectl": "kubectl"}, run, "sharewise", assets, pipe=pipe,
            )

    def test_exporter_restart_bounds_the_default_execute(self) -> None:
        try:
            infra.resolve_infra_checkout(ROOT)
        except infra.LaunchError:
            self.skipTest("SHAREWISE_INFRA_CHECKOUT is unset or invalid")
        document = launch.plan("up", checkout=ROOT)
        recorded: dict[str, object] = {}

        def pipe(argv: list[str], body: str):
            return SimpleNamespace(returncode=0, stdout="", stderr="")

        def fake_run(*args: object, **kwargs: object):
            recorded["timeout"] = kwargs.get("timeout")
            recorded["argv"] = list(args[0]) if args else kwargs.get("args")
            command = args[0] if args else ["kubectl"]
            raise subprocess.TimeoutExpired(cmd=command, timeout=kwargs.get("timeout") or 0)

        with tempfile.TemporaryDirectory() as dirname:
            assets = Path(dirname)
            _write_password(assets, "d" * 64)
            with patch.object(appstate.subprocess, "run", fake_run):
                appstate.apply_monitor_role(
                    document,
                    {"kubectl": "kubectl"},
                    appstate.execute,
                    "sharewise",
                    assets,
                    pipe=pipe,
                )
        self.assertEqual(recorded["timeout"], appstate.MONITOR_ROLE_TIMEOUT_SECONDS)
        argv = recorded["argv"]
        self.assertIsInstance(argv, list)
        self.assertIn("rollout", argv)
        self.assertIn("restart", argv)
        self.assertTrue(
            any(str(part).startswith("--request-timeout=") for part in argv)
        )

    def test_apply_timeout_does_not_raise(self) -> None:
        try:
            infra.resolve_infra_checkout(ROOT)
        except infra.LaunchError:
            self.skipTest("SHAREWISE_INFRA_CHECKOUT is unset or invalid")
        document = launch.plan("up", checkout=ROOT)

        def pipe(argv: list[str], body: str):
            raise subprocess.TimeoutExpired(cmd=argv, timeout=1)

        with tempfile.TemporaryDirectory() as dirname:
            assets = Path(dirname)
            _write_password(assets, "d" * 64)
            appstate.apply_monitor_role(
                document,
                {"kubectl": "kubectl"},
                lambda argv: SimpleNamespace(returncode=0, stdout="", stderr=""),
                "sharewise",
                assets,
                pipe=pipe,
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
        exporter = "sharewise-monitor-exporter-test"
        subprocess.run(["docker", "rm", "-f", name, exporter], check=False, capture_output=True)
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
                    "REVOKE ALL ON DATABASE sharewise FROM PUBLIC; "
                    "CREATE TABLE ledger(id int); INSERT INTO ledger VALUES (1);",
                ],
                capture_output=True, text=True, check=False,
            )
            self.assertEqual(setup.returncode, 0, setup.stderr)
            third = subprocess.run(
                [
                    "docker", "exec", "-e", "POSTGRES_USER=postgres", "-e", "POSTGRES_DB=sharewise",
                    "-i", name, "sh", "/tmp/20-monitor-role.sh", "--from-stdin",
                ],
                input=password, capture_output=True, text=True, check=False,
            )
            self.assertEqual(third.returncode, 0, third.stderr)

            def as_monitor(sql: str, *psql_flags: str) -> subprocess.CompletedProcess[str]:
                return subprocess.run(
                    [
                        "docker", "exec", "-e", f"PGPASSWORD={password}", name,
                        "psql", "-X", "-q", "-v", "ON_ERROR_STOP=1",
                        *psql_flags,
                        "-U", "sharewise_monitor", "-d", "sharewise", "-c", sql,
                    ],
                    capture_output=True, text=True, check=False,
                )

            for sql in (
                "SELECT * FROM ledger;",
                "INSERT INTO ledger VALUES (2);",
                "CREATE TABLE x(id int);",
            ):
                denied = as_monitor(sql)
                self.assertNotEqual(denied.returncode, 0, sql)
                self.assertNotIn(password, denied.stderr)
            stats = as_monitor(
                "SELECT COUNT(*) FROM pg_stat_database WHERE datname = 'sharewise';",
                "-tA",
            )
            self.assertEqual(stats.returncode, 0, stats.stderr)
            self.assertEqual(stats.stdout.strip(), "1")

            started = subprocess.run(
                [
                    "docker", "run", "-d", "--name", exporter,
                    "--network", f"container:{name}",
                    "-e", "DATA_SOURCE_URI=127.0.0.1:5432/sharewise?sslmode=disable",
                    "-e", "DATA_SOURCE_USER=sharewise_monitor",
                    "-e", f"DATA_SOURCE_PASS={password}",
                    "quay.io/prometheuscommunity/postgres-exporter:v0.17.1@"
                    "sha256:38606faa38c54787525fb0ff2fd6b41b4cfb75d455c1df294927c5f611699b17",
                    "--disable-default-metrics",
                    "--collector.database",
                    "--collector.locks",
                    "--collector.stat_database",
                    "--no-collector.stat_statements",
                ],
                capture_output=True, text=True, check=False,
            )
            self.assertEqual(started.returncode, 0, started.stderr)
            metrics = ""
            for _ in range(20):
                scraped = subprocess.run(
                    [
                        "docker", "run", "--rm", "--network", f"container:{name}",
                        "busybox:1.36", "wget", "-qO-", "http://127.0.0.1:9187/metrics",
                    ],
                    capture_output=True, text=True, check=False,
                )
                if scraped.returncode == 0 and "pg_up" in scraped.stdout:
                    metrics = scraped.stdout
                    break
                time.sleep(0.5)
            self.assertIn("pg_up 1", metrics)
            self.assertIn("pg_stat_database_numbackends", metrics)
            self.assertIn("pg_database_size_bytes", metrics)
            self.assertNotRegex(metrics, r"stat_statements|queryid")
            self.assertNotIn(password, metrics)
        finally:
            subprocess.run(["docker", "rm", "-f", exporter], check=False, capture_output=True)
            subprocess.run(["docker", "rm", "-f", name], check=False, capture_output=True)


if __name__ == "__main__":
    unittest.main()

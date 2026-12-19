"""Daemon-free Compose launcher tests for the modulith benchmark (P91A-T03)."""

import os
from pathlib import Path
import shutil
import stat
import subprocess
import tempfile
import unittest


ROOT = Path(__file__).resolve().parents[2]
DEPLOY = ROOT / "deploy"
MOCK_DOCKER = r'''#!/usr/bin/env python3
import json
import os
import sys
args = sys.argv[1:]
with open(os.environ["DOCKER_CALLS"], "a", encoding="utf-8") as output:
    output.write(" ".join(args) + "\n")
if "config" in args:
    env_file = args[args.index("--env-file") + 1] if "--env-file" in args else ""
    name = "sharewise-local"
    host = "localhost"
    if env_file and os.path.isfile(env_file):
        for line in open(env_file, encoding="utf-8"):
            line = line.strip()
            if line.startswith("COMPOSE_PROJECT_NAME="):
                name = line.split("=", 1)[1].strip().strip('"').strip("'")
            if line.startswith("SHAREWISE_PUBLIC_HOST="):
                host = line.split("=", 1)[1].strip().strip('"').strip("'")
    project_name = args[args.index("-p") + 1] if "-p" in args else name
    volume_name = os.environ.get("BENCH_EXPLICIT_VOLUME") or f"{project_name}_postgres_data"
    document = {
        "name": name if "-p" not in args else project_name,
        "services": {"frontend": {"environment": {"SHAREWISE_PUBLIC_HOST": host}}},
    }
    if os.environ.get("BENCH_OMIT_VOLUMES") != "1":
        document["volumes"] = {"postgres_data": {"name": volume_name}}
    print(json.dumps(document))
    sys.exit(0)
if args[:1] == ["info"]:
    sys.exit(0)
if args[:2] == ["volume", "ls"]:
    if os.environ.get("BENCH_VOLUME_LS_FAIL") == "1":
        sys.exit(1)
    extra = os.environ.get("BENCH_EXISTING_VOLUME", "")
    if extra:
        print(extra)
        print(extra + "_backup")
    sys.exit(0)
if args[:2] == ["volume", "inspect"]:
    sys.exit(1)
if args[:2] == ["network", "ls"]:
    print("edge-net-id")
    sys.exit(0)
if args[0] == "run" and "--entrypoint" in args:
    print('{"status":"UP"}')
sys.exit(0)
'''


class BenchComposeTests(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.addCleanup(self.temp.cleanup)
        self.root = Path(self.temp.name)
        self.deploy = self.root / "deploy"
        (self.deploy / "scripts").mkdir(parents=True)
        (self.deploy / "bench").mkdir()
        shutil.copy2(DEPLOY / "scripts/bench-compose.sh", self.deploy / "scripts/bench-compose.sh")
        shutil.copy2(DEPLOY / "bench/launch.py", self.deploy / "bench/launch.py")
        shutil.copy2(DEPLOY / "bench/summary.py", self.deploy / "bench/summary.py")
        shutil.copytree(
            DEPLOY / "bench/scenarios",
            self.deploy / "bench/scenarios",
            ignore=shutil.ignore_patterns("__pycache__"),
        )
        (self.deploy / "bench/Dockerfile").write_text("FROM python:3.12.10-alpine3.21\n")
        (self.deploy / ".env").write_text(
            "COMPOSE_PROJECT_NAME=sharewise-local\n"
            "SHAREWISE_PUBLIC_HOST=localhost\n"
        )
        subprocess.run(["git", "init"], cwd=self.root, check=True, capture_output=True)
        subprocess.run(
            ["git", "-C", str(self.root), "config", "user.email", "bench@example.invalid"],
            check=True, capture_output=True,
        )
        subprocess.run(
            ["git", "-C", str(self.root), "config", "user.name", "Bench Tests"],
            check=True, capture_output=True,
        )
        subprocess.run(
            ["git", "-C", str(self.root), "commit", "--allow-empty", "-m", "test"],
            check=True, capture_output=True,
        )
        self.docker = self.root / "docker"
        self.docker.write_text(MOCK_DOCKER)
        self.docker.chmod(0o755)
        self.calls = self.root / "docker-calls"
        self.calls.write_text("")
        self.env = os.environ | {
            "CONTAINER_CLI": str(self.docker),
            "DOCKER_CALLS": str(self.calls),
        }
        self.env.pop("SHAREWISE_COMPOSE_BENCH_PROJECT", None)
        self.env.pop("COMPOSE_PROJECT_NAME", None)
        for key in list(self.env):
            if key.startswith("SHAREWISE_BENCH_"):
                self.env.pop(key, None)

    def invoke(self, *args, extra_env=None):
        env = dict(self.env)
        if extra_env:
            env.update(extra_env)
        return subprocess.run(
            ["bash", str(self.deploy / "scripts/bench-compose.sh"), *args],
            env=env, capture_output=True, text=True, cwd=self.root,
        )

    def test_rejected_project_makes_no_docker_call(self):
        result = self.invoke(extra_env={"SHAREWISE_COMPOSE_BENCH_PROJECT": "sharewise-local-smoke"})
        self.assertNotEqual(result.returncode, 0)
        self.assertEqual(self.calls.read_text(), "")
        self.assertIn("sharewise-local-smoke", result.stderr)

    def test_client_joins_edge_network_and_does_not_exec_backend(self):
        result = self.invoke()
        self.assertEqual(result.returncode, 0, result.stderr)
        log = self.calls.read_text()
        self.assertIn("com.docker.compose.network=edge", log)
        self.assertIn("--network edge-net-id", log)
        self.assertIn("sharewise-local-bench-client", log)
        self.assertIn("cp sharewise-local-bench-client:/out/result.json", log)
        self.assertIn("hot-spread.result.json", log)
        self.assertNotIn("exec backend", log)
        self.assertNotIn("compose exec", log)
        self.assertNotIn(" --network data", log)
        self.assertIn("compose --project-directory", log)
        self.assertIn("-p sharewise-local-bench down --volumes --remove-orphans", log)
        self.assertIn("-e SHAREWISE_BENCH_SCENARIO=hot-spread", log)
        self.assertIn("com.sharewise.bench.project=sharewise-local-bench", log)
        self.assertIn("--env-file", log)

    def test_named_scenario_copies_its_own_report_file(self):
        result = self.invoke("--scenario", "independent")
        self.assertEqual(result.returncode, 0, result.stderr)
        log = self.calls.read_text()
        self.assertIn("independent.result.json", log)
        self.assertNotIn("hot-spread.result.json", log)

    def test_run_all_executes_every_catalog_scenario(self):
        result = self.invoke("--run-all")
        self.assertEqual(result.returncode, 0, result.stderr)
        log = self.calls.read_text()
        names = (
            "hot-spread",
            "independent",
            "multi-hot",
            "read-heavy",
            "write-heavy",
            "large-group",
            "many-small",
        )
        for name in names:
            with self.subTest(name=name):
                self.assertIn(f"{name}.result.json", log)
        self.assertEqual(log.count("down --volumes --remove-orphans"), 7)

    def test_run_all_keep_tears_down_intermediate_projects(self):
        result = self.invoke("--run-all", "--keep")
        self.assertEqual(result.returncode, 0, result.stderr)
        log = self.calls.read_text()
        self.assertEqual(log.count("down --volumes --remove-orphans"), 6)
        self.assertIn("rm -f sharewise-local-bench-client", log)

    def test_run_all_rejects_scenario_selection(self):
        result = self.invoke("--run-all", "--scenario", "hot-spread")
        self.assertEqual(result.returncode, 2)
        self.assertEqual(self.calls.read_text(), "")
        result = self.invoke("--run-all", extra_env={"SHAREWISE_BENCH_SCENARIO": "independent"})
        self.assertEqual(result.returncode, 2)
        self.assertEqual(self.calls.read_text(), "")

    def test_refuses_an_existing_benchmark_volume(self):
        result = self.invoke(extra_env={"BENCH_EXISTING_VOLUME": "sharewise-local-bench_postgres_data"})
        self.assertNotEqual(result.returncode, 0)
        log = self.calls.read_text()
        self.assertIn("volume ls", log)
        self.assertNotIn("volume inspect", log)
        self.assertNotIn("up --build", log)
        self.assertIn("populated benchmark volume", result.stderr)

    def test_refuses_an_explicit_volume_outside_the_bench_prefix(self):
        result = self.invoke(extra_env={"BENCH_EXPLICIT_VOLUME": "sharewise-local_postgres_data"})
        self.assertNotEqual(result.returncode, 0)
        self.assertIn("disposable volumes must start with", result.stderr)
        self.assertNotIn("up --build", self.calls.read_text())

    def test_omitted_compose_volumes_abort_before_up(self):
        result = self.invoke(extra_env={"BENCH_OMIT_VOLUMES": "1"})
        self.assertNotEqual(result.returncode, 0)
        self.assertIn("did not declare named volumes", result.stderr)
        self.assertNotIn("up --build", self.calls.read_text())

    def test_volume_match_uses_a_here_string_not_a_pipe(self):
        source = (self.deploy / "scripts/bench-compose.sh").read_text()
        self.assertIn('grep -Fxq -- "$volume" <<< "$listed"', source)
        self.assertNotIn('"$listed" | grep', source)

    def test_path_resolution_uses_gnu_realpath(self):
        source = (self.deploy / "scripts/bench-compose.sh").read_text()
        self.assertIn('realpath -e -- "${BASH_SOURCE[0]}"', source)
        self.assertIn('realpath -e -- "$sut"', source)
        self.assertIn("timeout --kill-after=30s", source)

    def test_volume_listing_failure_aborts_before_up(self):
        result = self.invoke(extra_env={"BENCH_VOLUME_LS_FAIL": "1"})
        self.assertNotEqual(result.returncode, 0)
        self.assertIn("Cannot list Docker volumes", result.stderr)
        self.assertNotIn("up --build", self.calls.read_text())

    def test_refuses_the_configured_local_compose_project(self):
        (self.deploy / ".env").write_text(
            "COMPOSE_PROJECT_NAME=sharewise-local-bench\n"
            "SHAREWISE_PUBLIC_HOST=localhost\n"
        )
        result = self.invoke()
        self.assertNotEqual(result.returncode, 0)
        self.assertIn("default local stack", result.stderr)
        self.assertNotIn("up --build", self.calls.read_text())

    def test_unknown_scenario_makes_no_docker_call(self):
        result = self.invoke("--scenario", "not-a-scenario")
        self.assertNotEqual(result.returncode, 0)
        self.assertEqual(self.calls.read_text(), "")
        self.assertIn("not-a-scenario", result.stderr)

    def test_seed_below_scenario_minimum_makes_no_docker_call(self):
        result = self.invoke(extra_env={"SHAREWISE_BENCH_GROUPS": "1"})
        self.assertNotEqual(result.returncode, 0)
        self.assertEqual(self.calls.read_text(), "")
        self.assertIn("SHAREWISE_BENCH_GROUPS", result.stderr)

    def test_keep_leaves_the_project_and_still_removes_the_client(self):
        result = self.invoke("--keep")
        self.assertEqual(result.returncode, 0, result.stderr)
        log = self.calls.read_text()
        self.assertIn("rm -f sharewise-local-bench-client", log)
        self.assertNotIn("down --volumes", log)

    def test_script_is_executable(self):
        script = DEPLOY / "scripts/bench-compose.sh"
        self.assertTrue(script.stat().st_mode & stat.S_IXUSR)
        listed = subprocess.run(
            ["git", "ls-files", "-s", "deploy/scripts/bench-compose.sh"],
            cwd=ROOT, capture_output=True, text=True, check=True,
        ).stdout
        if listed.strip():
            self.assertTrue(listed.startswith("100755"))


if __name__ == "__main__":
    unittest.main()

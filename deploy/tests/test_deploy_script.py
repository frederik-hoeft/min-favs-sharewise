"""Deployment, rollback and backup decisions with fake Docker, Git and GitLab.

The fakes model a running release, pulled images and service health, so these
tests verify the script's ordering, failure semantics, links and log, not Docker
or GitLab behavior. Release resolution uses the real descriptor tool against a
local fake GitLab.
"""

import fcntl
import json
import os
from pathlib import Path
import subprocess
import tempfile
import unittest

from fake_gitlab import FakeGitLab, REGISTRY, TOKEN

ROOT = Path(__file__).resolve().parents[2]
DEPLOY = ROOT / "deploy/scripts/deploy.sh"

FAKE_DOCKER = r'''#!/usr/bin/env python3
import json, os, sys
from pathlib import Path
args = sys.argv[1:]
state = Path(os.environ["FAKE_STATE"])
cwd = Path.cwd()
version = cwd.parent.name if cwd.name == "deploy" else ""
with open(os.environ["FAKE_LOG"], "a", encoding="utf-8") as log:
    log.write(json.dumps({"tool": "docker", "args": args, "version": version}) + "\n")
def listed(name):
    return version in os.environ.get(name, "").split()
pulled = state / "pulled"
if args[:1] == ["version"]:
    print("29.9.0")
elif args[:2] == ["compose", "version"]:
    print("5.6.0")
elif args[:1] == ["info"]:
    print(os.environ["FAKE_DOCKER_ROOT"])
elif args[:1] == ["login"]:
    with open(state / "login-stdin", "a") as out:
        out.write(sys.stdin.read() + "\n")
elif args[:1] == ["pull"]:
    if args[-1] in os.environ.get("FAKE_PULL_FAIL", "").split():
        sys.exit(1)
    with open(pulled, "a") as out:
        out.write(args[-1] + "\n")
elif args[:2] == ["image", "inspect"]:
    known = pulled.read_text().split() if pulled.exists() else []
    if args[-1] not in known:
        sys.exit(1)
    if "--format" in args:
        print(json.loads((state / "labels.json").read_text())[args[-1]])
elif args[:1] == ["exec"] and "psql" in args:
    print(os.environ.get("FAKE_FLYWAY_COUNT", "3"))
elif args[:1] == ["compose"]:
    sub = args[1]
    if sub == "config":
        env = dict(line.split("=", 1) for line in Path(".env").read_text().splitlines()
                   if line and not line.startswith("#"))
        services = {
            "backend": {"image": env["SHAREWISE_BACKEND_IMAGE"]},
            "frontend": {"image": env["SHAREWISE_FRONTEND_IMAGE"], "ports": [
                {"host_ip": env["SHAREWISE_HTTP_BIND"], "published": env["SHAREWISE_HTTP_PORT"], "target": 80},
                {"host_ip": env["SHAREWISE_HTTPS_BIND"], "published": env["SHAREWISE_HTTPS_PORT"], "target": 443}]},
            "postgres": {"image": "sharewise-postgres:local"},
        }
        if listed("FAKE_PUBLISH_POSTGRES"):
            services["postgres"]["ports"] = [{"host_ip": "0.0.0.0", "published": "5432", "target": 5432}]
        print(json.dumps({"name": env["COMPOSE_PROJECT_NAME"], "services": services}))
    elif sub == "build":
        sys.exit(1 if listed("FAKE_BUILD_FAIL") else 0)
    elif sub == "up":
        (state / "running").write_text(version)
    elif sub == "ps" and "--services" in args:
        running = (state / "running").read_text() if (state / "running").exists() else ""
        if running == version:
            print("postgres\nbackend\nfrontend")
    elif sub == "exec" and "pg_dump" in args:
        if os.environ.get("FAKE_DUMP_FAIL"):
            sys.exit(1)
        sys.stdout.write("PGDMP-fake")
    elif sub == "exec" and "pg_restore" in args:
        sys.stdin.read()
    elif sub == "exec" and "curl" in args:
        if args[-1].endswith("/api/system/v1/health"):
            if listed("FAKE_UNHEALTHY"):
                print("curl: (22) The requested URL returned error: 503", file=sys.stderr)
                sys.exit(22)
            print('{"status":"UP"}')
        else:
            sys.stdout.write("200")
    elif sub in ("ps", "logs"):
        print(f"fake {sub} output for {version}")
'''

FAKE_GIT = r'''#!/usr/bin/env python3
import io, json, os, sys, tarfile
args = sys.argv[1:]
with open(os.environ["FAKE_LOG"], "a", encoding="utf-8") as log:
    log.write(json.dumps({"tool": "git", "args": args}) + "\n")
if args[:1] == ["init"]:
    os.makedirs(args[-1], exist_ok=True)
elif "fetch" in args:
    sys.exit(int(os.environ.get("FAKE_FETCH_EXIT", "0")))
elif "archive" in args:
    with tarfile.open(fileobj=sys.stdout.buffer, mode="w|") as archive:
        for name, body in (("deploy/compose.yaml", b"services: {}\n        SHAREWISE_IAM_AUTH_TRUST_ANCHOR_FILE: /run/iam/public/active.pem\n"), ("deploy/postgres/Dockerfile", b"FROM x\n")):
            info = tarfile.TarInfo(name)
            info.size = len(body)
            archive.addfile(info, io.BytesIO(body))
'''

FAKE_SIMPLE = {
    "curl": "#!/usr/bin/env bash\nprintf 200\n",
    "getent": "#!/usr/bin/env bash\necho \"192.0.2.10 $2\"\n",
    "df": "#!/usr/bin/env bash\necho 'Filesystem 1024-blocks Used Available Capacity Mounted'\necho '/dev/x 1 1 20971520 1% /'\n",
}

CONFIG = """COMPOSE_PROJECT_NAME=sharewise
SHAREWISE_PUBLIC_HOST=sharewise.internal
SHAREWISE_HTTP_BIND=192.168.180.2
SHAREWISE_HTTP_PORT=80
SHAREWISE_HTTPS_BIND=192.168.180.2
SHAREWISE_HTTPS_PORT=443
SHAREWISE_IAM_KEY_MODE=require-existing
"""


class DeployScriptTests(unittest.TestCase):
    def setUp(self):
        self.gitlab = FakeGitLab()
        self.addCleanup(self.gitlab.close)
        self.temp = tempfile.TemporaryDirectory()
        self.addCleanup(self.temp.cleanup)
        base = Path(self.temp.name)
        self.host = base / "opt-sharewise"
        for name in ("config", "credentials", "state", "assets", "releases", "backups"):
            (self.host / name).mkdir(parents=True)
        (self.host / "config/production.env").write_text(CONFIG)
        (self.host / "credentials/gitlab-token").write_text(TOKEN)
        (self.host / "state/keys-provisioned").write_text("x")
        self.state = base / "fake-state"
        self.state.mkdir()
        (self.state / "labels.json").write_text("{}")
        self.bin = base / "bin"
        self.bin.mkdir()
        for name, body in {"docker": FAKE_DOCKER, "git": FAKE_GIT, **FAKE_SIMPLE}.items():
            (self.bin / name).write_text(body)
            (self.bin / name).chmod(0o755)
        self.log = base / "calls.jsonl"
        docker_root = base / "docker-root"
        docker_root.mkdir()
        self.env = {
            "PATH": f"{self.bin}:{os.environ['PATH']}",
            "HOME": str(base),
            "FAKE_LOG": str(self.log),
            "FAKE_STATE": str(self.state),
            "FAKE_DOCKER_ROOT": str(docker_root),
            "SHAREWISE_HOST_ROOT": str(self.host),
            "SHAREWISE_GITLAB_URL": self.gitlab.url,
            "SHAREWISE_REGISTRY_HOST": REGISTRY,
        }

    def publish(self, version, ref="main", labels=None):
        data = self.gitlab.add_release(version, ref=ref)
        mapping = json.loads((self.state / "labels.json").read_text())
        for role in ("backend", "frontend"):
            mapping[data["images"][role]["ref"]] = labels or f"{version} {data['commit']}"
        (self.state / "labels.json").write_text(json.dumps(mapping))
        return data

    def run_deploy(self, *args, operator="Dana Tester", stdin="", **env):
        command = ["bash", str(DEPLOY), *args]
        if operator is not None:
            command += ["--operator", operator]
        return subprocess.run(command, input=stdin, capture_output=True, text=True,
                              env={**self.env, **env}, timeout=120)

    def calls(self, tool="docker"):
        if not self.log.exists():
            return []
        return [record for record in map(json.loads, self.log.read_text().splitlines()) if record["tool"] == tool]

    def compose(self, sub):
        return [record for record in self.calls() if record["args"][:2] == ["compose", sub]]

    def reset_calls(self):
        self.log.unlink(missing_ok=True)

    def link(self, name):
        path = self.host / name
        return os.path.basename(os.readlink(path)) if path.is_symlink() else None

    def log_lines(self):
        path = self.host / "state/deployments.log"
        return [line.split("\t") for line in path.read_text().splitlines()] if path.exists() else []

    def assert_token_hidden(self, *completed):
        for record in self.calls("docker") + self.calls("git"):
            self.assertNotIn(TOKEN, " ".join(record["args"]))
        for result in completed:
            self.assertNotIn(TOKEN, result.stdout + result.stderr)
        log = self.host / "state/deployments.log"
        if log.exists():
            self.assertNotIn(TOKEN, log.read_text())

    def deploy_ok(self, version, *extra):
        completed = self.run_deploy("deploy", version, *extra)
        self.assertEqual(completed.returncode, 0, completed.stderr)
        return completed

    def test_deploy_refuses_a_kubernetes_static_frontend(self):
        self.publish("0.1.1")
        completed = self.run_deploy("deploy", "0.1.1")
        self.assertNotEqual(completed.returncode, 0)
        self.assertIn("cluster static frontend", completed.stderr)
        self.assertEqual(self.compose("up"), [])
        self.assertIsNone(self.link("current"))
        self.assert_token_hidden(completed)

    @unittest.skip("Compose is not a consumer of Kubernetes static-frontend releases")
    def test_a_first_deployment_prepares_everything_before_starting(self):
        data = self.publish("0.1.1")
        completed = self.deploy_ok("0.1.1")
        self.assertEqual((self.link("current"), self.link("previous")), ("0.1.1", None))
        release = self.host / "releases/0.1.1"
        self.assertEqual(json.loads((release / "release.json").read_text()), data)
        env = (release / "deploy/.env").read_text()
        self.assertTrue(env.startswith(CONFIG))
        self.assertIn(f"SHAREWISE_BACKEND_IMAGE={data['images']['backend']['ref']}\n", env)
        self.assertEqual((release / "deploy/.env").stat().st_mode & 0o777, 0o600)

        sequence = [record["args"][1] if record["args"][0] == "compose" else record["args"][0]
                    for record in self.calls()]
        self.assertLess(sequence.index("pull"), sequence.index("build"))
        self.assertLess(sequence.index("build"), sequence.index("up"))
        self.assertLess(sequence.index("config"), sequence.index("pull"))
        self.assertIn("logout", sequence[sequence.index("pull"):sequence.index("build")])
        self.assertFalse(any("pg_dump" in record["args"] for record in self.compose("exec")))
        up = self.compose("up")[0]["args"]
        for flag in ("--no-build", "--remove-orphans", "--wait"):
            self.assertIn(flag, up)
        self.assertIn(TOKEN, (self.state / "login-stdin").read_text())
        fetch = next(record["args"] for record in self.calls("git") if "fetch" in record["args"])
        self.assertIn(data["commit"], fetch)
        self.assertTrue(any(str(self.host / "credentials/gitlab-token") in arg for arg in fetch))

        entry = self.log_lines()[-1]
        self.assertEqual(entry[1:4], ["Dana Tester", "deploy", "0.1.1"])
        self.assertEqual(entry[4], "sha256:" + data["images"]["backend"]["ref"].split(":")[-1])
        self.assertEqual(entry[6:], ["-", "succeeded"])
        self.assert_token_hidden(completed)

    @unittest.skip("Compose is not a consumer of Kubernetes static-frontend releases")
    def test_an_upgrade_backs_up_the_running_release_and_records_both_links(self):
        self.publish("0.1.1")
        self.publish("0.1.2")
        self.deploy_ok("0.1.1")
        self.reset_calls()
        self.deploy_ok("0.1.2")
        self.assertEqual((self.link("current"), self.link("previous")), ("0.1.2", "0.1.1"))
        dumps = [record for record in self.compose("exec") if "pg_dump" in record["args"]]
        self.assertEqual([record["version"] for record in dumps], ["0.1.1"])
        sequence = [record["args"][1] if record["args"][0] == "compose" else record["args"][0]
                    for record in self.calls() if not (record["args"][:2] == ["compose", "exec"]
                                                       and "curl" in record["args"])]
        self.assertLess(sequence.index("exec"), sequence.index("up"))
        backups = sorted(path.name for path in (self.host / "backups").glob("*.dump"))
        self.assertEqual(len(backups), 1)
        self.assertRegex(backups[0], r"^\d{8}T\d{6}Z-0\.1\.1-before-0\.1\.2\.dump$")
        self.assertEqual(((self.host / "backups") / backups[0]).stat().st_mode & 0o777, 0o600)
        self.assertEqual(self.log_lines()[-1][6:], ["0.1.1", "succeeded"])

    @unittest.skip("Compose is not a consumer of Kubernetes static-frontend releases")
    def test_a_failed_smoke_check_returns_to_the_previous_release(self):
        self.publish("0.1.1")
        self.publish("0.1.2")
        self.deploy_ok("0.1.1")
        self.reset_calls()
        completed = self.run_deploy("deploy", "0.1.2", FAKE_UNHEALTHY="0.1.2")
        self.assertNotEqual(completed.returncode, 0)
        self.assertEqual([record["version"] for record in self.compose("up")], ["0.1.2", "0.1.1"])
        self.assertEqual((self.link("current"), self.link("previous")), ("0.1.1", None))
        self.assertEqual([line[2:4] + line[6:] for line in self.log_lines()[-2:]],
                         [["deploy", "0.1.2", "0.1.1", "failed"],
                          ["automatic-rollback", "0.1.1", "0.1.2", "succeeded"]])
        self.assertIn("fake logs output for 0.1.2", completed.stderr)
        self.assertIn("0.1.1 is running again", completed.stderr)

    @unittest.skip("Compose is not a consumer of Kubernetes static-frontend releases")
    def test_a_failed_first_deployment_has_nothing_to_return_to(self):
        self.publish("0.1.1")
        completed = self.run_deploy("deploy", "0.1.1", FAKE_UNHEALTHY="0.1.1")
        self.assertNotEqual(completed.returncode, 0)
        self.assertIn("no previous release", completed.stderr)
        self.assertEqual([record["version"] for record in self.compose("up")], ["0.1.1"])
        self.assertIsNone(self.link("current"))
        self.assertEqual(self.log_lines()[-1][2:4] + self.log_lines()[-1][6:], ["deploy", "0.1.1", "-", "failed"])

    @unittest.skip("Compose is not a consumer of Kubernetes static-frontend releases")
    def test_failures_before_the_switch_leave_the_running_release_untouched(self):
        self.publish("0.1.1")
        bad = self.publish("0.1.2")
        self.publish("0.1.3", labels="0.1.3 " + "0" * 40)
        self.deploy_ok("0.1.1")
        cases = (
            ("0.1.2", {"FAKE_PULL_FAIL": bad["images"]["frontend"]["ref"]}, "cannot pull the frontend image"),
            ("0.1.3", {}, "do not match the release"),
            ("0.1.2", {"FAKE_BUILD_FAIL": "0.1.2"}, ""),
            ("0.1.2", {"FAKE_DUMP_FAIL": "1"}, "nothing was changed"),
            ("0.1.2", {"FAKE_PUBLISH_POSTGRES": "0.1.2"}, "only Nginx may publish"),
            ("0.1.2", {"FAKE_FETCH_EXIT": "128"}, "read_repository"),
        )
        for version, env, message in cases:
            with self.subTest(env=env):
                self.reset_calls()
                if env.get("FAKE_FETCH_EXIT"):
                    for path in self.host.glob("releases/0.1.2*"):
                        subprocess.run(["rm", "-rf", str(path)], check=True)
                completed = self.run_deploy("deploy", version, **env)
                self.assertNotEqual(completed.returncode, 0)
                self.assertIn(message, completed.stderr)
                self.assertEqual(self.compose("up"), [])
                self.assertEqual(self.link("current"), "0.1.1")
                self.assertEqual((self.state / "running").read_text(), "0.1.1")
                if "FAKE_PULL_FAIL" in env:
                    self.assertEqual(self.calls()[-1]["args"][0], "logout")
        self.assertEqual([line[2] for line in self.log_lines()], ["deploy"])

    @unittest.skip("Compose is not a consumer of Kubernetes static-frontend releases")
    def test_a_stopped_database_of_the_current_release_blocks_the_switch(self):
        self.publish("0.1.1")
        self.publish("0.1.2")
        self.deploy_ok("0.1.1")
        (self.state / "running").unlink()
        self.reset_calls()
        completed = self.run_deploy("deploy", "0.1.2")
        self.assertNotEqual(completed.returncode, 0)
        self.assertIn("cannot be backed up", completed.stderr)
        self.assertEqual(self.compose("up"), [])
        self.assertEqual(self.link("current"), "0.1.1")

    @unittest.skip("Compose is not a consumer of Kubernetes static-frontend releases")
    def test_redeploying_the_healthy_current_release_is_a_no_op(self):
        self.publish("0.1.1")
        self.deploy_ok("0.1.1")
        self.reset_calls()
        completed = self.deploy_ok("0.1.1")
        self.assertIn("nothing to do", completed.stdout)
        self.assertEqual(self.compose("up"), [])
        self.assertEqual(self.calls("git"), [])
        self.assertEqual(self.log_lines()[-1][2:4] + self.log_lines()[-1][7:], ["deploy", "0.1.1", "no-op"])

    @unittest.skip("Compose is not a consumer of Kubernetes static-frontend releases")
    def test_rollback_backs_up_and_swaps_the_links(self):
        self.publish("0.1.1")
        self.publish("0.1.2")
        self.deploy_ok("0.1.1")
        self.deploy_ok("0.1.2")
        self.reset_calls()
        completed = self.run_deploy("rollback")
        self.assertEqual(completed.returncode, 0, completed.stderr)
        self.assertIn("forward-only", completed.stdout)
        self.assertEqual((self.link("current"), self.link("previous")), ("0.1.1", "0.1.2"))
        self.assertEqual([record["version"] for record in self.compose("up")], ["0.1.1"])
        self.assertEqual(self.calls("git"), [])
        self.assertTrue(any(path.name.endswith("-0.1.2-before-rollback-0.1.1.dump")
                            for path in (self.host / "backups").glob("*.dump")))
        self.assertEqual(self.log_lines()[-1][2:4] + self.log_lines()[-1][6:], ["rollback", "0.1.1", "0.1.2", "succeeded"])

    @unittest.skip("Compose is not a consumer of Kubernetes static-frontend releases")
    def test_a_failed_rollback_restarts_the_current_release(self):
        self.publish("0.1.1")
        self.publish("0.1.2")
        self.deploy_ok("0.1.1")
        self.deploy_ok("0.1.2")
        completed = self.run_deploy("rollback", FAKE_UNHEALTHY="0.1.1")
        self.assertNotEqual(completed.returncode, 0)
        self.assertEqual((self.link("current"), self.link("previous")), ("0.1.2", "0.1.1"))
        self.assertEqual((self.state / "running").read_text(), "0.1.2")

    def test_rollback_without_a_previous_release_fails(self):
        completed = self.run_deploy("rollback")
        self.assertNotEqual(completed.returncode, 0)
        self.assertIn("no previous release", completed.stderr)

    @unittest.skip("Compose is not a consumer of Kubernetes static-frontend releases")
    def test_only_the_five_most_recent_backups_are_kept(self):
        self.publish("0.1.1")
        self.publish("0.1.2")
        self.deploy_ok("0.1.1")
        for day in range(1, 7):
            (self.host / f"backups/202601{day:02d}T000000Z-0.1.0-manual.dump").write_text("old")
        self.deploy_ok("0.1.2")
        names = sorted(path.name for path in (self.host / "backups").glob("*.dump"))
        self.assertEqual(len(names), 5)
        self.assertTrue(names[-1].endswith("-0.1.1-before-0.1.2.dump"))
        self.assertNotIn("20260101T000000Z-0.1.0-manual.dump", names)

    @unittest.skip("Compose is not a consumer of Kubernetes static-frontend releases")
    def test_releases_and_images_outside_current_and_previous_are_pruned(self):
        first = self.publish("0.1.1")
        self.publish("0.1.2")
        self.publish("0.1.3")
        for version in ("0.1.1", "0.1.2", "0.1.3"):
            self.deploy_ok(version)
        self.assertEqual(sorted(path.name for path in (self.host / "releases").iterdir()), ["0.1.2", "0.1.3"])
        removed = [record["args"][-1] for record in self.calls() if record["args"][:2] == ["image", "rm"]]
        self.assertEqual(sorted(removed), sorted(first["images"][role]["ref"] for role in ("backend", "frontend")))

    def test_a_preview_release_requires_the_preview_flag(self):
        self.publish("0.1.4-p26cd-1", ref="dev-p26cd-1")
        refused = self.run_deploy("deploy", "0.1.4-p26cd-1")
        self.assertNotEqual(refused.returncode, 0)
        self.assertIn("pass --preview", refused.stderr)
        self.assertEqual(self.compose("up"), [])
        preview = self.run_deploy("deploy", "0.1.4-p26cd-1", "--preview")
        self.assertNotEqual(preview.returncode, 0)
        self.assertIn("cluster static frontend", preview.stderr)
        self.assertIsNone(self.link("current"))

    def test_an_operator_name_is_required(self):
        self.publish("0.1.1")
        missing = self.run_deploy("deploy", "0.1.1", operator=None)
        self.assertNotEqual(missing.returncode, 0)
        self.assertIn("operator name", missing.stderr)
        for invalid in ("Tab\tName", "1abc"):
            self.assertNotEqual(self.run_deploy("deploy", "0.1.1", operator=invalid).returncode, 0)
        prompted = self.run_deploy("deploy", "0.1.1", operator=None, stdin="Prompted Person\n")
        self.assertNotEqual(prompted.returncode, 0)
        self.assertIn("cluster static frontend", prompted.stderr)

    def test_a_held_lock_refuses_a_concurrent_deployment(self):
        self.publish("0.1.1")
        with (self.host / "state/lock").open("w") as handle:
            fcntl.flock(handle, fcntl.LOCK_EX)
            completed = self.run_deploy("deploy", "0.1.1")
        self.assertNotEqual(completed.returncode, 0)
        self.assertIn("another bootstrap or deployment is running", completed.stderr)
        self.assertEqual(self.calls(), [])

    def test_verify_backup_removes_the_restored_copy_in_every_outcome(self):
        backup = self.host / "backups/sharewise.dump"
        backup.write_text("PGDMP-fake")
        for count, expected in (("3", 0), ("0", 1)):
            with self.subTest(flyway_rows=count):
                self.reset_calls()
                completed = self.run_deploy("verify-backup", str(backup), operator=None, FAKE_FLYWAY_COUNT=count)
                self.assertEqual(completed.returncode, expected, completed.stderr)
                run = [record["args"] for record in self.calls() if record["args"][:1] == ["run"]]
                self.assertEqual(len(run), 1)
                self.assertTrue({"--rm", "--network"} <= set(run[0]) and "none" in run[0])
                name = run[0][run[0].index("--name") + 1]
                removal = [record["args"] for record in self.calls() if record["args"][:1] == ["rm"]]
                self.assertEqual(removal, [["rm", "--force", "--volumes", name]])

    def test_invalid_versions_are_rejected_before_any_host_access(self):
        for version in ("../x", "0.1.1;rm", "latest"):
            completed = self.run_deploy("deploy", version)
            self.assertNotEqual(completed.returncode, 0)
        self.assertEqual(self.calls(), [])
        self.assertEqual(self.gitlab.requests, [])


if __name__ == "__main__":
    unittest.main()

"""The rehearsal launcher's isolation and lifecycle against a fake Docker CLI.

The rehearsal host is privileged, so its isolation is the contract under test:
loopback-only ports, no bind mounts or Docker socket, and every rehearsal
starting empty. The real image is built and checked by hand (plan Phase D).
"""

import json
import os
from pathlib import Path
import subprocess
import tempfile
import unittest

ROOT = Path(__file__).resolve().parents[2]
LAUNCHER = ROOT / "deploy/rehearsal/rehearsal.sh"

FAKE_DOCKER = r'''#!/usr/bin/env python3
import json, os, sys
from pathlib import Path
args = sys.argv[1:]
state = Path(os.environ["FAKE_STATE"])
with open(state / "calls.jsonl", "a", encoding="utf-8") as log:
    log.write(json.dumps(args) + "\n")
container, volume = state / "container", state / "volume"
if args[:2] == ["container", "inspect"]:
    if not container.exists():
        sys.exit(1)
    if "--format" in args:
        print(container.read_text())
elif args[:2] == ["volume", "inspect"]:
    sys.exit(0 if volume.exists() else 1)
elif args[:1] == ["build"]:
    sys.exit(int(os.environ.get("FAKE_BUILD_EXIT", "0")))
elif args[:1] == ["run"]:
    container.write_text("true")
    volume.write_text("")
    sys.exit(int(os.environ.get("FAKE_RUN_EXIT", "0")))
elif args[:1] == ["exec"]:
    if "version" in args:
        print("fake version")
elif args[:2] == ["container", "rm"]:
    container.unlink(missing_ok=True)
elif args[:2] == ["volume", "rm"]:
    volume.unlink(missing_ok=True)
'''


class RehearsalLauncherTests(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.addCleanup(self.temp.cleanup)
        base = Path(self.temp.name)
        self.state = base / "state"
        self.state.mkdir()
        bin_dir = base / "bin"
        bin_dir.mkdir()
        (bin_dir / "docker").write_text(FAKE_DOCKER)
        (bin_dir / "docker").chmod(0o755)
        self.env = {**os.environ, "PATH": f"{bin_dir}:{os.environ['PATH']}", "FAKE_STATE": str(self.state)}

    def launch(self, command, stdin="", **env):
        return subprocess.run(["bash", str(LAUNCHER), command], input=stdin, capture_output=True, text=True,
                              env={**self.env, **env}, timeout=60)

    def calls(self, prefix=()):
        path = self.state / "calls.jsonl"
        records = [json.loads(line) for line in path.read_text().splitlines()] if path.exists() else []
        return [args for args in records if tuple(args[:len(prefix)]) == tuple(prefix)]

    def exists(self):
        return (self.state / "container").exists(), (self.state / "volume").exists()

    def test_start_runs_an_isolated_privileged_host(self):
        completed = self.launch("start")
        self.assertEqual(completed.returncode, 0, completed.stderr)
        build = self.calls(("build",))
        self.assertEqual(len(build), 1)
        self.assertEqual(Path(build[0][-1]), LAUNCHER.parent)

        run = self.calls(("run",))
        self.assertEqual(len(run), 1)
        args = run[0]
        self.assertIn("--privileged", args)
        self.assertEqual(args[args.index("--name") + 1], "sharewise-rehearsal")
        published = [args[index + 1] for index, arg in enumerate(args) if arg in ("--publish", "-p")]
        self.assertEqual(published, ["127.0.0.1:9080:9080", "127.0.0.1:9443:9443"])
        volumes = [args[index + 1] for index, arg in enumerate(args) if arg in ("--volume", "-v")]
        # Only the named Docker data volume: no bind mount of the workspace or a socket.
        self.assertEqual(volumes, ["sharewise-rehearsal-docker:/var/lib/docker"])
        for forbidden in ("--mount", "--env", "-e", "--env-file", "--network", "--net", "--publish-all", "-P"):
            self.assertNotIn(forbidden, args)
        self.assertFalse(any("docker.sock" in arg or str(ROOT) in arg for arg in args))
        self.assertTrue(self.calls(("exec", "sharewise-rehearsal", "docker", "info")))
        self.assertIn("sharewise-rehearsal.internal", completed.stdout)

    def test_start_refuses_an_existing_container_or_volume(self):
        for leftover in ("container", "volume"):
            with self.subTest(leftover=leftover):
                (self.state / "calls.jsonl").unlink(missing_ok=True)
                (self.state / leftover).write_text("false")
                completed = self.launch("start")
                self.assertNotEqual(completed.returncode, 0)
                self.assertIn("already exists", completed.stderr)
                self.assertEqual(self.calls(("build",)) + self.calls(("run",)), [])
                (self.state / leftover).unlink()

    def test_a_failed_start_leaves_nothing_behind(self):
        completed = self.launch("start", FAKE_RUN_EXIT="125")
        self.assertNotEqual(completed.returncode, 0)
        self.assertIn("did not start", completed.stderr)
        self.assertEqual(self.exists(), (False, False))
        self.assertEqual(self.launch("start").returncode, 0)

    def test_destroy_requires_confirmation(self):
        self.assertEqual(self.launch("start").returncode, 0)
        for answer in ("", "n\n", "yes please\n"):
            with self.subTest(answer=answer):
                completed = self.launch("destroy", stdin=answer)
                self.assertNotEqual(completed.returncode, 0)
                self.assertIn("Nothing was removed", completed.stderr)
                self.assertEqual(self.calls(("container", "rm")) + self.calls(("volume", "rm")), [])
                self.assertEqual(self.exists(), (True, True))
        completed = self.launch("destroy", stdin="y\n")
        self.assertEqual(completed.returncode, 0, completed.stderr)
        self.assertEqual(self.calls(("container", "rm")), [["container", "rm", "--force", "--volumes", "sharewise-rehearsal"]])
        self.assertEqual(self.calls(("volume", "rm")), [["volume", "rm", "sharewise-rehearsal-docker"]])
        self.assertEqual(self.exists(), (False, False))

    def test_destroy_without_a_host_does_not_ask(self):
        completed = self.launch("destroy")
        self.assertEqual(completed.returncode, 0, completed.stderr)
        self.assertIn("No rehearsal host exists", completed.stdout)
        self.assertNotIn("[y/N]", completed.stdout)

    def test_shell_requires_a_running_host(self):
        (self.state / "container").write_text("false")
        completed = self.launch("shell")
        self.assertNotEqual(completed.returncode, 0)
        self.assertIn("No running rehearsal host", completed.stderr)
        self.assertEqual(self.calls(("exec",)), [])

    def test_unknown_commands_show_the_usage(self):
        for command in ("restart", ""):
            with self.subTest(command=command):
                completed = self.launch(command)
                self.assertEqual(completed.returncode, 2)
                self.assertIn("Usage:", completed.stderr)
        self.assertEqual(self.calls(), [])


if __name__ == "__main__":
    unittest.main()

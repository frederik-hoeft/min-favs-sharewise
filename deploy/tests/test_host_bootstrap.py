"""Host bootstrap decisions against a temporary host root and fake host tools.

Docker, curl, getent, df and the APT tools are replaced by recording fakes, so
these tests verify the bootstrap's decisions and file effects, not Docker or
GitLab behavior. OpenSSL generates real assets.
"""

import fcntl
import json
import os
from pathlib import Path
import shutil
import stat
import subprocess
import tempfile
import unittest

ROOT = Path(__file__).resolve().parents[2]
BOOTSTRAP = ROOT / "deploy/host/bootstrap-host.sh"
TOKEN = "glpat-TESTtokenAAAA0123456789"
OTHER_TOKEN = "glpat-TESTtokenBBBB9876543210"

FAKE_DOCKER = r'''#!/usr/bin/env python3
import json, os, sys
args = sys.argv[1:]
record = {"args": args,
          "iam_mode": os.environ.get("SHAREWISE_IAM_KEY_MODE"),
          "groups_mode": os.environ.get("SHAREWISE_GROUPS_KEY_MODE")}
with open(os.environ["FAKE_LOG"], "a", encoding="utf-8") as log:
    log.write(json.dumps({"tool": "docker", **record}) + "\n")
if args[:1] == ["version"]:
    print(os.environ.get("FAKE_DOCKER_VERSION", "29.9.0"))
elif args[:2] == ["compose", "version"]:
    print(os.environ.get("FAKE_COMPOSE_VERSION", "5.6.0"))
elif args[:1] == ["info"]:
    print(os.environ["FAKE_DOCKER_ROOT"])
elif args[:1] == ["login"]:
    with open(os.environ["FAKE_LOGIN_STDIN"], "a", encoding="utf-8") as out:
        out.write(sys.stdin.read() + "\n")
    sys.exit(int(os.environ.get("FAKE_LOGIN_EXIT", "0")))
elif "run" in args:
    sys.stdin.read()
'''

FAKE_CURL = r'''#!/usr/bin/env python3
import json, os, sys
args = sys.argv[1:]
config = sys.stdin.read() if "--config" in args else ""
with open(os.environ["FAKE_LOG"], "a", encoding="utf-8") as log:
    log.write(json.dumps({"tool": "curl", "args": args, "config": config}) + "\n")
url = args[-1]
code = json.loads(os.environ.get("FAKE_CURL_CODES", "{}")).get(url, "200")
if "--output" in args:
    target = args[args.index("--output") + 1]
    if target != "/dev/null":
        with open(target, "w", encoding="utf-8") as out:
            out.write("{}")
sys.stdout.write(code)
'''

FAKE_GETENT = r'''#!/usr/bin/env python3
import os, sys
name = sys.argv[2]
if name in os.environ.get("FAKE_UNRESOLVABLE", "").split():
    sys.exit(2)
print(f"192.0.2.10 {name}")
'''

FAKE_DF = r'''#!/usr/bin/env python3
import os
print("Filesystem 1024-blocks Used Available Capacity Mounted on")
print(f"/dev/fake 31457280 1 {os.environ.get('FAKE_FREE_KIB', '20971520')} 1% /")
'''

FAKE_RECORDER = r'''#!/usr/bin/env python3
import json, os, sys
with open(os.environ["FAKE_LOG"], "a", encoding="utf-8") as log:
    log.write(json.dumps({"tool": os.path.basename(sys.argv[0]), "args": sys.argv[1:]}) + "\n")
'''

# Installing unattended-upgrades provides the command, as on a real host.
FAKE_APT_GET = FAKE_RECORDER + r'''
if "install" in sys.argv[1:]:
    target = os.path.join(os.path.dirname(sys.argv[0]), "unattended-upgrade")
    with open(os.path.join(os.path.dirname(sys.argv[0]), "recorder")) as source:
        with open(target, "w") as out:
            out.write(source.read())
    os.chmod(target, 0o755)
'''


@unittest.skipUnless(shutil.which("openssl") and shutil.which("flock"), "OpenSSL and flock are required")
class HostBootstrapTests(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.addCleanup(self.temp.cleanup)
        base = Path(self.temp.name)
        self.host_root = base / "opt-sharewise"
        self.bin = base / "bin"
        self.bin.mkdir()
        self.log = base / "calls.jsonl"
        self.login_stdin = base / "login-stdin"
        self.os_release = base / "os-release"
        self.os_release.write_text('NAME="Ubuntu"\nID=ubuntu\nVERSION_ID="26.04"\n')
        self.apt_conf = base / "apt.conf.d"
        self.apt_conf.mkdir()
        docker_root = base / "docker-root"
        docker_root.mkdir()
        for name, body in (("docker", FAKE_DOCKER), ("curl", FAKE_CURL), ("getent", FAKE_GETENT),
                           ("df", FAKE_DF), ("recorder", FAKE_RECORDER), ("apt-get", FAKE_APT_GET),
                           ("unattended-upgrade", FAKE_RECORDER)):
            path = self.bin / name
            path.write_text(body)
            path.chmod(0o755)
        self.env = {
            "PATH": f"{self.bin}:{os.environ['PATH']}",
            "HOME": str(base),
            "FAKE_LOG": str(self.log),
            "FAKE_LOGIN_STDIN": str(self.login_stdin),
            "FAKE_DOCKER_ROOT": str(docker_root),
            "SHAREWISE_HOST_ROOT": str(self.host_root),
            "SHAREWISE_GITLAB_URL": "https://gitlab.test",
            "SHAREWISE_REGISTRY_HOST": "registry.test",
            "SHAREWISE_OS_RELEASE_FILE": str(self.os_release),
            "SHAREWISE_APT_CONF_DIR": str(self.apt_conf),
        }

    def run_bootstrap(self, *args, stdin="", **env):
        return subprocess.run(["bash", str(BOOTSTRAP), *args], input=stdin, capture_output=True,
                              text=True, env={**self.env, **env}, timeout=120)

    def run_app(self, *extra, stdin=TOKEN + "\n", installation="production",
                host="sharewise.internal", bind="192.168.180.2", **env):
        return self.run_bootstrap("app", "--installation", installation, "--public-host", host,
                                  "--bind-address", bind, *extra, stdin=stdin, **env)

    def calls(self, tool=None):
        if not self.log.exists():
            return []
        records = [json.loads(line) for line in self.log.read_text().splitlines()]
        return [record for record in records if tool is None or record["tool"] == tool]

    def reset_calls(self):
        self.log.unlink(missing_ok=True)

    def config(self):
        return (self.host_root / "config/production.env").read_text()

    def assert_token_hidden(self, *completed):
        for record in self.calls():
            self.assertNotIn(TOKEN, " ".join(record["args"]))
        for result in completed:
            self.assertNotIn(TOKEN, result.stdout + result.stderr)

    def test_app_stage_provisions_once_and_a_second_run_changes_nothing(self):
        first = self.run_app()
        self.assertEqual(first.returncode, 0, first.stderr)
        config = self.config()
        for line in ("COMPOSE_PROJECT_NAME=sharewise", "SHAREWISE_PUBLIC_HOST=sharewise.internal",
                     "SHAREWISE_HTTP_BIND=192.168.180.2", "SHAREWISE_HTTPS_BIND=192.168.180.2",
                     "SHAREWISE_HTTP_PORT=80", "SHAREWISE_HTTPS_PORT=443",
                     "SHAREWISE_IAM_ISSUER=https://sharewise.internal",
                     "SHAREWISE_IAM_ACTIVE_KEY_ID=iam-production-1",
                     "SHAREWISE_GROUPS_ACTIVE_KEY_ID=groups-production-1",
                     "SHAREWISE_IAM_KEY_MODE=require-existing", "SHAREWISE_GROUPS_KEY_MODE=require-existing"):
            self.assertIn(line + "\n", config)
        self.assertNotIn("@", config)

        token_file = self.host_root / "credentials/gitlab-token"
        self.assertEqual(token_file.read_text(), TOKEN)
        for path in (token_file, self.host_root / "config/production.env", self.host_root / "credentials"):
            self.assertEqual(stat.S_IMODE(path.stat().st_mode) & 0o077, 0, path)
        # The token travels only on standard input.
        self.assert_token_hidden(first)
        self.assertIn(TOKEN, self.login_stdin.read_text())
        self.assertTrue(any(f"PRIVATE-TOKEN: {TOKEN}" in record["config"] for record in self.calls("curl")))
        self.assertTrue(any(record["args"][:1] == ["logout"] for record in self.calls("docker")))

        compose_calls = [record for record in self.calls("docker") if record["args"][:1] == ["compose"]
                         and record["args"][1:2] != ["version"]]
        self.assertTrue(compose_calls)
        for record in compose_calls:
            self.assertEqual(record["args"][1:3], ["--env-file", str(self.host_root / "config/production.env")])
        key_runs = [record for record in compose_calls if "run" in record["args"]
                    and any(name.endswith("key-init") for name in record["args"])]
        self.assertEqual([record["iam_mode"] for record in key_runs],
                         ["generate-if-absent"] * 2 + ["require-existing"] * 2)
        self.assertTrue((self.host_root / "state/keys-provisioned").exists())
        self.assertIn("Team members add this hosts-file line: 192.168.180.2 sharewise.internal", first.stdout)
        self.assertRegex(first.stdout, r"TLS certificate SHA-256 fingerprint: ([0-9A-F]{2}:){31}[0-9A-F]{2}\n")

        assets = {path: path.read_bytes() for path in (self.host_root / "assets").rglob("*") if path.is_file()}
        before = (config, token_file.read_bytes(), assets)
        self.reset_calls()
        second = self.run_app(stdin="")
        self.assertEqual(second.returncode, 0, second.stderr)
        self.assertIn("Keeping identical host configuration.", second.stdout)
        self.assertIn("Verified the stored GitLab token.", second.stdout)
        self.assertIn("Verified the Credential Signing CA and both signing leaves.", second.stdout)
        after_assets = {path: path.read_bytes() for path in (self.host_root / "assets").rglob("*") if path.is_file()}
        self.assertEqual((self.config(), token_file.read_bytes(), after_assets), before)
        self.assertNotIn("generate-if-absent", [record["iam_mode"] for record in self.calls("docker")])
        self.assertEqual(self.calls("apt-get"), [])
        self.assert_token_hidden(second)

    def test_rehearsal_configuration_carries_its_port_in_the_origin(self):
        completed = self.run_app("--http-port", "9080", "--https-port", "9443", installation="rehearsal",
                                 host="sharewise-rehearsal.internal", bind="0.0.0.0")
        self.assertEqual(completed.returncode, 0, completed.stderr)
        config = self.config()
        for line in ("COMPOSE_PROJECT_NAME=sharewise-rehearsal", "SHAREWISE_HTTPS_PORT=9443",
                     "SHAREWISE_HTTP_PORT=9080", "SHAREWISE_HTTPS_BIND=0.0.0.0",
                     "SHAREWISE_IAM_ISSUER=https://sharewise-rehearsal.internal:9443",
                     "SHAREWISE_IAM_ACTIVE_KEY_ID=iam-rehearsal-1"):
            self.assertIn(line + "\n", config)
        self.assertIn("hosts-file line: 127.0.0.1 sharewise-rehearsal.internal", completed.stdout)

    def test_invalid_arguments_are_rejected_before_any_host_change(self):
        cases = [
            ("--installation", "staging", "--public-host", "sharewise.internal", "--bind-address", "192.168.180.2"),
            ("--installation", "production", "--public-host", "bad_host", "--bind-address", "192.168.180.2"),
            ("--installation", "production", "--public-host", "a-.internal", "--bind-address", "192.168.180.2"),
            ("--installation", "production", "--public-host", "sharewise.internal", "--bind-address", "192.168.180.256"),
            ("--installation", "production", "--public-host", "sharewise.internal", "--bind-address", "192.168.010.2"),
            ("--installation", "production", "--public-host", "sharewise.internal", "--bind-address", "192.168.180.2",
             "--https-port", "70000"),
            ("--installation", "production", "--public-host", "sharewise.internal", "--bind-address", "192.168.180.2",
             "--http-port", "443"),
            ("--installation", "production", "--public-host", "sharewise.internal"),
        ]
        for args in cases:
            with self.subTest(args=args):
                completed = self.run_bootstrap("app", *args, stdin=TOKEN + "\n")
                self.assertNotEqual(completed.returncode, 0)
                self.assertFalse(self.host_root.exists())
                self.assertEqual(self.calls(), [])
        self.assertEqual(self.run_bootstrap("deploy").returncode, 2)

    def test_a_differing_configuration_is_refused_with_the_changed_keys(self):
        self.assertEqual(self.run_app().returncode, 0)
        before = self.config()
        changed = self.run_app(host="other.internal", stdin="")
        self.assertNotEqual(changed.returncode, 0)
        self.assertIn("SHAREWISE_PUBLIC_HOST", changed.stderr)
        self.assertIn("SHAREWISE_IAM_ISSUER", changed.stderr)
        self.assertNotIn("SHAREWISE_HTTP_PORT", changed.stderr)
        self.assertEqual(self.config(), before)

    def test_a_rejected_token_is_never_stored(self):
        api = "https://gitlab.test/api/v4/projects/min-favs%2Fsharewise"
        for env, message in (({"FAKE_CURL_CODES": json.dumps({api: "401"})}, "rejected the token"),
                             ({"FAKE_CURL_CODES": json.dumps({api: "403"})}, "read_api"),
                             ({"FAKE_LOGIN_EXIT": "1"}, "read_registry")):
            with self.subTest(message=message):
                completed = self.run_app(**env)
                self.assertNotEqual(completed.returncode, 0)
                self.assertIn(message, completed.stderr)
                self.assertFalse((self.host_root / "credentials/gitlab-token").exists())
                self.assertEqual(list((self.host_root / "credentials").iterdir()), [])
                self.assert_token_hidden(completed)
        self.assertNotEqual(self.run_app(stdin="short\n").returncode, 0)

    def test_replace_token_renews_the_stored_token(self):
        self.assertEqual(self.run_app().returncode, 0)
        renewed = self.run_app("--replace-token", stdin=OTHER_TOKEN + "\n")
        self.assertEqual(renewed.returncode, 0, renewed.stderr)
        self.assertEqual((self.host_root / "credentials/gitlab-token").read_text(), OTHER_TOKEN)

    def test_an_unresolvable_gitlab_host_is_reported_as_dns_before_the_token_prompt(self):
        completed = self.run_app(FAKE_UNRESOLVABLE="gitlab.test")
        self.assertNotEqual(completed.returncode, 0)
        self.assertIn("cannot resolve gitlab.test", completed.stderr)
        self.assertIn("DNS", completed.stderr)
        self.assertFalse((self.host_root / "credentials/gitlab-token").exists())

    def test_insufficient_docker_versions_or_disk_space_stop_the_stage(self):
        for env, message in (({"FAKE_DOCKER_VERSION": "24.0.9"}, "Docker Engine 24.0.9"),
                             ({"FAKE_COMPOSE_VERSION": "v2.23.3"}, "Docker Compose 2.23.3"),
                             ({"FAKE_FREE_KIB": "1048576"}, "at least 5 GiB")):
            with self.subTest(message=message):
                completed = self.run_app(**env)
                self.assertNotEqual(completed.returncode, 0)
                self.assertIn(message, completed.stderr)

    def test_a_held_lock_refuses_a_concurrent_run(self):
        lock = self.host_root / "state/lock"
        lock.parent.mkdir(parents=True)
        with lock.open("w") as handle:
            fcntl.flock(handle, fcntl.LOCK_EX)
            completed = self.run_app()
        self.assertNotEqual(completed.returncode, 0)
        self.assertIn("another bootstrap or deployment is running", completed.stderr)
        self.assertEqual(self.calls("docker"), [])

    @unittest.skipIf(os.geteuid() == 0, "the root check is only observable without root")
    def test_the_default_host_root_requires_root(self):
        env = {key: value for key, value in self.env.items() if key != "SHAREWISE_HOST_ROOT"}
        completed = subprocess.run(["bash", str(BOOTSTRAP), "app", "--installation", "production",
                                    "--public-host", "sharewise.internal", "--bind-address", "192.168.180.2"],
                                   input="", capture_output=True, text=True, env=env, timeout=60)
        self.assertNotEqual(completed.returncode, 0)
        self.assertIn("sudo", completed.stderr)
        self.assertEqual(self.calls(), [])

    def test_os_stage_installs_missing_tools_enables_upgrades_and_never_uses_docker(self):
        (self.bin / "unattended-upgrade").unlink()
        first = self.run_bootstrap("os")
        self.assertEqual(first.returncode, 0, first.stderr)
        apt = [record["args"] for record in self.calls("apt-get")]
        self.assertEqual(apt[0], ["update"])
        self.assertIn("unattended-upgrades", apt[1])
        periodic = (self.apt_conf / "20auto-upgrades").read_text()
        self.assertIn('APT::Periodic::Unattended-Upgrade "1";', periodic)
        self.assertEqual(len(self.calls("unattended-upgrade")), 1)
        self.assertEqual(self.calls("docker"), [])

        self.reset_calls()
        second = self.run_bootstrap("os")
        self.assertEqual(second.returncode, 0, second.stderr)
        self.assertEqual([record["args"] for record in self.calls("apt-get")], [["update"]])
        self.assertNotIn("Enabled unattended upgrades", second.stdout)
        self.assertEqual((self.apt_conf / "20auto-upgrades").read_text(), periodic)

    def test_os_stage_refuses_other_distributions(self):
        self.os_release.write_text("ID=debian\n")
        completed = self.run_bootstrap("os")
        self.assertNotEqual(completed.returncode, 0)
        self.assertIn("Ubuntu", completed.stderr)
        self.assertEqual(self.calls(), [])


class HostnameValidationTests(unittest.TestCase):
    def test_public_hostnames_follow_dns_label_rules(self):
        library = ROOT / "deploy/scripts/lib-hostname.sh"
        for host, valid in (("sharewise.internal", True), ("localhost", True), ("a1.b-c.test", True),
                            ("a-.internal", False), ("-a.internal", False), ("a..b", False), ("a.", False),
                            ("a_b.test", False), ("a b", False), ("a/b", False), ("a", False), ("", False)):
            with self.subTest(host=host):
                completed = subprocess.run(["bash", "-c", f'source "{library}"; valid_public_host "$1"', "_", host])
                self.assertEqual(completed.returncode == 0, valid)


if __name__ == "__main__":
    unittest.main()

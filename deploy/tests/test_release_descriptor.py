"""Release descriptor resolution and validation against a local fake GitLab.

The descriptor is the host's trust boundary: these tests cover both release kinds,
pagination, every validated field, GitLab failures and the token's confinement.
"""

import json
import os
from pathlib import Path
import subprocess
import tempfile
import unittest

from fake_gitlab import FakeGitLab, REGISTRY, TOKEN, commit_for, descriptor, digest

TOOL = Path(__file__).resolve().parents[2] / "deploy/scripts/release-descriptor.py"


class ReleaseDescriptorTests(unittest.TestCase):
    def setUp(self):
        self.gitlab = FakeGitLab()
        self.addCleanup(self.gitlab.close)
        self.temp = tempfile.TemporaryDirectory()
        self.addCleanup(self.temp.cleanup)
        self.dir = Path(self.temp.name)
        self.token_file = self.dir / "token"
        self.token_file.write_text(TOKEN)
        self.output = self.dir / "release.json"
        self.env = {**os.environ, "SHAREWISE_GITLAB_URL": self.gitlab.url, "SHAREWISE_REGISTRY_HOST": REGISTRY}

    def tool(self, *args, stdin=None):
        return subprocess.run(["python3", str(TOOL), *args], input=stdin, capture_output=True, text=True,
                              env=self.env, timeout=60)

    def resolve(self, version, *extra):
        return self.tool("resolve", "--version", version, *extra, "--token-file", str(self.token_file),
                         "--output", str(self.output))

    def assert_rejected(self, completed, message):
        self.assertNotEqual(completed.returncode, 0)
        self.assertIn(message, completed.stderr)
        self.assertFalse(self.output.exists())
        self.assertNotIn(TOKEN, completed.stdout + completed.stderr)

    def test_resolves_a_main_release_across_pages_with_the_token_header(self):
        expected = self.gitlab.add_release("0.1.857")
        for iid in (858, 859, 860, 861):
            self.gitlab.add_release(f"0.1.{iid}")
        completed = self.resolve("0.1.857")
        self.assertEqual(completed.returncode, 0, completed.stderr)
        self.assertEqual(json.loads(self.output.read_text()), expected)
        self.assertEqual(self.output.stat().st_mode & 0o777, 0o644)
        pages = [request["path"] for request in self.gitlab.requests if "/pipelines?" in request["path"]]
        self.assertEqual(len(pages), 3)
        self.assertTrue(all("ref=main" in path and "status=success" in path for path in pages))
        self.assertTrue(all(request["token"] == TOKEN for request in self.gitlab.requests))
        self.assertNotIn(TOKEN, completed.stdout + completed.stderr)

    def test_resolves_a_preview_release_from_its_dev_tag(self):
        expected = self.gitlab.add_release("0.1.12-p26cd-1", ref="dev-p26cd-1")
        completed = self.resolve("0.1.12-p26cd-1", "--preview")
        self.assertEqual(completed.returncode, 0, completed.stderr)
        self.assertEqual(json.loads(self.output.read_text()), expected)
        self.assertIn("ref=dev-p26cd-1", self.gitlab.requests[0]["path"])

    def test_the_release_kind_must_match_the_preview_flag_before_any_request(self):
        self.gitlab.add_release("0.1.12-p26cd-1", ref="dev-p26cd-1")
        self.gitlab.add_release("0.1.13")
        self.assert_rejected(self.resolve("0.1.12-p26cd-1"), "pass --preview")
        self.assert_rejected(self.resolve("0.1.13", "--preview"), "omit --preview")
        for invalid in ("0.1.0", "0.1.01", "1.2", "0.1.5-", "0.1.5-Bad", "0.1.5-a--b", "0.1.5-007", "latest"):
            with self.subTest(version=invalid):
                self.assert_rejected(self.resolve(invalid), "invalid")
        self.assertEqual(self.gitlab.requests, [])

    def test_invalid_descriptors_are_rejected(self):
        good = descriptor("0.1.20", 1)
        bad_ref = f"other.test/min-favs/sharewise/backend@sha256:{digest('x')}"
        cases = {
            "names version": {**good, "version": "0.1.21"},
            "pipeline IID": {**good, "pipeline_iid": "21"},
            "invalid commit": {**good, "commit": "ABC"},
            "unexpected fields": {**good, "extra": "1"},
            "exactly the backend and frontend": {**good, "images": {"backend": good["images"]["backend"]}},
            "not a digest reference": {**good, "images": {**good["images"], "backend": {"ref": bad_ref}}},
            "malformed backend": {**good, "images": {**good["images"], "backend": {"ref": 1}}},
            "invalid pipeline ID": {**good, "pipeline_id": "x"},
        }
        for message, body in cases.items():
            with self.subTest(message=message):
                self.gitlab.pipelines.clear()
                self.gitlab.add_release("0.1.20", body=body)
                self.assert_rejected(self.resolve("0.1.20"), message)

    def test_a_descriptor_must_match_its_pipeline(self):
        data = self.gitlab.add_release("0.1.30")
        self.gitlab.pipelines["main"][0]["sha"] = commit_for("other")
        self.assert_rejected(self.resolve("0.1.30"), "does not match its pipeline")
        self.gitlab.pipelines["main"][0]["sha"] = data["commit"]
        self.gitlab.pipelines["main"][0]["id"] += 1
        self.gitlab.jobs[self.gitlab.pipelines["main"][0]["id"]] = self.gitlab.jobs[int(data["pipeline_id"])]
        self.assert_rejected(self.resolve("0.1.30"), "does not match its pipeline")

    def test_gitlab_failures_have_specific_messages(self):
        data = self.gitlab.add_release("0.1.40")
        self.assert_rejected(self.resolve("0.1.41"), "no successful pipeline 41 on main")
        pipeline_id = int(data["pipeline_id"])
        self.gitlab.jobs[pipeline_id] = [{"id": 1, "name": "publish-backend"}]
        self.assert_rejected(self.resolve("0.1.40"), "no successful release-images job")
        self.gitlab.jobs[pipeline_id] = [{"id": 7, "name": "release-images"}]
        self.assert_rejected(self.resolve("0.1.40"), "missing or expired")
        self.gitlab.status["/api/v4"] = 403
        self.assert_rejected(self.resolve("0.1.40"), "read_api")
        self.gitlab.status["/api/v4"] = 401
        self.assert_rejected(self.resolve("0.1.40"), "rejected the token")
        self.gitlab.status.clear()
        self.token_file.write_text("glpat-WRONGtoken0000000000")
        self.assert_rejected(self.resolve("0.1.40"), "rejected the token")
        self.env["SHAREWISE_GITLAB_URL"] = "http://127.0.0.1:9"
        self.assert_rejected(self.resolve("0.1.40"), "no connection")

    def test_the_latest_successful_release_job_is_used(self):
        expected = self.gitlab.add_release("0.1.50", extra_jobs=1)
        completed = self.resolve("0.1.50")
        self.assertEqual(completed.returncode, 0, completed.stderr)
        self.assertEqual(json.loads(self.output.read_text()), expected)

    def test_a_redirect_to_another_origin_does_not_carry_the_token(self):
        storage = FakeGitLab()
        self.addCleanup(storage.close)
        data = self.gitlab.add_release("0.1.60")
        body = json.dumps(data).encode()
        # Object storage serves the artifact without a token, like a presigned URL.
        storage.handle = lambda handler: storage.reply(handler, 200, body)
        job = self.gitlab.jobs[int(data["pipeline_id"])][0]["id"]
        other_origin = storage.url.replace("127.0.0.1", "localhost")
        self.gitlab.artifacts[job] = ("redirect", f"{other_origin}/object")
        completed = self.resolve("0.1.60")
        self.assertEqual(completed.returncode, 0, completed.stderr)
        self.assertEqual(json.loads(self.output.read_text()), data)
        self.assertEqual([request["token"] for request in storage.requests], [None])

    def test_get_and_validate_read_a_stored_descriptor(self):
        data = descriptor("0.1.70-p26cd-2", 5)
        path = self.dir / "stored.json"
        path.write_text(json.dumps(data))
        for field, value in (("version", data["version"]), ("commit", data["commit"]),
                             ("backend", data["images"]["backend"]["ref"]),
                             ("frontend", data["images"]["frontend"]["ref"])):
            completed = self.tool("get", "--file", str(path), field)
            self.assertEqual((completed.returncode, completed.stdout.strip()), (0, value), completed.stderr)
        self.assertEqual(self.tool("validate", "--version", "0.1.70-p26cd-2", "--preview", "--file", str(path)).returncode, 0)
        self.assertNotEqual(self.tool("validate", "--version", "0.1.71-p26cd-2", "--preview", "--file", str(path)).returncode, 0)
        path.write_text(json.dumps({**data, "commit": "0" * 39}))
        self.assertNotEqual(self.tool("get", "--file", str(path), "commit").returncode, 0)


class ComposeCheckTests(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.addCleanup(self.temp.cleanup)
        base = Path(self.temp.name)
        self.data = descriptor("0.1.80", 9)
        self.file = base / "release.json"
        self.file.write_text(json.dumps(self.data))
        self.env_file = base / ".env"
        self.env_file.write_text("COMPOSE_PROJECT_NAME=sharewise\nSHAREWISE_HTTP_BIND=192.168.180.2\n"
                                 "SHAREWISE_HTTP_PORT=80\nSHAREWISE_HTTPS_BIND=192.168.180.2\nSHAREWISE_HTTPS_PORT=443\n")
        self.env = {**os.environ, "SHAREWISE_REGISTRY_HOST": REGISTRY}

    def model(self):
        return {
            "name": "sharewise",
            "services": {
                "backend": {"image": self.data["images"]["backend"]["ref"]},
                "frontend": {"image": self.data["images"]["frontend"]["ref"], "ports": [
                    {"host_ip": "192.168.180.2", "published": "80", "target": 80},
                    {"host_ip": "192.168.180.2", "published": "443", "target": 443}]},
                "postgres": {"image": "sharewise-postgres:local"},
            },
        }

    def check(self, model):
        return subprocess.run(["python3", str(TOOL), "check-compose", "--file", str(self.file),
                               "--env-file", str(self.env_file)], input=json.dumps(model),
                              capture_output=True, text=True, env=self.env, timeout=30)

    def test_a_matching_model_passes(self):
        completed = self.check(self.model())
        self.assertEqual(completed.returncode, 0, completed.stderr)

    def test_mismatching_models_are_rejected(self):
        cases = []
        model = self.model(); model["name"] = "sharewise-p26ab-local"; cases.append((model, "project name"))
        model = self.model(); model["services"]["backend"]["image"] = "sharewise-backend:local"
        cases.append((model, "described backend image"))
        model = self.model(); model["services"]["postgres"]["ports"] = [{"host_ip": "0.0.0.0", "published": "5432", "target": 5432}]
        cases.append((model, "only Nginx may publish"))
        model = self.model(); model["services"]["frontend"]["ports"][1]["host_ip"] = "127.0.0.1"
        cases.append((model, "production-capable"))
        model = self.model(); model["services"]["frontend"]["ports"][0]["published"] = "18080"
        cases.append((model, "production-capable"))
        for model, message in cases:
            with self.subTest(message=message):
                completed = self.check(model)
                self.assertNotEqual(completed.returncode, 0)
                self.assertIn(message, completed.stderr)


if __name__ == "__main__":
    unittest.main()

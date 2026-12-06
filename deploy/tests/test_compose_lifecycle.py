"""Acceptance-stack lifecycle tests with a fake Docker CLI, without Docker."""

import os
from pathlib import Path
import shutil
import subprocess
import tempfile
import unittest


DEPLOY = Path(__file__).resolve().parents[1]
FAKE_DOCKER = r'''#!/bin/sh
# The smoke stack must ignore a local deployment's optional Compose override.
[ "${COMPOSE_FILE:-}" = compose.yaml ] || exit 42
printf '%s\n' "$*" >> "$MOCK_DOCKER_CALLS"
case "$1 $2" in
    "exec id-"*) # Container exec by the Compose service's container ID, as `ps -q` reports it below.
        shift; svc="${1#id-}"; shift; set -- compose exec -T "$svc" "$@" ;;
esac
case "$1 $2" in
    "volume inspect") exit 1 ;; # Fresh test project.
    "volume ls") exit 0 ;;
    "inspect -f")
        if [ "$4" = id-frontend ] && grep -q 'compose.authorization-browser.yaml.*up --build' "$MOCK_DOCKER_CALLS"; then
            if [ "${MOCK_FAILURE:-}" = browser-bindings ]; then ip=0.0.0.0; else ip=127.0.0.1; fi
            printf '{"80/tcp":[{"HostIp":"%s","HostPort":"%s"}],"443/tcp":[{"HostIp":"%s","HostPort":"%s"}]}\n' "$ip" "$SHAREWISE_HTTP_PORT" "$ip" "$SHAREWISE_HTTPS_PORT"
        else echo '{}'; fi
        exit 0 ;;
esac
[ "${1:-}" = compose ] || exit 0
shift
if [ "${1:-}" = -p ]; then shift 2; fi
browser=false
while [ "${1:-}" = -f ]; do
    [ "$2" != compose.authorization-browser.yaml ] || browser=true
    shift 2
done
if [ "${1:-}" = --profile ]; then shift 2; fi
case "${1:-}" in
    config)
        if [ "${2:-}" = --format ]; then
            if [ "$browser" = true ]; then
                if [ "${MOCK_FAILURE:-}" = browser-published ]; then ip=0.0.0.0; else ip=127.0.0.1; fi
                printf '{"services":{"frontend":{"build":{"target":"authorization-browser"},"ports":[{"target":80,"published":"%s","host_ip":"%s"},{"target":443,"published":"%s","host_ip":"%s"}]},"backend":{"build":{"target":"authorization-smoke"}},"postgres":{}}}\n' "$SHAREWISE_HTTP_PORT" "$ip" "$SHAREWISE_HTTPS_PORT" "$ip"
            else
                if [ "${MOCK_FAILURE:-}" = fixture-published ]; then ports='[{"target":443}]'; else ports='[]'; fi
                printf '{"services":{"frontend":{"ports":%s},"backend":{"build":{"target":"authorization-smoke"}},"frontend-e2e":{"networks":{"edge":null}}}}\n' "$ports"
            fi
        fi
        exit 0 ;;
    down) [ "${MOCK_FAILURE:-}" != cleanup ] || exit 37; exit 0 ;;
    up) [ "${MOCK_FAILURE:-}" != startup ] || exit 23; exit 0 ;;
    ps) [ "${2:-}" != -q ] || echo "id-$3"; exit 0 ;;
    run) [ "${MOCK_FAILURE:-}" != frontend-e2e ] || exit 29; cat >/dev/null; exit 0 ;;
    exec) ;;
    *) exit 0 ;;
esac
shift
[ "${1:-}" = -T ] && shift
service="${1:-}"
shift
case "$service" in
    frontend)
        case "$*" in
            *SHAREWISE_HTTPS_PORT*) echo 18443 ;;
            *) echo localhost ;;
        esac ;;
    backend)
        case "$*" in
            *--write-out*http://localhost/example*) echo '308 https://localhost:18443/example' ;;
            *'Host: forged.invalid'*) echo 421 ;;
            *--write-out*https://localhost/invite)
                if [ "${MOCK_FAILURE:-}" = invite-route ]; then echo 404; else echo 200; fi ;;
            *--write-out*) echo 200 ;;
            *https://localhost/api/system/v1/health*)
                if [ "${MOCK_FAILURE:-}" = health ]; then echo '{"status":"DOWN"}';
                else echo '{"status":"UP"}'; fi ;;
        esac ;;
    postgres)
        case "$*" in
            *'SELECT installed_by FROM flyway.flyway_schema_history'*) echo sharewise_migrator ;;
            *'SELECT value FROM identity.p26ab_compose_smoke_marker'*) echo persisted ;;
            *p26ab_forbidden*|*'SELECT * FROM flyway.flyway_schema_history'*) exit 1 ;;
        esac ;;
esac
'''


class ComposeLifecycleTests(unittest.TestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        root = Path(tmp.name)
        self.deploy = root / "deploy"
        scripts = self.deploy / "scripts"
        scripts.mkdir(parents=True)
        for name in ("test-compose.sh", "cleanup.sh", "lib-compose.sh"):
            shutil.copy2(DEPLOY / "scripts" / name, scripts / name)
        importer = scripts / "import-assets.sh"
        importer.write_text("#!/bin/sh\nexit 0\n")
        importer.chmod(0o755)
        # The real disposable smoke exercises IAM and Group HTTP too. Mock only
        # that inner probe here; the lifecycle test concerns Compose cleanup.
        api_smoke = scripts / "api-http-smoke.py"
        api_smoke.write_text(
            "import os, sys\n"
            "assert '--host' in sys.argv and '--port' in sys.argv\n"
            "assert '--issuer' in sys.argv and '--audience' in sys.argv\n"
            "assert os.environ.get('MOCK_FAILURE') != 'api-smoke'\n"
        )
        (self.deploy / ".env").write_text("COMPOSE_PROJECT_NAME=sharewise-p26ab-local\n")
        tls = self.deploy / ".local" / "tls"
        tls.mkdir(parents=True)
        (tls / "fullchain.pem").write_text("public-certificate-fixture")
        self.cli = root / "docker"
        self.cli.write_text(FAKE_DOCKER)
        self.cli.chmod(0o755)
        self.call_log = root / "calls.jsonl"
        self.call_log.write_text("")
        self.env = os.environ | {
            "CONTAINER_CLI": str(self.cli),
            "MOCK_DOCKER_CALLS": str(self.call_log),
        }
        self.env.pop("COMPOSE_PROJECT_NAME", None)
        self.env.pop("SHAREWISE_COMPOSE_TEST_PROJECT", None)

    def run_smoke(self, *args, **env):
        return subprocess.run(
            ["bash", str(self.deploy / "scripts/test-compose.sh"), *args],
            env=self.env | env, text=True, capture_output=True,
        )

    def calls(self):
        return self.call_log.read_text().splitlines()

    def down_calls(self):
        return [args for args in self.calls() if " down " in f" {args} "]

    def test_success_removes_only_disposable_stack_and_volumes(self):
        result = self.run_smoke()
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertIn("and its volumes were removed", result.stdout)
        self.assertTrue(any("run --build --no-deps -T frontend-e2e" in call for call in self.calls()))
        self.assertEqual(self.down_calls(), [
            "compose -p sharewise-p26ab-smoke down --volumes --remove-orphans",
        ])
        self.assertNotIn("sharewise-p26ab-local", " ".join(self.down_calls()))
        self.assertTrue((self.deploy / ".env").exists())
        for path in ("/app/groups", "/app/groups/view", "/invite"):
            self.assertTrue(any(call.endswith("https://localhost" + path) for call in self.calls()))

    def test_smoke_ignores_local_compose_override(self):
        result = self.run_smoke(
            COMPOSE_FILE="compose.yaml:compose.postgres-host.yaml",
            SHAREWISE_POSTGRES_BIND="0.0.0.0",
        )
        self.assertEqual(result.returncode, 0, result.stderr)

    def test_test_cleanup_ignores_local_compose_override(self):
        result = subprocess.run(
            ["bash", str(self.deploy / "scripts/cleanup.sh"), "test", "--yes"],
            env=self.env | {
                "COMPOSE_FILE": "compose.yaml:compose.postgres-host.yaml",
                "SHAREWISE_POSTGRES_BIND": "0.0.0.0",
            },
            capture_output=True, text=True,
        )
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertIn("compose -p sharewise-p26ab-smoke down --volumes --remove-orphans", self.calls())

    def test_keep_retains_successful_stack(self):
        result = self.run_smoke("--keep")
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertIn("retained (--keep)", result.stdout)
        self.assertEqual(self.down_calls(), [])

    def test_browser_publishes_only_after_automated_acceptance_and_retains_stack(self):
        result = self.run_smoke("--browser")
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertIn("Browser fixture retained on loopback only", result.stdout)
        self.assertIn("/app/authorization-smoke", result.stdout)
        calls = self.calls()
        runner = next(i for i, call in enumerate(calls) if "run --build --no-deps -T frontend-e2e" in call)
        browser = next(i for i, call in enumerate(calls) if "compose.authorization-browser.yaml" in call and "up --build" in call)
        self.assertGreater(browser, runner)
        self.assertEqual(self.down_calls(), [])

    def test_browser_is_not_published_if_automated_smoke_fails(self):
        result = self.run_smoke("--browser", MOCK_FAILURE="frontend-e2e")
        self.assertNotEqual(result.returncode, 0)
        self.assertFalse(any("compose.authorization-browser.yaml" in call for call in self.calls()))

    def test_browser_refuses_non_loopback_configuration(self):
        result = self.run_smoke("--browser", MOCK_FAILURE="browser-published")
        self.assertNotEqual(result.returncode, 0)
        self.assertIn("exactly the configured loopback ports", result.stderr)
        self.assertFalse(any("compose.authorization-browser.yaml" in call and "up --build" in call for call in self.calls()))

    def test_browser_stops_proxy_on_unexpected_actual_binding(self):
        result = self.run_smoke("--browser", MOCK_FAILURE="browser-bindings")
        self.assertNotEqual(result.returncode, 0)
        self.assertIn("proxy stopped", result.stderr)
        self.assertTrue(any("compose.authorization-browser.yaml" in call and "stop frontend" in call for call in self.calls()))
        self.assertEqual(self.down_calls(), [])

    def test_failed_acceptance_preserves_diagnostics(self):
        result = self.run_smoke(MOCK_FAILURE="health")
        self.assertNotEqual(result.returncode, 0)
        self.assertIn("preserved for diagnosis", result.stderr)
        self.assertEqual(self.down_calls(), [])

    def test_missing_invitation_route_fails_and_preserves_stack(self):
        result = self.run_smoke(MOCK_FAILURE="invite-route")
        self.assertNotEqual(result.returncode, 0)
        self.assertIn("Expected HTTP 200 for static route /invite; got 404", result.stderr)
        self.assertEqual(self.down_calls(), [])

    def test_api_smoke_failure_preserves_stack(self):
        result = self.run_smoke(MOCK_FAILURE="api-smoke")
        self.assertNotEqual(result.returncode, 0)
        self.assertIn("preserved for diagnosis", result.stderr)
        self.assertEqual(self.down_calls(), [])

    def test_published_fixture_is_rejected_before_fixture_start(self):
        result = self.run_smoke(MOCK_FAILURE="fixture-published")
        self.assertNotEqual(result.returncode, 0)
        self.assertIn("Fixture host ports must be disabled", result.stderr)
        self.assertFalse(any("--force-recreate" in call for call in self.calls()))
        self.assertEqual(self.down_calls(), [])

    def test_private_key_is_not_streamed_to_runner(self):
        (self.deploy / ".local" / "tls" / "fullchain.pem").write_text("-----BEGIN PRIVATE KEY-----")
        result = self.run_smoke()
        self.assertNotEqual(result.returncode, 0)
        self.assertIn("Refusing to send private key material", result.stderr)
        self.assertFalse(any("run --build --no-deps -T frontend-e2e" in call for call in self.calls()))

    def test_frontend_e2e_failure_preserves_stack(self):
        result = self.run_smoke(MOCK_FAILURE="frontend-e2e")
        self.assertNotEqual(result.returncode, 0)
        self.assertIn("preserved for diagnosis", result.stderr)
        self.assertNotIn("Deployed frontend authorization E2E passed.", result.stdout)
        self.assertEqual(self.down_calls(), [])

    def test_startup_failure_does_not_attempt_teardown(self):
        result = self.run_smoke(MOCK_FAILURE="startup")
        self.assertNotEqual(result.returncode, 0)
        self.assertIn("preserved for diagnosis", result.stderr)
        self.assertEqual(self.down_calls(), [])

    def test_cleanup_failure_does_not_report_success(self):
        result = self.run_smoke(MOCK_FAILURE="cleanup")
        self.assertNotEqual(result.returncode, 0)
        self.assertIn("cleanup failed", result.stderr)
        self.assertIn("cleanup was incomplete", result.stderr)
        self.assertNotIn("Deployment acceptance checks passed.", result.stdout)

    def test_custom_disposable_project_is_removed(self):
        result = self.run_smoke(SHAREWISE_COMPOSE_TEST_PROJECT="sharewise-p26ab-smoke2")
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertIn("-p", self.down_calls()[0])
        self.assertIn("sharewise-p26ab-smoke2", self.down_calls()[0])

    def test_non_disposable_name_is_rejected_before_docker(self):
        result = self.run_smoke(SHAREWISE_COMPOSE_TEST_PROJECT="sharewise-p26ab-other")
        self.assertNotEqual(result.returncode, 0)
        self.assertIn("reserved", result.stderr)
        self.assertEqual(self.calls(), [])

    def test_invalid_arguments_do_not_touch_docker(self):
        result = self.run_smoke("--unexpected")
        self.assertEqual(result.returncode, 2)
        self.assertEqual(self.calls(), [])


if __name__ == "__main__":
    unittest.main()

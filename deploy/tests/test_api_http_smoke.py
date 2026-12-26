"""HTTPS smoke orchestration tests without a Docker daemon."""

import contextlib
import importlib.util
import io
import json
import os
from pathlib import Path
from types import SimpleNamespace
import subprocess
import sys
import tempfile
import time
import unittest
from unittest.mock import patch


SCRIPTS = Path(__file__).resolve().parents[1] / "scripts"
sys.path.insert(0, str(SCRIPTS))
from http_smoke import cli as smoke  # noqa: E402
from http_smoke.constants import REFRESH_COOKIE, SMOKE_DISPLAY_NAME  # noqa: E402
from http_smoke import credentials  # noqa: E402
from http_smoke import finance as finance_mod  # noqa: E402
from http_smoke import groups as group_scenarios  # noqa: E402
from http_smoke import http  # noqa: E402
from http_smoke import runtime  # noqa: E402
SESSION_ID = "a7bce821-a603-40aa-9c38-f138e6d1c909"


class FakeIam:
    def __init__(self, *, rotate=True, deny_after_logout=True):
        self.cookie = None
        self.retained_cookie = None
        self.rotate = rotate
        self.deny_after_logout = deny_after_logout
        self.calls = []
        self.cleaned = []
        self.counter = 0

    def compose_exec(self, *args, input_body=None):
        if args[0] == "sh" and any("mktemp -d" in str(arg) for arg in args):
            return "/tmp/fake-smoke-workspace"
        if args[0] == "rm" and args[1] == "-rf":
            return ""
        if args[0] == "mktemp":
            return ("/tmp/fake-retained-cookie" if "retained" in args[1] else "/tmp/fake-smoke-cookie")
        if args[0] == "cp":
            self.retained_cookie = self.cookie
            return ""
        if args[0] == "cat":
            value = self.retained_cookie if args[1] == "/tmp/fake-retained-cookie" else self.cookie
            return (f"#HttpOnly_localhost\tFALSE\t/\tTRUE\t2000000000\t{REFRESH_COOKIE}\t{value}\n"
                    if value is not None else "# Netscape HTTP Cookie File\n")
        if args[:2] == ("rm", "-f"):
            self.cleaned.append(args[2])
            return ""
        raise AssertionError(f"Unexpected command: {args[0]}")

    def curl(self, host, port, cookie_file, path, origin=None, payload=None, csrf=None):
        self.calls.append(path)
        if path == "csrf":
            return 200, {"token": "csrf-smoke"}
        self.counter += 1
        if path in ("register", "login"):
            self.cookie = f"cookie-{self.counter}"
            return (201 if path == "register" else 200), self.auth(f"token-{self.counter}")
        if path == "refresh":
            if cookie_file == "/tmp/fake-retained-cookie":
                assert self.retained_cookie is not None and self.cookie is None
                assert payload == "{}"
                if self.deny_after_logout:
                    return 401, {"code": "refresh_unavailable"}
                return 200, self.auth("unexpected-token")
            if self.cookie is None:
                if self.deny_after_logout:
                    return 401, {"code": "refresh_unavailable"}
                return 200, self.auth("unexpected-token")
            self.assert_binding(payload, SESSION_ID)
            if self.rotate:
                self.cookie = f"cookie-{self.counter}"
            return 200, self.auth(f"token-{self.counter}")
        if path == "logout":
            self.assert_binding(payload, SESSION_ID)
            self.cookie = None
            return 204, None
        raise AssertionError(f"Unexpected IAM operation: {path}")

    @staticmethod
    def assert_binding(payload, expected):
        import json
        assert json.loads(payload) == {"expectedSessionId": expected}

    @staticmethod
    def auth(token):
        return {"accessToken": token, "tokenType": "Bearer", "sessionId": SESSION_ID}


PUBLIC_PEM = "-----BEGIN CERTIFICATE-----\nfixture\n-----END CERTIFICATE-----\n"


class IamHttpSmokeTests(unittest.TestCase):
    def run_smoke(self, fake, fixture_status=404, project="sharewise-local-smoke"):
        with (patch.object(runtime, "compose_exec", side_effect=fake.compose_exec),
              patch.object(smoke, "compose_exec", side_effect=fake.compose_exec),
              patch.object(http, "curl", side_effect=fake.curl),
              patch.object(credentials, "verify_es256", return_value={"sid": SESSION_ID, "sub": SESSION_ID}),
              patch.object(smoke, "exercise_groups") as groups,
              patch.object(smoke, "json_request", return_value=(fixture_status, {})),
              patch.dict(os.environ, {"COMPOSE_PROJECT_NAME": project, "COMPOSE_FILE": "compose.yaml"}),
              patch.object(smoke.subprocess, "run", return_value=SimpleNamespace(stdout=PUBLIC_PEM)),
              patch.object(sys, "argv", ["api-http-smoke.py", "--host", "localhost", "--port", "18443",
                                         "--issuer", "https://localhost:18443", "--audience", "sw-api-v1"])):
            output = io.StringIO()
            try:
                with contextlib.redirect_stdout(output):
                    smoke.main()
            finally:
                self.assertIn("/tmp/fake-smoke-cookie", fake.cleaned)
                if "logout" in fake.calls:
                    self.assertIn("/tmp/fake-retained-cookie", fake.cleaned)
            groups.assert_called_once()
            return output.getvalue()

    def test_registration_login_rotation_logout_and_denied_restoration(self):
        fake = FakeIam()
        output = self.run_smoke(fake)
        self.assertEqual(fake.calls, [
            "csrf", "register", "csrf", "login", "csrf", "refresh", "csrf", "logout", "csrf", "refresh",
        ])
        self.assertIn("refresh rotation, logout", output)
        self.assertNotIn("token-", output)
        self.assertNotIn("cookie-", output)

    def test_production_fixture_route_must_be_absent(self):
        with self.assertRaisesRegex(RuntimeError, "fixture route exposed"):
            self.run_smoke(FakeIam(), fixture_status=200)

    def test_unchanged_cookie_after_refresh_fails(self):
        with self.assertRaisesRegex(RuntimeError, "did not rotate"):
            self.run_smoke(FakeIam(rotate=False))

    def test_refresh_after_logout_must_be_denied(self):
        with self.assertRaisesRegex(RuntimeError, "unexpected result after logout"):
            self.run_smoke(FakeIam(deny_after_logout=False))

    def test_standalone_execution_refuses_non_disposable_project(self):
        for project, compose_file in (("sharewise-local", "compose.yaml"), ("sharewise", "compose.yaml"),
                                      ("sharewise-rehearsal-2", "compose.yaml"), ("", "compose.yaml"),
                                      ("sharewise-rehearsal", "compose.override.yaml")):
            with (self.subTest(project=project, compose_file=compose_file),
                  patch.dict(os.environ, {"COMPOSE_PROJECT_NAME": project, "COMPOSE_FILE": compose_file}, clear=False),
                  patch.object(sys, "argv", ["api-http-smoke.py", "--host", "localhost", "--port", "18443",
                                             "--issuer", "https://localhost:18443", "--audience", "sw-api-v1"]),
                  patch.object(smoke, "compose_exec") as compose):
                with self.assertRaisesRegex(RuntimeError, "disposable Compose project"):
                    smoke.main()
                compose.assert_not_called()

    def test_k3d_host_transport_requires_the_disposable_namespace(self):
        with (patch.dict(os.environ, {"SHAREWISE_SMOKE_TRANSPORT": "host", "SHAREWISE_K3D_SMOKE_NAMESPACE": "sharewise"}, clear=False),
              patch.object(sys, "argv", ["api-http-smoke.py", "--host", "localhost", "--port", "28445",
                                         "--issuer", "https://localhost:28445", "--audience", "sw-api-v1"]),
              patch.object(smoke, "compose_exec") as compose):
            with self.assertRaisesRegex(RuntimeError, "disposable namespace"):
                smoke.main()
            compose.assert_not_called()

    def test_rehearsal_project_is_admitted(self):
        output = self.run_smoke(FakeIam(), project="sharewise-rehearsal")
        self.assertIn("ES256 verification passed", output)

    def test_host_transport_edge_uses_the_public_ca(self):
        with patch.dict(os.environ, {"SHAREWISE_SMOKE_TRANSPORT": "host", "SHAREWISE_SMOKE_CA": "/tmp/ca.pem"}):
            options = http.edge_options("localhost", "28445")
        self.assertIn("--cacert", options)
        self.assertIn("/tmp/ca.pem", options)
        self.assertNotIn("--insecure", options)
        self.assertFalse(any("frontend:443" in item for item in options))

    def test_empty_204_response_is_supported(self):
        with patch.object(runtime, "compose_exec", return_value="\n204") as invoke:
            self.assertEqual(http.curl("localhost", "18443", "/tmp/jar", "logout", payload="{}"), (204, None))
            argv = invoke.call_args.args
            self.assertEqual(argv[argv.index("--write-out") + 1], r"\n%{http_code}")

    def test_cookie_jar_requires_secure_httponly_host_only_cookie(self):
        jar = f"#HttpOnly_localhost\tFALSE\t/\tTRUE\t2000000000\t{REFRESH_COOKIE}\tsecret\n"
        with patch.object(runtime, "compose_exec", return_value=jar):
            self.assertEqual(http.refresh_cookie("/tmp/jar"), "secret")
        with patch.object(runtime, "compose_exec", return_value=jar.replace("\tTRUE\t", "\tFALSE\t")):
            with self.assertRaisesRegex(RuntimeError, "attributes"):
                http.refresh_cookie("/tmp/jar")
        with patch.object(runtime, "compose_exec", return_value=jar + jar):
            with self.assertRaisesRegex(RuntimeError, "duplicate"):
                http.refresh_cookie("/tmp/jar")


OWNER_ID = "a7bce821-a603-40aa-9c38-f138e6d1c901"
GUEST_ID = "a7bce821-a603-40aa-9c38-f138e6d1c902"
GROUP_ID = "a7bce821-a603-40aa-9c38-f138e6d1c903"
INVITATION_ID = "a7bce821-a603-40aa-9c38-f138e6d1c904"
OWNER_MEMBER = "a7bce821-a603-40aa-9c38-f138e6d1c905"
GUEST_MEMBER = "a7bce821-a603-40aa-9c38-f138e6d1c906"
INVITATION_TOKEN = INVITATION_ID + ".fixture-secret"


class GroupHttpSmokeTests(unittest.TestCase):
    def scenario(self):
        name = "Compose smoke group"
        path = f"/groups/{GROUP_ID}"
        workspace = path + "/workspace"
        invitations = path + "/invitations"
        owner = {"id": OWNER_MEMBER, "userId": OWNER_ID, "role": "admin"}
        guest = {"id": GUEST_MEMBER, "userId": GUEST_ID, "role": "member"}
        promoted = guest | {"role": "admin"}
        group = {"id": GROUP_ID, "name": name, "callerRole": "admin", "memberCount": 1}
        issued = {"id": INVITATION_ID, "useCount": 0, "maxUses": 1,
                  "createdAt": "2026-11-25T00:00:00Z", "expiresAt": None}
        hidden = {"code": "group_not_found"}
        # Explicit expectations at the HTTP boundary, not a second implementation of Group policy.
        return [
            ("owner", "POST", "/groups", {"name": name}, 201, group),
            ("owner", "GET", "/groups", None, 200, {"items": [group]}),
            ("guest", "GET", "/groups", None, 200, {"items": []}),
            (None, "GET", workspace, None, 401, {"code": "authentication_required"}),
            ("guest", "GET", workspace, None, 404, hidden),
            ("owner", "POST", invitations, {"maxUses": 1}, 201, {"invitation": issued, "token": INVITATION_TOKEN}),
            ("guest", "POST", "/invitations/preview", {"token": INVITATION_TOKEN}, 200, {"groupName": name}),
            ("guest", "GET", workspace, None, 404, hidden),
            ("guest", "POST", "/invitations/redeem", {"token": INVITATION_TOKEN}, 200, {"groupId": GROUP_ID, "outcome": "joined"}),
            ("owner", "GET", invitations, None, 200, {"items": [issued | {"useCount": 1}]}),
            ("guest", "POST", "/invitations/preview", {"token": INVITATION_TOKEN}, 404, {"code": "group_invitation_unavailable"}),
            ("guest", "GET", invitations, None, 403, {"code": "group_admin_required"}),
            ("guest", "GET", workspace, None, 200, {"group": group | {"callerRole": "member", "memberCount": 2},
                "callerMembershipId": GUEST_MEMBER, "members": [owner, guest]}),
            ("owner", "PUT", path + f"/members/{GUEST_MEMBER}/role", {"role": "admin"}, 204, None),
            ("guest", "DELETE", invitations + f"/{INVITATION_ID}", None, 204, None),
            ("guest", "GET", invitations, None, 200, {"items": []}),
            ("owner", "GET", workspace, None, 200, {"group": group | {"memberCount": 2},
                "callerMembershipId": OWNER_MEMBER, "members": [owner, promoted]}),
            ("owner", "DELETE", path + f"/members/{OWNER_MEMBER}", None, 204, None),
            ("owner", "GET", workspace, None, 404, hidden),
            ("guest", "GET", workspace, None, 200, {"group": group, "callerMembershipId": GUEST_MEMBER,
                "members": [promoted]}),
        ]

    def run_scenario(self, steps):
        calls = iter(steps)

        def request(host, port, bearer, method, path, payload=None):
            self.assertEqual((host, port), ("localhost", "18443"))
            actor, verb, route, body, status, response = next(calls)
            self.assertEqual((bearer, method, path, payload), (actor, verb, route, body))
            return status, response

        with patch.object(http, "group_request", side_effect=request):
            group_scenarios.group_lifecycle("localhost", "18443", "owner", OWNER_ID, "guest", GUEST_ID)
        self.assertIsNone(next(calls, None))

    def test_two_account_lifecycle_uses_live_roles_and_explicit_redemption(self):
        self.run_scenario(self.scenario())

    def test_preview_must_not_grant_membership(self):
        steps = self.scenario()
        steps[7] = (*steps[7][:4], 200, {})
        with self.assertRaisesRegex(RuntimeError, "expected HTTP 404, got 200"):
            self.run_scenario(steps)

    def test_listing_must_not_disclose_invitation_secret(self):
        steps = self.scenario()
        steps[9][5]["items"][0]["token"] = INVITATION_TOKEN
        with self.assertRaisesRegex(RuntimeError, "unexpected fields") as failure:
            self.run_scenario(steps)
        self.assertNotIn(INVITATION_TOKEN, str(failure.exception))

    def test_member_must_not_list_invitations_before_promotion(self):
        steps = self.scenario()
        steps[11] = (*steps[11][:4], 200, {"items": []})
        with self.assertRaisesRegex(RuntimeError, "expected HTTP 403, got 200"):
            self.run_scenario(steps)

    def test_group_request_uses_same_https_edge_without_secrets_in_argv(self):
        with patch.object(runtime, "compose_exec", return_value='{"groupName":"Trip"}\n200') as invoke:
            self.assertEqual(http.group_request("localhost", "18443", "jwt-fixture", "POST",
                "/invitations/preview", {"token": INVITATION_TOKEN}), (200, {"groupName": "Trip"}))
        args = invoke.call_args.args
        config = invoke.call_args.kwargs["input_body"]
        self.assertIn("localhost:18443:frontend:443", args)
        self.assertEqual(args[-1], "https://localhost:18443/api/groups/v1/invitations/preview")
        self.assertEqual(args[args.index("--config") + 1], "-")
        self.assertNotIn("jwt-fixture", " ".join(args))
        self.assertNotIn(INVITATION_TOKEN, " ".join(args))
        self.assertIn('header = "Authorization: Bearer jwt-fixture"', config)
        import json
        encoded_body = next(line.split(" = ", 1)[1] for line in config.splitlines() if line.startswith("data-binary"))
        self.assertEqual(json.loads(json.loads(encoded_body)), {"token": INVITATION_TOKEN})

    def test_malformed_status_diagnostic_does_not_include_response(self):
        with patch.object(runtime, "compose_exec", return_value="\n" + INVITATION_TOKEN):
            with self.assertRaisesRegex(RuntimeError, "invalid HTTP status") as failure:
                http.json_request([], "fixture", None)
            self.assertNotIn(INVITATION_TOKEN, str(failure.exception))

    def test_provisioning_uses_application_role_and_only_validated_user_ids(self):
        with patch.object(runtime, "compose_exec") as invoke:
            group_scenarios.provision_group_users(OWNER_ID, GUEST_ID)
            self.assertEqual(invoke.call_args.kwargs["service"], "postgres")
            self.assertIn("-U sharewise_app", invoke.call_args.args[2])
            self.assertEqual(invoke.call_args.kwargs["input_body"],
                f"INSERT INTO groups.users (id) VALUES ('{OWNER_ID}'), ('{GUEST_ID}') ON CONFLICT DO NOTHING;\n")
            invoke.reset_mock()
            with self.assertRaisesRegex(RuntimeError, "Invalid fixture user ID"):
                group_scenarios.provision_group_users("not-a-uuid")
            invoke.assert_not_called()

    def test_profile_lifecycle_checks_public_projection_and_rename(self):
        name = SMOKE_DISPLAY_NAME
        old = {"profiles": [{"userId": OWNER_ID, "displayName": name},
                            {"userId": GUEST_ID, "displayName": name}]}
        new = {"profiles": [{"userId": OWNER_ID, "displayName": "Smoke participant renamed"},
                            {"userId": GUEST_ID, "displayName": name}]}
        renamed = {"userId": OWNER_ID, "displayName": "Smoke participant renamed"}
        with patch.object(http, "api_request", side_effect=[(401, {}), (200, old), (200, renamed), (200, new)]) as request:
            group_scenarios.profile_lifecycle("localhost", "18443", "owner", OWNER_ID, "guest", GUEST_ID)
            calls = [call.args for call in request.call_args_list]
            self.assertEqual([(call[2], call[3], call[4]) for call in calls], [
                (None, "POST", "/iam/v1/profiles/lookup"),
                ("guest", "POST", "/iam/v1/profiles/lookup"),
                ("owner", "PATCH", "/iam/v1/account"),
                ("guest", "POST", "/iam/v1/profiles/lookup"),
            ])
            self.assertEqual(calls[0][5]["userIds"][:3], [OWNER_ID, GUEST_ID, OWNER_ID])
            self.assertEqual(calls[0][5], calls[1][5])
            self.assertEqual(calls[1][5], calls[3][5])
        leaked = {"profiles": [old["profiles"][0] | {"email": "private@example.invalid"}, old["profiles"][1]]}
        with patch.object(http, "api_request", side_effect=[(401, {}), (200, leaked)]):
            with self.assertRaisesRegex(RuntimeError, "minimal response contract"):
                group_scenarios.profile_lifecycle("localhost", "18443", "owner", OWNER_ID, "guest", GUEST_ID)

    def test_second_account_uses_separate_cookie_jar_and_cleans_up_on_failure(self):
        args = SimpleNamespace(host="localhost", port="18443", issuer="https://localhost:18443", audience="sw-api-v1")
        with (patch.object(runtime, "compose_exec", return_value="/tmp/guest-jar") as compose,
              patch.object(http, "mutate", side_effect=[(201, {}), (204, None)]) as mutate,
              patch.object(credentials, "authenticated_response", return_value=("guest", SESSION_ID, GUEST_ID)),
              patch.object(group_scenarios, "profile_lifecycle") as profiles,
              patch.object(group_scenarios, "provision_group_users") as provision,
              patch.object(http, "refresh_cookie", return_value=None),
              patch.object(group_scenarios, "group_lifecycle") as lifecycle,
              patch.object(finance_mod, "finance_lifecycle") as finance,
              contextlib.redirect_stdout(io.StringIO()) as output):
            group_scenarios.exercise_groups(args, args.issuer, "public.pem", "owner", OWNER_ID)
            profiles.assert_called_once_with("localhost", "18443", "owner", OWNER_ID, "guest", GUEST_ID)
            provision.assert_called_once_with(OWNER_ID, GUEST_ID)
            lifecycle.assert_called_once_with("localhost", "18443", "owner", OWNER_ID, "guest", GUEST_ID)
            finance.assert_called_once_with("localhost", "18443", "owner", OWNER_ID, "guest", GUEST_ID)
            self.assertEqual(mutate.call_args_list[1].args[2:5], ("/tmp/guest-jar", "logout", args.issuer))
            self.assertEqual(compose.call_args_list[-1].args, ("rm", "-f", "/tmp/guest-jar"))
            self.assertNotIn("guest-jar", output.getvalue())
            lifecycle.side_effect = RuntimeError("fixture failure")
            mutate.side_effect = [(201, {})]
            with self.assertRaisesRegex(RuntimeError, "fixture failure"):
                group_scenarios.exercise_groups(args, args.issuer, "public.pem", "owner", OWNER_ID)
            self.assertEqual(compose.call_args_list[-1].args, ("rm", "-f", "/tmp/guest-jar"))

    def test_cutover_account_file_omits_the_password(self):
        source = (SCRIPTS / "http_smoke" / "cli.py").read_text(encoding="utf-8")
        dump = source.split("SHAREWISE_SMOKE_ACCOUNT_FILE", 1)[1].split("attestation_file", 1)[0]
        self.assertIn('"email": extra_email', dump)
        self.assertIn('"groupId": extra_group', dump)
        self.assertIn('"sessionId": extra_session_id', dump)
        self.assertNotIn("password", dump)

    def test_c10_uses_four_distinct_group_scopes_on_the_groups_api(self):
        source = (SCRIPTS / "http_smoke" / "finance.py").read_text(encoding="utf-8")
        host = source.split("if os.environ.get(\"SHAREWISE_SMOKE_TRANSPORT\")", 1)[1]
        self.assertIn('POST", "/groups/v1/groups"', host)
        self.assertIn("C10 did not establish four group scopes", host)
        self.assertIn("C10 attestations did not carry the four distinct group scopes", host)
        self.assertIn("range(4)", host)


LOSSY_DOCKER = r"""#!/bin/sh
# `compose ps -q <service>` names a container; `exec [-i] <id> cmd...` runs cmd here, but drops
# the stdout of every second exec, as Docker Desktop did intermittently.
if [ "$1" = compose ] && [ "$2" = ps ]; then echo container-id; exit 0; fi
[ "$1" = exec ] || exit 1
shift; [ "$1" = -i ] && shift; shift
count=$(($(cat "$LOSSY_COUNTER" 2>/dev/null || echo 0) + 1)); echo "$count" > "$LOSSY_COUNTER"
if [ $((count % 2)) -eq 0 ]; then "$@" > /dev/null; else "$@"; fi
"""


class ContainerExecTests(unittest.TestCase):
    def setUp(self):
        runtime._service_containers.clear()
        self.addCleanup(runtime._service_containers.clear)
        directory = tempfile.TemporaryDirectory()
        self.addCleanup(directory.cleanup)
        self.root = Path(directory.name)
        cli = self.root / "docker"
        cli.write_text(LOSSY_DOCKER)
        cli.chmod(0o755)
        self.env = patch.dict(os.environ, {"CONTAINER_CLI": str(cli), "LOSSY_COUNTER": str(self.root / "count")})
        self.env.start()
        self.addCleanup(self.env.stop)
        self.prefix = patch.object(runtime.secrets, "token_hex", return_value="feed")
        self.prefix.start()
        self.addCleanup(self.prefix.stop)

    def leftovers(self):
        return sorted(Path("/tmp").glob("sharewise-exec-feed*"))

    def test_results_survive_lost_exec_output(self):
        for _ in range(4):
            self.assertEqual(runtime.compose_exec("echo", "hi"), "hi\n")
            self.assertEqual(runtime.compose_exec("sh", "-c", 'cat; printf "\\n201"', input_body='{"secret":"x"}'),
                             '{"secret":"x"}\n201')
        self.assertEqual(self.leftovers(), [])

    def test_failures_are_reported_and_files_removed(self):
        with self.assertRaisesRegex(RuntimeError, "Compose smoke command failed in backend"):
            runtime.compose_exec("false")
        with self.assertRaisesRegex(RuntimeError, "Compose smoke command failed in postgres"):
            runtime.compose_exec("sh", "-c", "cat > /dev/null; exit 3", input_body="SELECT 1;", service="postgres")
        self.assertEqual(self.leftovers(), [])

    def test_an_incomplete_staged_body_is_detected(self):
        with tempfile.TemporaryDirectory() as directory:
            prefix = Path(directory) / "p"
            prefix.with_suffix(".in").write_text("bod")
            subprocess.run(["sh", "-c", runtime.RUN_TO_FILES, "sh", str(prefix), "4", "cat"], check=True)
            self.assertEqual(Path(str(prefix) + ".status").read_text().strip(), "97")
            self.assertFalse(prefix.with_suffix(".in").exists())

    def test_a_missing_service_container_fails_without_running_the_command(self):
        with (patch.object(runtime.subprocess, "run", return_value=SimpleNamespace(returncode=0, stdout="")) as run):
            with self.assertRaisesRegex(RuntimeError, "No running Compose container for backend"):
                runtime.compose_exec("true")
        self.assertEqual(run.call_count, 1)


# `exec` behaves like LOSSY_DOCKER without losses, except for the stages named by $FAKE_MODE:
# "stall-launch" hangs the launching exec before the command runs, "stall-after-launch" runs the
# command and then hangs, "fail-cleanup" makes the removal exec fail, "stall-cleanup" hangs it.
# Every launch is counted in $FAKE_LAUNCHES.
FAKE_DOCKER = r"""#!/bin/sh
if [ "$1" = compose ] && [ "$2" = ps ]; then echo container-id; exit 0; fi
[ "$1" = exec ] || exit 1
shift; [ "$1" = -i ] && shift; shift
case "$3" in
  *'p="$1"'*)
    echo x >> "$FAKE_LAUNCHES"
    [ "$FAKE_MODE" = stall-launch ] && exec sleep 30
    if [ "$FAKE_MODE" = stall-after-launch ]; then "$@"; exec sleep 30; fi ;;
  *'for f;'*)
    [ "$FAKE_MODE" = fail-cleanup ] && exit 1
    [ "$FAKE_MODE" = stall-cleanup ] && exec sleep 30 ;;
esac
exec "$@"
"""


class BoundedExecTests(unittest.TestCase):
    def setUp(self):
        runtime._service_containers.clear()
        self.addCleanup(runtime._service_containers.clear)
        directory = tempfile.TemporaryDirectory()
        self.addCleanup(directory.cleanup)
        self.root = Path(directory.name)
        cli = self.root / "docker"
        cli.write_text(FAKE_DOCKER)
        cli.chmod(0o755)
        self.launches = self.root / "launches"
        for patcher in (patch.dict(os.environ, {"CONTAINER_CLI": str(cli), "FAKE_LAUNCHES": str(self.launches)}),
                        patch.object(runtime.secrets, "token_hex", return_value="bead"),
                        patch.object(runtime, "CLI_TIMEOUT", 1.0)):
            patcher.start()
            self.addCleanup(patcher.stop)

    def mode(self, mode):
        patcher = patch.dict(os.environ, {"FAKE_MODE": mode})
        patcher.start()
        self.addCleanup(patcher.stop)

    def launch_count(self):
        return len(self.launches.read_text().splitlines()) if self.launches.exists() else 0

    def leftovers(self):
        return sorted(Path("/tmp").glob("sharewise-exec-bead*"))

    def test_a_stalled_launch_ends_by_the_deadline_without_relaunching(self):
        self.mode("stall-launch")
        started = time.monotonic()
        with self.assertRaisesRegex(RuntimeError, "could not collect a command result in backend"):
            runtime.compose_exec("echo", "hi", timeout=2.0)
        self.assertLess(time.monotonic() - started, 8)
        self.assertEqual(self.launch_count(), 1)
        self.assertEqual(self.leftovers(), [])

    def test_a_command_whose_launch_stalls_afterwards_is_collected_not_repeated(self):
        self.mode("stall-after-launch")
        self.assertEqual(runtime.compose_exec("sh", "-c", 'cat; printf "\\n201"', input_body='{"secret":"x"}',
                                            timeout=5.0), '{"secret":"x"}\n201')
        self.assertEqual(self.launch_count(), 1)
        self.assertEqual(self.leftovers(), [])

    def test_a_failed_cleanup_fails_an_otherwise_successful_command(self):
        self.mode("fail-cleanup")
        self.addCleanup(lambda: [path.unlink() for path in self.leftovers()])
        with self.assertRaises(RuntimeError) as failure:
            runtime.compose_exec("echo", "secret-value")
        self.assertIn("could not remove its temporary files in backend", str(failure.exception))
        self.assertNotIn("secret-value", str(failure.exception))

    def test_a_stalled_cleanup_is_bounded_and_reported(self):
        self.mode("stall-cleanup")
        self.addCleanup(lambda: [path.unlink() for path in self.leftovers()])
        started = time.monotonic()
        with self.assertRaisesRegex(RuntimeError, "could not remove its temporary files"):
            runtime.compose_exec("echo", "hi")
        self.assertLess(time.monotonic() - started, 8)

    def test_a_cleanup_failure_does_not_mask_the_original_failure(self):
        self.mode("fail-cleanup")
        self.addCleanup(lambda: [path.unlink() for path in self.leftovers()])
        with self.assertRaisesRegex(RuntimeError, "Compose smoke command failed in backend"):
            runtime.compose_exec("false")


class CookieJarCleanupTests(unittest.TestCase):
    def test_every_jar_is_attempted_and_a_failure_is_reported(self):
        removed = []
        def exec_(*args, **_):
            removed.append(args[-1])
            if args[-1] == "first":
                raise RuntimeError("boom")
        with patch.object(runtime, "compose_exec", side_effect=exec_):
            with self.assertRaisesRegex(RuntimeError, "could not remove a cookie jar"):
                runtime.remove_cookie_jars("first", None, "second")
        self.assertEqual(removed, ["first", "second"])

    def test_a_pending_failure_wins(self):
        with patch.object(runtime, "compose_exec", side_effect=RuntimeError("cleanup")):
            with self.assertRaisesRegex(ValueError, "original"):
                try:
                    raise ValueError("original")
                finally:
                    runtime.remove_cookie_jars("jar")

    def test_workspace_cleanup_does_not_mask_the_original_failure(self):
        with patch.object(runtime, "compose_exec", side_effect=RuntimeError("workspace-rm-failed")):
            with self.assertRaisesRegex(ValueError, "original"):
                try:
                    raise ValueError("original")
                finally:
                    runtime.close_workspace("/tmp/fake-smoke-workspace")


class ResultFileTests(unittest.TestCase):
    def setUp(self):
        directory = tempfile.TemporaryDirectory()
        self.addCleanup(directory.cleanup)
        self.prefix = str(Path(directory.name) / "p")

    def read(self):
        return subprocess.run(["sh", "-c", runtime.READ_RESULT, "sh", self.prefix], text=True, capture_output=True)

    def test_legitimately_empty_stdout_is_complete(self):
        subprocess.run(["sh", "-c", runtime.RUN_TO_FILES, "sh", self.prefix, "-1", "true"], check=True)
        read = self.read()
        self.assertEqual(read.returncode, 0)
        self.assertEqual(read.stdout, "0\n" + runtime.RESULT_END)

    def test_missing_output_with_a_success_status_is_incomplete(self):
        Path(self.prefix + ".status").write_text("0\n")
        read = self.read()
        self.assertNotEqual(read.returncode, 0)
        self.assertFalse(read.stdout.endswith(runtime.RESULT_END))

    def test_missing_staged_input_publishes_a_complete_result(self):
        subprocess.run(["sh", "-c", runtime.RUN_TO_FILES, "sh", self.prefix, "4", "touch", self.prefix + ".ran"],
                       check=True)
        self.assertFalse(Path(self.prefix + ".ran").exists())
        self.assertEqual(self.read().stdout, "%d\n%s" % (runtime.INPUT_TRANSFER_INCOMPLETE, runtime.RESULT_END))

    def test_incomplete_staged_input_publishes_a_complete_result(self):
        Path(self.prefix + ".in").write_text("bod")
        subprocess.run(["sh", "-c", runtime.RUN_TO_FILES, "sh", self.prefix, "4", "touch", self.prefix + ".ran"],
                       check=True)
        self.assertFalse(Path(self.prefix + ".ran").exists(), "the command must not run on an incomplete body")
        self.assertFalse(Path(self.prefix + ".in").exists())
        self.assertEqual(self.read().stdout, "%d\n%s" % (runtime.INPUT_TRANSFER_INCOMPLETE, runtime.RESULT_END))


if __name__ == "__main__":
    unittest.main()

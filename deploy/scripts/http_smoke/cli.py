"""Executable IAM smoke entry: workspace, registration and cutover artifacts."""

from __future__ import annotations

import argparse
import json
import os
from pathlib import Path
import secrets
import subprocess

from .constants import CLI_TIMEOUT, DISPOSABLE_PROJECT, SMOKE_DISPLAY_NAME
from .credentials import authenticated_response, canonical_uuid, require
from .groups import exercise_groups, provision_group_users
from .http import api_request, edge_options, json_request, mutate, refresh_cookie
from .runtime import close_workspace, compose_exec, open_workspace, remove_cookie_jars, smoke_mktemp

def main() -> None:
    parser = argparse.ArgumentParser()
    parser.add_argument("--host", required=True)
    parser.add_argument("--port", required=True)
    parser.add_argument("--issuer", required=True)
    parser.add_argument("--audience", required=True)
    args = parser.parse_args()
    # The probe creates permanent accounts and writes groups.users directly, so it runs
    # only on a disposable Compose project, the rehearsal host, or test-k3d.sh's namespace.
    if os.environ.get("SHAREWISE_SMOKE_TRANSPORT") == "host":
        if os.environ.get("SHAREWISE_K3D_SMOKE_NAMESPACE") != "sharewise-smoke":
            raise RuntimeError("Run the API smoke through test-k3d.sh on the disposable namespace")
    elif (not DISPOSABLE_PROJECT.fullmatch(os.environ.get("COMPOSE_PROJECT_NAME", ""))
            or os.environ.get("COMPOSE_FILE") != "compose.yaml"):
        raise RuntimeError("Run the API smoke through test-compose.sh or in the rehearsal, "
                           "on a disposable Compose project")
    workspace = open_workspace()
    cookie_file = None
    retained_cookie_file = None
    try:
        cookie_file = smoke_mktemp("iam-cookie")
        email = f"smoke-{secrets.token_hex(12)}@example.invalid"
        password = secrets.token_urlsafe(32)
        payload = {"email": email, "password": password}
        origin = f"https://{args.host}:{args.port}"
        public_file = os.environ.get("SHAREWISE_SMOKE_IAM_PUBLIC_KEY")
        try:
            if public_file:
                public = Path(public_file).read_text(encoding="utf-8")
            else:
                public = subprocess.run([str(Path(__file__).resolve().parents[1] / "iam-keys.sh"), "export"],
                                        capture_output=True, text=True, check=True, timeout=2 * CLI_TIMEOUT).stdout
        except subprocess.TimeoutExpired:
            raise RuntimeError("IAM public key export did not finish in time") from None
        # The export also runs through the Compose CLI; fail clearly if its output was lost.
        require("-----BEGIN CERTIFICATE-----" in public, "IAM trust-anchor export returned no PEM certificate")
        registered_user_id = None
        for operation, expected in (("register", 201), ("login", 200)):
            status, response = mutate(args.host, args.port, cookie_file, operation, origin, {**payload, "displayName": SMOKE_DISPLAY_NAME} if operation == "register" else payload)
            if status != expected:
                raise RuntimeError("IAM registration/login response was unsuccessful")
            token, session_id, user_id = authenticated_response(response, public, args.issuer, args.audience)
            if registered_user_id is not None and user_id != registered_user_id:
                raise RuntimeError("IAM login returned a different account")
            registered_user_id = user_id

        original_cookie = refresh_cookie(cookie_file)
        if not original_cookie:
            raise RuntimeError("IAM login did not issue a refresh cookie")
        status, refreshed = mutate(args.host, args.port, cookie_file, "refresh", origin,
                                   {"expectedSessionId": session_id})
        if status != 200:
            raise RuntimeError("IAM refresh was unsuccessful")
        renewed_token, renewed_session_id, renewed_user_id = authenticated_response(refreshed, public, args.issuer, args.audience)
        if renewed_session_id != session_id or renewed_user_id != user_id or renewed_token == token:
            raise RuntimeError("IAM refresh did not issue a new JWT for the same session")
        replacement_cookie = refresh_cookie(cookie_file)
        if not replacement_cookie or replacement_cookie == original_cookie:
            raise RuntimeError("IAM refresh did not rotate the cookie")

        if os.environ.get("SHAREWISE_SMOKE_TRANSPORT") == "host":
            over_status, _ = api_request(
                args.host, args.port, renewed_token, "GET", "/groups/v1/groups",
                attestation="A" * 16385)
            require(
                over_status not in (0, 200, 431),
                "Over-budget attestation header did not fail closed at the live edge",
            )
            budget_status, _ = api_request(
                args.host, args.port, renewed_token, "GET", "/groups/v1/groups",
                attestation="A" * 16384)
            require(
                budget_status not in (0, 431),
                "A 16KiB attestation header was dropped by the live proxy",
            )

        # A normal production artifact must not expose the disposable fixture, even to an authenticated caller.
        fixture_status, _ = json_request(edge_options(args.host, args.port) + ["--config", "-"],
            origin + "/api/smoke/v1/effects", f"header = {json.dumps('Authorization: Bearer ' + renewed_token)}\n")
        require(fixture_status == 404, "Disposable fixture route exposed by the production artifact")
        exercise_groups(args, origin, public, renewed_token, user_id)

        # Retain the current credential in a separate private jar so the test
        # verifies server-side revocation, not merely browser cookie removal.
        retained_cookie_file = smoke_mktemp("iam-retained")
        compose_exec("cp", cookie_file, retained_cookie_file)
        status, body = mutate(args.host, args.port, cookie_file, "logout", origin,
                              {"expectedSessionId": session_id})
        if status != 204 or body is not None or refresh_cookie(cookie_file) is not None:
            raise RuntimeError("IAM logout did not clear the refresh cookie")
        status, rejected = mutate(args.host, args.port, retained_cookie_file, "refresh", origin, {})
        if status != 401 or not isinstance(rejected, dict) or rejected.get("code") != "refresh_unavailable":
            raise RuntimeError("IAM refresh succeeded or returned an unexpected result after logout")
        if refresh_cookie(cookie_file) is not None:
            raise RuntimeError("IAM refresh unexpectedly restored a cookie after logout")
        token_file = os.environ.get("SHAREWISE_SMOKE_TOKEN_FILE")
        if token_file:
            extra_email = f"pki-{secrets.token_hex(12)}@example.invalid"
            extra_password = secrets.token_urlsafe(32)
            extra_payload = {"email": extra_email, "password": extra_password, "displayName": SMOKE_DISPLAY_NAME}
            status, extra_registered = mutate(args.host, args.port, cookie_file, "register", origin, extra_payload)
            if status != 201:
                raise RuntimeError("PKI cutover account registration was unsuccessful")
            extra_token, extra_session_id, extra_user_id = authenticated_response(
                extra_registered, public, args.issuer, args.audience)
            token_path = Path(token_file)
            fd = os.open(token_path, os.O_WRONLY | os.O_CREAT | os.O_TRUNC, 0o600)
            with os.fdopen(fd, "w", encoding="utf-8") as out:
                out.write(extra_token)
            provision_group_users(extra_user_id)
            created_status, created = api_request(
                args.host, args.port, extra_token, "POST", "/groups/v1/groups", {"name": "PKI cutover"})
            require(created_status == 201 and isinstance(created, dict), "PKI cutover group was not created")
            extra_group = canonical_uuid(created.get("id"), "PKI cutover group ID")
            att_status, att_body = api_request(
                args.host, args.port, extra_token, "POST", "/groups/v1/domain-principal/attestations",
                {"kind": "membership", "scope": extra_group})
            require(att_status == 200 and isinstance(att_body, dict), "PKI cutover attestation was not issued")
            extra_attestation = att_body.get("attestation")
            require(isinstance(extra_attestation, str) and extra_attestation.count(".") == 2,
                    "PKI cutover attestation is not a compact JWT")
            account_file = os.environ.get("SHAREWISE_SMOKE_ACCOUNT_FILE")
            if account_file:
                account_fd = os.open(account_file, os.O_WRONLY | os.O_CREAT | os.O_TRUNC, 0o600)
                with os.fdopen(account_fd, "w", encoding="utf-8") as out:
                    json.dump({
                        "email": extra_email,
                        "password": extra_password,
                        "groupId": extra_group,
                        "sessionId": extra_session_id,
                    }, out)
            attestation_file = os.environ.get("SHAREWISE_SMOKE_ATTESTATION_FILE")
            if attestation_file:
                att_fd = os.open(attestation_file, os.O_WRONLY | os.O_CREAT | os.O_TRUNC, 0o600)
                with os.fdopen(att_fd, "w", encoding="utf-8") as out:
                    out.write(extra_attestation)
            cookie_out = os.environ.get("SHAREWISE_SMOKE_COOKIE_FILE")
            if cookie_out:
                compose_exec("cp", cookie_file, cookie_out)
                os.chmod(cookie_out, 0o600)
    finally:
        try:
            remove_cookie_jars(retained_cookie_file, cookie_file)
        finally:
            close_workspace(workspace)
    print("IAM HTTPS registration, login, refresh rotation, logout and ES256 verification passed.")


if __name__ == "__main__":
    main()

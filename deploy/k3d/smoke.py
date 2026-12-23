#!/usr/bin/env python3
"""Disposable k3d smoke: published origin plus a private in-cluster fixture."""

from __future__ import annotations

import argparse
import base64
import json
import os
import secrets
import shutil
import subprocess
import sys
import tempfile
import time
from collections.abc import Callable, Sequence
from pathlib import Path

_K3D = Path(__file__).resolve().parent
if str(_K3D) not in sys.path:
    sys.path.insert(0, str(_K3D))

from cluster import ClusterError, execute, progress  # noqa: E402
from pki import (  # noqa: E402
    CERTIFICATE_NAMES,
    MOUNTED_LEAVES,
    SIGNING_CERTIFICATE_NAMES,
    assert_hostname_verified_https,
    replace_namespace_cas,
    wait_reissued_leaves,
)
from runtime import _kubectl, _kubectl_process  # noqa: E402
from disposable import (  # noqa: E402
    DISPOSABLE_NAMESPACE,
    apply_fixture,
    deploy,
    developer_fingerprint,
    export_iam_public_key,
    occupied_namespaces,
    origin_plan,
    refuse_if_occupied,
    run_e2e_job,
    teardown,
    tools_for,
)
from launch import (  # noqa: E402
    APPLICATION_HOST,
    DISPOSABLE_HTTP_PORT,
    DISPOSABLE_HTTPS_PORT,
    DISPOSABLE_IAM_ISSUER,
    LaunchError,
    connect_to,
)


MARKER = "identity.p91c_k3d_smoke_marker"
APP_SECRET = "sharewise.database.app-password"
MIGRATOR_SECRET = "sharewise.database.migrator-password"


LEAKED_FIXTURE_CODES = frozenset({"200", "401", "403"})
UNPUBLISHED_FIXTURE_CODES = frozenset({"404", "503"})


def assert_fixture_unpublished(result: subprocess.CompletedProcess[str]) -> None:
    """The public origin must not serve the private fixture. 404 or 503 is isolation."""
    code = result.stdout.strip()
    if result.returncode != 0 or not code.isdigit() or code == "000":
        raise ClusterError(
            "Fixture isolation probe failed: "
            f"{result.stdout or result.stderr or f'exit {result.returncode}'}"
        )
    if code in LEAKED_FIXTURE_CODES:
        raise ClusterError(
            "Disposable fixture route is reachable through the published application ingress "
            f"(HTTP {code})"
        )
    if code not in UNPUBLISHED_FIXTURE_CODES:
        raise ClusterError(
            f"Expected HTTP 404 or 503 for the unpublished fixture route; got {code}"
        )


def usage() -> str:
    return """Usage: deploy/scripts/test-k3d.sh [--keep]

  (default)  Remove the disposable k3d namespaces and volumes on success.
  --keep     Preserve the disposable stack on success for inspection.

A failed test always preserves its resources for troubleshooting.
The developer namespace is never modified. --browser is not supported;
the private fixture is in-cluster only.
"""


def curl_https(
    url: str,
    *,
    ca: Path,
    extra: list[str] | None = None,
    port: int | None = None,
    config: str | None = None,
) -> subprocess.CompletedProcess[str]:
    argv = [
        "curl", "-q", "--silent", "--show-error", "--max-time", "20",
        "--cacert", str(ca),
        "--connect-to", connect_to(port or DISPOSABLE_HTTPS_PORT),
        *(extra or []),
        url,
    ]
    return subprocess.run(argv, text=True, capture_output=True, check=False, input=config)


def _wait_origin_health(
    ca: Path,
    *,
    timeout: float = 60,
    pause: Callable[[float], None] = time.sleep,
    clock: Callable[[], float] = time.monotonic,
) -> None:
    """Retry HTTPS health until Traefik has the restarted backend."""
    deadline = clock() + timeout
    last = "no health response"
    while clock() < deadline:
        health = curl_https(f"{DISPOSABLE_IAM_ISSUER}/api/system/v1/health", ca=ca)
        if health.returncode == 0 and '"status":"UP"' in health.stdout:
            return
        last = health.stdout.strip() or health.stderr.strip() or f"exit {health.returncode}"
        pause(2)
    raise ClusterError(
        f"Backend did not recover after Credential Signing CA replacement: {last}"
    )


def origin_checks(ca: Path) -> None:
    host = APPLICATION_HOST
    https = DISPOSABLE_HTTPS_PORT
    http = DISPOSABLE_HTTP_PORT
    origin = f"https://{host}:{https}"
    health = curl_https(f"{origin}/api/system/v1/health", ca=ca)
    if health.returncode != 0 or '"status":"UP"' not in health.stdout:
        raise ClusterError(
            f"Unexpected HTTPS API readiness response: {health.stdout or health.stderr}"
        )
    for path in ("/", "/app/groups", "/app/groups/view", "/invite"):
        result = curl_https(
            f"{origin}{path}",
            ca=ca,
            extra=["--output", "/dev/null", "--write-out", "%{http_code}"],
        )
        if result.stdout.strip() != "200":
            raise ClusterError(f"Expected HTTP 200 for static route {path}; got {result.stdout}")
    redirect = subprocess.run(
        [
            "curl", "-q", "--silent", "--output", "/dev/null",
            "--write-out", "%{http_code} %{redirect_url}", "--max-time", "10",
            "--connect-to", connect_to(http),
            f"http://{host}:{http}/example",
        ],
        text=True, capture_output=True, check=False,
    )
    text = redirect.stdout.strip()
    if not text.startswith(("301 ", "308 ")) or f"{origin}/example" not in text:
        raise ClusterError(f"Unexpected HTTP redirect: {text}")
    forged = curl_https(
        f"{origin}/",
        ca=ca,
        extra=["--output", "/dev/null", "--write-out", "%{http_code}", "-H", "Host: forged.invalid"],
    )
    forged_code = forged.stdout.strip()
    if forged.returncode != 0 or not forged_code.isdigit() or forged_code == "000":
        raise ClusterError(
            f"Forged-host probe failed: {forged.stdout or forged.stderr or f'exit {forged.returncode}'}"
        )
    if forged_code in {"200", "301", "302", "308"}:
        raise ClusterError(f"Unrecognized host reached the application: {forged.stdout}")
    budget = curl_https(
        f"{origin}/api/system/v1/health",
        ca=ca,
        extra=[
            "-H", f"X-ShareWise-Size-Probe: {'A' * 32768}",
            "--output", "/dev/null",
            "--write-out", "%{http_code}",
        ],
    )
    if budget.stdout.strip() != "200":
        raise ClusterError(
            "Ingress or server rejected a 32KiB header inside the credential budget "
            f"(HTTP {budget.stdout.strip() or budget.stderr})"
        )
    oversized = curl_https(
        f"{origin}/api/system/v1/health",
        ca=ca,
        extra=[
            "-H", f"X-ShareWise-Size-Probe: {'A' * 65536}",
            "--output", "/dev/null",
            "--write-out", "%{http_code}",
        ],
    )
    oversized_code = oversized.stdout.strip()
    if oversized.returncode == 0 and oversized_code == "200":
        raise ClusterError("A 64KiB header was accepted beyond server.max-http-request-header-size")


def pki_checks(plan: dict[str, object], tools: dict[str, str], ca: Path) -> dict[str, str]:
    wait_reissued_leaves(plan, tools, execute, DISPOSABLE_NAMESPACE)
    denied = _kubectl_process(
        plan,
        tools,
        execute,
        [
            "auth",
            "can-i",
            "get",
            "secret/credential-signing-ca",
            "-n",
            DISPOSABLE_NAMESPACE,
            f"--as=system:serviceaccount:{DISPOSABLE_NAMESPACE}:default",
        ],
    )
    if denied.stdout.strip() != "no":
        raise ClusterError(
            "The workload ServiceAccount can read the Credential Signing CA secret"
        )
    create = _kubectl_process(
        plan,
        tools,
        execute,
        [
            "auth",
            "can-i",
            "create",
            "certificates.cert-manager.io",
            "-n",
            DISPOSABLE_NAMESPACE,
            f"--as=system:serviceaccount:{DISPOSABLE_NAMESPACE}:default",
        ],
    )
    if create.stdout.strip() != "no":
        raise ClusterError("The workload ServiceAccount can create Certificate objects")
    mounts = _kubectl(
        plan,
        tools,
        execute,
        [
            "exec",
            "deploy/backend",
            "-n",
            DISPOSABLE_NAMESPACE,
            "--",
            "sh",
            "-c",
            "test -s /run/iam/private/leaf.pem && test -s /run/iam/private/active.pem "
            "&& test -s /run/iam/public/ca.pem && test ! -e /run/iam/private/ca.key "
            "&& test ! -e /run/groups/private/ca.key && echo ok",
        ],
    ).strip()
    if mounts != "ok":
        raise ClusterError("Backend signing mounts are missing or include CA private material")
    developer_ca = _kubectl(
        plan,
        tools,
        execute,
        [
            "get",
            "configmap",
            "credential-signing-ca",
            "-n",
            str(plan["developer_namespace"]),
            "-o",
            "jsonpath={.data.ca\\.pem}",
        ],
    )
    disposable_ca = _kubectl(
        plan,
        tools,
        execute,
        [
            "get",
            "configmap",
            "credential-signing-ca",
            "-n",
            DISPOSABLE_NAMESPACE,
            "-o",
            "jsonpath={.data.ca\\.pem}",
        ],
    )
    if developer_ca == disposable_ca:
        raise ClusterError("Disposable Credential Signing CA matches the developer CA")
    serial_before = _wait_leaf_serials_stable(plan, tools, SIGNING_CERTIFICATE_NAMES)
    backend_before = _backend_container_identity(plan, tools)
    for name in SIGNING_CERTIFICATE_NAMES:
        _kubectl(
            plan,
            tools,
            execute,
            [
                "patch",
                "certificate",
                name,
                "-n",
                DISPOSABLE_NAMESPACE,
                "--type",
                "merge",
                "-p",
                '{"spec":{"duration":"2h","renewBefore":"1h"}}',
            ],
        )
    deadline = time.monotonic() + 180
    while time.monotonic() < deadline:
        if all(_leaf_serial(plan, tools, name) != serial_before[name] for name in SIGNING_CERTIFICATE_NAMES):
            break
        time.sleep(2)
    else:
        raise ClusterError("Signing leaves did not renew after cert-manager duration patch")
    for name in SIGNING_CERTIFICATE_NAMES:
        _kubectl(
            plan,
            tools,
            execute,
            [
                "patch",
                "certificate",
                name,
                "-n",
                DISPOSABLE_NAMESPACE,
                "--type",
                "merge",
                "-p",
                '{"spec":{"duration":"168h","renewBefore":"48h"}}',
            ],
        )
    wait_reissued_leaves(plan, tools, execute, DISPOSABLE_NAMESPACE, previous_serials=serial_before,
                         names=SIGNING_CERTIFICATE_NAMES)
    _wait_mounted_leaves_match_secrets(plan, tools)
    wait_issued_iam_leaf(plan, tools, ca, "iam-signing")
    _transport_https_fixture(plan, tools)
    return backend_before


def _wait_leaf_serials_stable(
    plan: dict[str, object],
    tools: dict[str, str],
    names: Sequence[str],
    *,
    hold: float = 8,
    timeout: float = 60,
    pause: Callable[[float], None] = time.sleep,
    clock: Callable[[], float] = time.monotonic,
) -> dict[str, str]:
    """Wait until cert-manager stops rewriting signing Secrets, then snapshot serials."""
    deadline = clock() + timeout
    last: dict[str, str] | None = None
    stable_at: float | None = None
    while clock() < deadline:
        current = {name: _leaf_serial(plan, tools, name) for name in names}
        if current == last:
            if stable_at is not None and clock() - stable_at >= hold:
                return current
        else:
            last = current
            stable_at = clock()
        pause(2)
    if last is None:
        raise ClusterError("Signing leaf Secrets were not readable")
    return last


def _wait_mounted_leaves_match_secrets(
    plan: dict[str, object],
    tools: dict[str, str],
    *,
    timeout: float = 120,
    pause: Callable[[float], None] = time.sleep,
    clock: Callable[[], float] = time.monotonic,
) -> None:
    """Wait until kubelet projects rotated Secrets into the backend mounts."""
    deadline = clock() + timeout
    last = "mounted leaves do not match Secrets"
    while clock() < deadline:
        mismatches: list[str] = []
        for name, path in MOUNTED_LEAVES.items():
            mounted = _mounted_leaf_serial(plan, tools, path)
            secret = _leaf_serial(plan, tools, name)
            if mounted != secret:
                mismatches.append(f"{path} {mounted} vs Secret {name} {secret}")
        if not mismatches:
            return
        last = "; ".join(mismatches)
        pause(2)
    raise ClusterError(f"Timed out waiting for backend mounts to match Secrets: {last}")


def _leaf_serial(plan: dict[str, object], tools: dict[str, str], secret: str) -> str:
    leaf_b64 = _kubectl(
        plan,
        tools,
        execute,
        [
            "get",
            "secret",
            secret,
            "-n",
            DISPOSABLE_NAMESPACE,
            "-o",
            "jsonpath={.data.tls\\.crt}",
        ],
    )
    decoded = subprocess.run(
        ["openssl", "x509", "-noout", "-serial"],
        input=base64.b64decode(leaf_b64),
        check=True,
        capture_output=True,
    )
    return decoded.stdout.decode("ascii").strip()


def _mounted_leaf_serial(plan: dict[str, object], tools: dict[str, str], path: str) -> str:
    pem = _kubectl(
        plan,
        tools,
        execute,
        ["exec", "deploy/backend", "-n", DISPOSABLE_NAMESPACE, "--", "cat", path],
    )
    decoded = subprocess.run(
        ["openssl", "x509", "-noout", "-serial"],
        input=pem.encode("utf-8"),
        check=True,
        capture_output=True,
    )
    return decoded.stdout.decode("ascii").strip()


def _secret_pem(plan: dict[str, object], tools: dict[str, str], secret: str, key: str) -> str:
    b64 = _kubectl(
        plan,
        tools,
        execute,
        [
            "get",
            "secret",
            secret,
            "-n",
            DISPOSABLE_NAMESPACE,
            "-o",
            f"jsonpath={{.data.{key}}}",
        ],
    )
    return base64.b64decode(b64).decode("utf-8")


def _configmap_pem(plan: dict[str, object], tools: dict[str, str], name: str) -> str:
    return _kubectl(
        plan,
        tools,
        execute,
        [
            "get",
            "configmap",
            name,
            "-n",
            DISPOSABLE_NAMESPACE,
            "-o",
            "jsonpath={.data.ca\\.pem}",
        ],
    )


def _transport_https_fixture(plan: dict[str, object], tools: dict[str, str], ca_pem: str | None = None) -> None:
    trust = ca_pem if ca_pem is not None else _configmap_pem(plan, tools, "transport-ca")
    cert = _secret_pem(plan, tools, "transport-backend", "tls\\.crt")
    key = _secret_pem(plan, tools, "transport-backend", "tls\\.key")
    assert_hostname_verified_https(trust, cert, key, "backend")


def _jwt_unexpired(token: str, label: str) -> None:
    payload = token.split(".")[1]
    padded = payload + "=" * (-len(payload) % 4)
    claims = json.loads(base64.urlsafe_b64decode(padded))
    exp = claims.get("exp")
    if not isinstance(exp, int) or exp <= time.time():
        raise ClusterError(f"{label} expired before the C12 withdrawal assertion")


def _probe_iam_access_token(ca: Path, *, email: str | None = None, password: str | None = None) -> str:
    origin = DISPOSABLE_IAM_ISSUER
    cookie_fd, cookie_path = tempfile.mkstemp(prefix="sharewise-probe-cookie-")
    body_fd, body_path = tempfile.mkstemp(prefix="sharewise-probe-body-")
    os.close(cookie_fd)
    os.close(body_fd)
    jar = Path(cookie_path)
    body_file = Path(body_path)
    try:
        os.chmod(jar, 0o600)
        os.chmod(body_file, 0o600)
        csrf = curl_https(
            f"{origin}/api/iam/v1/auth/csrf",
            ca=ca,
            extra=["-c", str(jar), "-b", str(jar)],
        )
        if csrf.returncode != 0:
            raise ClusterError(f"IAM CSRF probe failed: {csrf.stderr.strip()}")
        token = json.loads(csrf.stdout)["token"]
        if email is None or password is None:
            path = "register"
            payload = {
                "email": f"probe-{secrets.token_hex(8)}@example.invalid",
                "password": secrets.token_urlsafe(24),
                "displayName": "PKI probe",
            }
        else:
            path = "login"
            payload = {"email": email, "password": password}
        body_file.write_text(json.dumps(payload), encoding="utf-8")
        response = curl_https(
            f"{origin}/api/iam/v1/auth/{path}",
            ca=ca,
            extra=[
                "-c", str(jar), "-b", str(jar),
                "-X", "POST",
                "-H", "Content-Type: application/json",
                "-H", f"Origin: {origin}",
                "-H", f"X-XSRF-TOKEN: {token}",
                "--data-binary", f"@{body_file}",
            ],
        )
        if response.returncode != 0:
            raise ClusterError(f"IAM {path} probe failed: {response.stderr.strip()}")
        access = json.loads(response.stdout).get("accessToken")
        if not isinstance(access, str):
            raise ClusterError(f"IAM {path} probe returned no access token")
        return access
    finally:
        jar.unlink(missing_ok=True)
        body_file.unlink(missing_ok=True)


def wait_issued_iam_leaf(plan: dict[str, object], tools: dict[str, str], ca: Path, secret: str) -> None:
    deadline = time.monotonic() + 180
    last = ""
    expected = ""
    while time.monotonic() < deadline:
        expected = _leaf_serial(plan, tools, secret)
        try:
            token = _probe_iam_access_token(ca)
            last = _jwt_leaf_serial(token)
            if last == expected:
                return
        except (ClusterError, json.JSONDecodeError, KeyError, ValueError, IndexError):
            last = last or "unavailable"
        time.sleep(5)
    raise ClusterError(f"IAM signer did not issue a JWT for the renewed leaf ({last} vs {expected})")


def _jwt_leaf_serial(token: str) -> str:
    header_segment = token.split(".", 1)[0]
    padded = header_segment + "=" * (-len(header_segment) % 4)
    header = json.loads(base64.urlsafe_b64decode(padded))
    der = base64.b64decode(header["x5c"][0])
    decoded = subprocess.run(
        ["openssl", "x509", "-inform", "DER", "-noout", "-serial"],
        input=der,
        check=True,
        capture_output=True,
    )
    return decoded.stdout.decode("ascii").strip()


def _api_json(
    ca: Path,
    method: str,
    path: str,
    token: str,
    *,
    payload: dict[str, object] | None = None,
    attestation: str | None = None,
) -> tuple[int, dict[str, object] | None]:
    origin = DISPOSABLE_IAM_ISSUER
    body_fd, body_path = tempfile.mkstemp(prefix="sharewise-api-body-")
    os.close(body_fd)
    body_file = Path(body_path)
    try:
        os.chmod(body_file, 0o600)
        config = f'header = "Authorization: Bearer {token}"\n'
        extra = ["--config", "-", "--write-out", "\n%{http_code}", "-X", method]
        if attestation is not None:
            config += f'header = "ShareWise-Attestation: {attestation}"\n'
        if payload is not None:
            body_file.write_text(json.dumps(payload), encoding="utf-8")
            extra += [
                "-H", "Content-Type: application/json",
                "--data-binary", f"@{body_file}",
            ]
        result = curl_https(f"{origin}{path}", ca=ca, extra=extra, config=config)
        if result.returncode != 0:
            raise ClusterError(f"{method} {path} failed: {result.stderr.strip()}")
        raw, separator, status = result.stdout.rpartition("\n")
        if not separator or not status.isdigit():
            raise ClusterError(f"{method} {path} returned no HTTP status")
        if not raw.strip():
            return int(status), None
        parsed = json.loads(raw)
        if not isinstance(parsed, dict):
            raise ClusterError(f"{method} {path} returned a non-object JSON body")
        return int(status), parsed
    finally:
        body_file.unlink(missing_ok=True)


def _refresh_iam_access_token(ca: Path, cookie_file: Path, session_id: str) -> str:
    origin = DISPOSABLE_IAM_ISSUER
    body_fd, body_path = tempfile.mkstemp(prefix="sharewise-refresh-body-")
    os.close(body_fd)
    body_file = Path(body_path)
    try:
        os.chmod(body_file, 0o600)
        csrf = curl_https(
            f"{origin}/api/iam/v1/auth/csrf",
            ca=ca,
            extra=["-c", str(cookie_file), "-b", str(cookie_file)],
        )
        if csrf.returncode != 0:
            raise ClusterError(f"IAM CSRF refresh probe failed: {csrf.stderr.strip()}")
        token = json.loads(csrf.stdout)["token"]
        body_file.write_text(json.dumps({"expectedSessionId": session_id}), encoding="utf-8")
        refreshed = curl_https(
            f"{origin}/api/iam/v1/auth/refresh",
            ca=ca,
            extra=[
                "-c", str(cookie_file), "-b", str(cookie_file),
                "-X", "POST",
                "-H", "Content-Type: application/json",
                "-H", f"Origin: {origin}",
                "-H", f"X-XSRF-TOKEN: {token}",
                "--data-binary", f"@{body_file}",
            ],
        )
        if refreshed.returncode != 0:
            raise ClusterError(f"IAM session refresh failed: {refreshed.stderr.strip()}")
        access = json.loads(refreshed.stdout).get("accessToken")
        if not isinstance(access, str):
            raise ClusterError("IAM session refresh returned no access token")
        return access
    finally:
        body_file.unlink(missing_ok=True)


def _issue_group_attestation(ca: Path, access_token: str, group_id: str) -> str:
    status, body = _api_json(
        ca, "POST", "/api/groups/v1/domain-principal/attestations", access_token,
        payload={"kind": "membership", "scope": group_id},
    )
    attestation = body.get("attestation") if isinstance(body, dict) else None
    if status != 200 or not isinstance(attestation, str) or attestation.count(".") != 2:
        raise ClusterError(f"Group attestation issuance failed (HTTP {status})")
    return attestation


def _backend_container_identity(plan: dict[str, object], tools: dict[str, str]) -> dict[str, str]:
    raw = _kubectl(
        plan,
        tools,
        execute,
        [
            "get",
            "pod",
            "-n",
            DISPOSABLE_NAMESPACE,
            "-l",
            "app.kubernetes.io/name=backend",
            "-o",
            "json",
        ],
    )
    document = json.loads(raw)
    items = document.get("items") if isinstance(document, dict) else None
    if not isinstance(items, list) or not items:
        raise ClusterError("Backend pod was not found")
    pod = items[0]
    metadata = pod.get("metadata") if isinstance(pod, dict) else None
    status = pod.get("status") if isinstance(pod, dict) else None
    uid = metadata.get("uid") if isinstance(metadata, dict) else None
    containers = status.get("containerStatuses") if isinstance(status, dict) else None
    if not isinstance(uid, str) or not uid or not isinstance(containers, list) or not containers:
        raise ClusterError("Backend pod identity is incomplete")
    container = containers[0]
    container_id = container.get("containerID") if isinstance(container, dict) else None
    restart_count = container.get("restartCount") if isinstance(container, dict) else None
    if not isinstance(container_id, str) or not container_id or not isinstance(restart_count, int):
        raise ClusterError("Backend container identity is incomplete")
    return {"uid": uid, "containerID": container_id, "restartCount": str(restart_count)}


def _require_backend_container_unchanged(
    plan: dict[str, object],
    tools: dict[str, str],
    before: dict[str, str],
    *,
    after_issuance: str,
) -> None:
    after = _backend_container_identity(plan, tools)
    if after != before:
        raise ClusterError(
            f"Backend container changed during {after_issuance} "
            f"({before} vs {after}); hot-reload proof requires the same container"
        )


def require_reloaded_iam_jwt(plan: dict[str, object], tools: dict[str, str]) -> None:
    token_path = Path(str(plan["state_dir"])) / "smoke-iam-token"
    token = token_path.read_text(encoding="utf-8").strip() if token_path.is_file() else ""
    if not token:
        raise ClusterError("Missing IAM token after API smoke for x5c reload proof")
    jwt_serial = _jwt_leaf_serial(token)
    secret_serial = _leaf_serial(plan, tools, "iam-signing")
    if jwt_serial != secret_serial:
        raise ClusterError(
            "IAM JWT x5c serial does not match the renewed signing Secret "
            f"({jwt_serial} vs {secret_serial})"
        )


def require_reloaded_groups_jwt(plan: dict[str, object], tools: dict[str, str]) -> None:
    token_path = Path(str(plan["state_dir"])) / "smoke-groups-attestation"
    token = token_path.read_text(encoding="utf-8").strip() if token_path.is_file() else ""
    if not token:
        raise ClusterError("Missing Group attestation after API smoke for x5c reload proof")
    jwt_serial = _jwt_leaf_serial(token)
    secret_serial = _leaf_serial(plan, tools, "groups-signing")
    if jwt_serial != secret_serial:
        raise ClusterError(
            "Group attestation x5c serial does not match the renewed signing Secret "
            f"({jwt_serial} vs {secret_serial})"
        )


def pki_replacement_checks(plan: dict[str, object], tools: dict[str, str], ca: Path) -> None:
    old_credential = _configmap_pem(plan, tools, "credential-signing-ca")
    old_transport = _configmap_pem(plan, tools, "transport-ca")
    old_leaf_b64 = _kubectl(
        plan,
        tools,
        execute,
        [
            "get",
            "secret",
            "iam-signing",
            "-n",
            DISPOSABLE_NAMESPACE,
            "-o",
            "jsonpath={.data.tls\\.crt}",
        ],
    )
    state = Path(str(plan["state_dir"]))
    token_path = state / "smoke-iam-token"
    account_path = state / "smoke-iam-account.json"
    attestation_path = state / "smoke-groups-attestation"
    cookie_path = state / "smoke-iam-cookie"
    try:
        old_token = token_path.read_text(encoding="utf-8").strip() if token_path.is_file() else ""
        if not old_token:
            raise ClusterError("Missing pre-replacement IAM token for C12 withdrawal")
        if not account_path.is_file() or not cookie_path.is_file() or not attestation_path.is_file():
            raise ClusterError("Missing pre-replacement session, account or Group attestation for C12")
        account = json.loads(account_path.read_text(encoding="utf-8"))
        group_id = account.get("groupId")
        session_id = account.get("sessionId")
        if not isinstance(group_id, str) or not group_id or not isinstance(session_id, str):
            raise ClusterError("Pre-replacement account file is missing groupId or sessionId")
        current = _refresh_iam_access_token(ca, cookie_path, session_id)
        fresh_attestation = _issue_group_attestation(ca, current, group_id)
        attestation_path.write_text(fresh_attestation, encoding="utf-8")
        _jwt_unexpired(old_token, "Pre-replacement IAM JWT")
        _jwt_unexpired(fresh_attestation, "Pre-replacement Group attestation")
        replace_namespace_cas(plan, tools, execute, DISPOSABLE_NAMESPACE)
        _kubectl(
            plan,
            tools,
            execute,
            ["rollout", "restart", "deployment/backend", "-n", DISPOSABLE_NAMESPACE],
        )
        _kubectl(
            plan,
            tools,
            execute,
            ["rollout", "status", "deployment/backend", "-n", DISPOSABLE_NAMESPACE, "--timeout=180s"],
        )
        new_credential = _configmap_pem(plan, tools, "credential-signing-ca")
        if new_credential == old_credential:
            raise ClusterError("Credential Signing CA was not replaced")
        scratch = Path(tempfile.mkdtemp(prefix="sharewise-c12-"))
        try:
            (scratch / "old-ca.pem").write_text(old_credential, encoding="utf-8")
            (scratch / "new-ca.pem").write_text(new_credential, encoding="utf-8")
            (scratch / "old-leaf.pem").write_bytes(base64.b64decode(old_leaf_b64))
            still_trusted = subprocess.run(
                ["openssl", "verify", "-CAfile", str(scratch / "new-ca.pem"), str(scratch / "old-leaf.pem")],
                check=False,
                capture_output=True,
                text=True,
            )
            if still_trusted.returncode == 0:
                raise ClusterError("Old IAM leaf still verifies against the replacement Credential Signing CA")
            subprocess.run(
                ["openssl", "verify", "-CAfile", str(scratch / "old-ca.pem"), str(scratch / "old-leaf.pem")],
                check=True,
                capture_output=True,
                text=True,
            )
        finally:
            shutil.rmtree(scratch, ignore_errors=True)
        _wait_origin_health(ca)
        _jwt_unexpired(old_token, "Pre-replacement IAM JWT")
        withdrawn_status, withdrawn_body = _api_json(ca, "GET", "/api/groups/v1/groups", old_token)
        _jwt_unexpired(old_token, "Pre-replacement IAM JWT after withdrawal")
        if withdrawn_status != 401:
            raise ClusterError(
                "Pre-replacement IAM JWT was not unauthorized after Credential Signing CA withdrawal "
                f"(HTTP {withdrawn_status})"
            )
        recovered = _refresh_iam_access_token(ca, cookie_path, session_id)
        listing_status, listing = _api_json(ca, "GET", "/api/groups/v1/groups", recovered)
        items = listing.get("items") if isinstance(listing, dict) else None
        if listing_status != 200 or not isinstance(items, list) or not any(
            isinstance(item, dict) and item.get("id") == group_id for item in items
        ):
            raise ClusterError("Pre-replacement group did not survive Credential Signing CA replacement")
        _jwt_unexpired(fresh_attestation, "Pre-replacement Group attestation")
        stale_status, stale_body = _api_json(
            ca, "GET", f"/api/finance/v1/groups/{group_id}/balances", recovered,
            attestation=fresh_attestation,
        )
        _jwt_unexpired(fresh_attestation, "Pre-replacement Group attestation after withdrawal")
        stale_code = stale_body.get("code") if isinstance(stale_body, dict) else None
        if stale_status != 401 or stale_code != "invalid_attestation":
            raise ClusterError(
                "Pre-replacement Group attestation was not unauthorized after Credential Signing CA withdrawal "
                f"(HTTP {stale_status} {stale_code})"
            )
        new_attestation = _issue_group_attestation(ca, recovered, group_id)
        deadline = time.monotonic() + 60
        finance_status = 0
        finance_code = None
        while time.monotonic() < deadline:
            finance_status, finance_body = _api_json(
                ca, "GET", f"/api/finance/v1/groups/{group_id}/balances", recovered,
                attestation=new_attestation,
            )
            finance_code = finance_body.get("code") if isinstance(finance_body, dict) else None
            if finance_status == 200:
                break
            if finance_status == 409 and finance_code == "finance_group_not_ready":
                time.sleep(1)
                continue
            raise ClusterError(
                "Finance did not recover with replacement Group material "
                f"(HTTP {finance_status} {finance_code})"
            )
        else:
            raise ClusterError(
                "Finance did not recover with replacement Group material "
                f"(HTTP {finance_status} {finance_code})"
            )
        _transport_https_fixture(plan, tools)
        try:
            _transport_https_fixture(plan, tools, ca_pem=old_transport)
        except ClusterError as error:
            if "Hostname-verified HTTPS fixture failed" not in str(error):
                raise
        else:
            raise ClusterError("Old Transport CA still verified the replacement Transport leaf")
    finally:
        token_path.unlink(missing_ok=True)
        account_path.unlink(missing_ok=True)
        attestation_path.unlink(missing_ok=True)
        cookie_path.unlink(missing_ok=True)


def postgres_sql(
    plan: dict[str, object],
    tools: dict[str, str],
    role: str,
    secret: str,
    sql: str,
) -> str:
    script = (
        'PGPASSWORD="$(cat "/run/secrets/$1")"; export PGPASSWORD; '
        'exec psql -X -h 127.0.0.1 -U "$2" -d sharewise -v ON_ERROR_STOP=1 -Atc "$3"'
    )
    completed = subprocess.run(
        [
            tools["kubectl"],
            "--kubeconfig",
            str(plan["kubeconfig"]),
            "exec",
            "deploy/postgres",
            "-n",
            DISPOSABLE_NAMESPACE,
            "--",
            "sh",
            "-ec",
            script,
            "sh",
            secret,
            role,
            sql,
        ],
        text=True,
        capture_output=True,
        check=False,
    )
    if completed.returncode != 0:
        raise ClusterError(completed.stderr.strip() or "postgres query failed")
    return completed.stdout.strip()


def postgres_sql_unchecked(
    plan: dict[str, object],
    tools: dict[str, str],
    role: str,
    secret: str,
    sql: str,
) -> int:
    script = (
        'PGPASSWORD="$(cat "/run/secrets/$1")"; export PGPASSWORD; '
        'exec psql -X -h 127.0.0.1 -U "$2" -d sharewise -v ON_ERROR_STOP=1 -Atc "$3"'
    )
    completed = subprocess.run(
        [
            tools["kubectl"],
            "--kubeconfig",
            str(plan["kubeconfig"]),
            "exec",
            "deploy/postgres",
            "-n",
            DISPOSABLE_NAMESPACE,
            "--",
            "sh",
            "-ec",
            script,
            "sh",
            secret,
            role,
            sql,
        ],
        text=True,
        capture_output=True,
        check=False,
    )
    return completed.returncode


def persistence_checks(plan: dict[str, object], tools: dict[str, str], ca: Path) -> None:
    from cluster import _kubectl as kubectl

    installed_by = subprocess.run(
        [
            tools["kubectl"],
            "--kubeconfig",
            str(plan["kubeconfig"]),
            "exec",
            "deploy/postgres",
            "-n",
            DISPOSABLE_NAMESPACE,
            "--",
            "psql", "-X", "-U", "postgres", "-d", "sharewise", "-Atc",
            "SELECT installed_by FROM flyway.flyway_schema_history WHERE success AND version IS NOT NULL LIMIT 1",
        ],
        text=True, capture_output=True, check=False,
    )
    if installed_by.stdout.strip() != "sharewise_migrator":
        raise ClusterError(
            f"Flyway did not run with the migration role (observed: {installed_by.stdout.strip()})"
        )
    postgres_sql(
        plan, tools, "sharewise_migrator", MIGRATOR_SECRET,
        f"CREATE TABLE IF NOT EXISTS {MARKER} (id INTEGER PRIMARY KEY, value TEXT NOT NULL)",
    )
    postgres_sql(
        plan, tools, "sharewise_app", APP_SECRET,
        f"INSERT INTO {MARKER} (id, value) VALUES (1, 'persisted') ON CONFLICT (id) DO UPDATE SET value=EXCLUDED.value",
    )
    if postgres_sql_unchecked(
        plan, tools, "sharewise_app", APP_SECRET,
        "CREATE TABLE identity.p91c_forbidden (id INTEGER)",
    ) == 0:
        raise ClusterError("The application role unexpectedly has schema DDL permission")
    if postgres_sql_unchecked(
        plan, tools, "sharewise_app", APP_SECRET,
        "SELECT * FROM flyway.flyway_schema_history",
    ) == 0:
        raise ClusterError("The application role unexpectedly has Flyway-history access")
    _kubectl(plan, tools, execute, ["rollout", "restart", "deployment/postgres", "-n", DISPOSABLE_NAMESPACE])
    _kubectl(
        plan, tools, execute,
        ["rollout", "status", "deployment/postgres", "-n", DISPOSABLE_NAMESPACE, "--timeout=180s"],
    )
    _kubectl(
        plan, tools, execute,
        ["rollout", "status", "deployment/backend", "-n", DISPOSABLE_NAMESPACE, "--timeout=180s"],
    )
    value = ""
    for _ in range(30):
        try:
            value = postgres_sql(
                plan, tools, "sharewise_app", APP_SECRET,
                f"SELECT value FROM {MARKER} WHERE id=1",
            )
        except ClusterError:
            value = ""
        if value == "persisted":
            break
        time.sleep(2)
    else:
        raise ClusterError("Data did not survive the PostgreSQL restart")
    origin = DISPOSABLE_IAM_ISSUER
    for _ in range(30):
        health = curl_https(f"{origin}/api/system/v1/health", ca=ca)
        if health.returncode == 0 and '"status":"UP"' in health.stdout:
            break
        time.sleep(2)
    else:
        raise ClusterError("Backend did not become ready after the PostgreSQL restart")
    postgres_sql(plan, tools, "sharewise_migrator", MIGRATOR_SECRET, f"DROP TABLE IF EXISTS {MARKER}")


def run_api_smoke(plan: dict[str, object], ca: Path, public_pem: Path) -> None:
    checkout = Path(str(plan["checkout"]))
    script = checkout / "deploy" / "scripts" / "api-http-smoke.py"
    env = {
        **os.environ,
        "SHAREWISE_SMOKE_TRANSPORT": "host",
        "SHAREWISE_K3D_SMOKE_NAMESPACE": DISPOSABLE_NAMESPACE,
        "SHAREWISE_SMOKE_CA": str(ca),
        "SHAREWISE_SMOKE_CONNECT": connect_to(DISPOSABLE_HTTPS_PORT),
        "SHAREWISE_SMOKE_IAM_PUBLIC_KEY": str(public_pem),
        "SHAREWISE_SMOKE_TOKEN_FILE": str(Path(str(plan["state_dir"])) / "smoke-iam-token"),
        "SHAREWISE_SMOKE_ACCOUNT_FILE": str(Path(str(plan["state_dir"])) / "smoke-iam-account.json"),
        "SHAREWISE_SMOKE_ATTESTATION_FILE": str(Path(str(plan["state_dir"])) / "smoke-groups-attestation"),
        "SHAREWISE_SMOKE_COOKIE_FILE": str(Path(str(plan["state_dir"])) / "smoke-iam-cookie"),
        "KUBECONFIG": str(plan["kubeconfig"]),
    }
    completed = subprocess.run(
        [
            sys.executable,
            str(script),
            "--host", APPLICATION_HOST,
            "--port", str(DISPOSABLE_HTTPS_PORT),
            "--issuer", DISPOSABLE_IAM_ISSUER,
            "--audience", "sw-api-v1",
        ],
        env=env,
        check=False,
    )
    if completed.returncode != 0:
        raise ClusterError("API HTTPS smoke failed on the k3d disposable origin")


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(usage=usage(), add_help=False)
    parser.add_argument("--keep", action="store_true")
    parser.add_argument("--browser", action="store_true")
    parser.add_argument("-h", "--help", action="store_true")
    args = parser.parse_args(argv)
    if args.help:
        print(usage())
        return 0
    if args.browser:
        print("test-k3d.sh does not publish a browser fixture; use --keep to inspect the disposable namespaces.", file=sys.stderr)
        return 2
    checkout = Path(__file__).resolve().parents[2]
    document = origin_plan(harness=checkout, sut=checkout)
    environ = os.environ
    keep = args.keep
    created = False
    try:
        tools = tools_for(document, environ)
        refuse_if_occupied(document, tools, execute)
        before = developer_fingerprint(document, tools, execute)
        tag = deploy(document, environ=environ)
        created = True
        ca = Path(str(document["state_dir"])) / "assets" / "tls" / "fullchain.pem"
        progress("Checking the published HTTPS origin")
        origin_checks(ca)
        progress("Checking cert-manager PKI mounts and isolation")
        backend_before = pki_checks(document, tools, ca)
        pem = export_iam_public_key(document, tools, execute)
        public_file = Path(str(document["state_dir"])) / "smoke-iam-public.pem"
        public_file.write_text(pem, encoding="utf-8")
        progress("Running API HTTPS smoke")
        run_api_smoke(document, ca, public_file)
        require_reloaded_iam_jwt(document, tools)
        require_reloaded_groups_jwt(document, tools)
        _require_backend_container_unchanged(
            document, tools, backend_before, after_issuance="renewed IAM and Groups JWT issuance",
        )
        progress("Replacing disposable CAs and proving old trust is withdrawn")
        pki_replacement_checks(document, tools, ca)
        progress("Checking PostgreSQL persistence")
        persistence_checks(document, tools, ca)
        apply_fixture(document, environ=environ, tag=tag)
        fixture = curl_https(
            f"{DISPOSABLE_IAM_ISSUER}/api/smoke/v1/effects",
            ca=ca,
            extra=["--output", "/dev/null", "--write-out", "%{http_code}"],
        )
        assert_fixture_unpublished(fixture)
        run_e2e_job(document, environ=environ, tag=tag, ca_file=ca)
        after = developer_fingerprint(document, tools, execute)
        if before != after:
            raise ClusterError("Disposable smoke mutated the developer namespace")
        print("k3d disposable smoke, private fixture, and developer-stack isolation checks passed.")
        if keep:
            print(
                f"Disposable namespaces {DISPOSABLE_NAMESPACE} and sharewise-smoke-client retained (--keep)."
            )
            return 0
        progress("Removing disposable namespaces")
        teardown(document, environ=environ)
        leftover = occupied_namespaces(document, tools, execute)
        if leftover:
            raise ClusterError(f"Acceptance passed but cleanup left namespaces: {', '.join(leftover)}")
        print("Disposable k3d namespaces and their volumes were removed.")
        return 0
    except (LaunchError, ClusterError) as error:
        print(error, file=sys.stderr)
        if created:
            print(
                "Acceptance did not complete; disposable namespaces are preserved for diagnosis.",
                file=sys.stderr,
            )
        return 1 if isinstance(error, ClusterError) else 2


if __name__ == "__main__":
    sys.exit(main())

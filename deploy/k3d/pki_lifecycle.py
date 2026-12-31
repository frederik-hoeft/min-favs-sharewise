"""Cert-manager PKI lifecycle for disposable k3d smoke (C11/C12)."""

from __future__ import annotations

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
_SCRIPTS = _K3D.parent / "scripts"
if str(_SCRIPTS) not in sys.path:
    sys.path.insert(0, str(_SCRIPTS))

from cluster import ClusterError, execute  # noqa: E402
from disposable import DISPOSABLE_NAMESPACE  # noqa: E402
from launch import APPLICATION_HOST, DISPOSABLE_HTTPS_PORT, DISPOSABLE_IAM_ISSUER  # noqa: E402
from pki import (  # noqa: E402
    CERTIFICATE_NAMES,
    MOUNTED_LEAVES,
    assert_hostname_verified_https,
    replace_namespace_cas,
    wait_reissued_leaves,
)
from runtime import _kubectl, _kubectl_process  # noqa: E402
from http_smoke import http  # noqa: E402


def pki_checks(plan: dict[str, object], tools: dict[str, str], ca: Path) -> dict[str, str]:
    wait_reissued_leaves(plan, tools, execute, DISPOSABLE_NAMESPACE)
    denied = _kubectl_process(
        plan, tools, execute,
        ["auth", "can-i", "get", "secret/credential-signing-ca", "-n", DISPOSABLE_NAMESPACE,
         f"--as=system:serviceaccount:{DISPOSABLE_NAMESPACE}:default"],
    )
    if denied.stdout.strip() != "no":
        raise ClusterError(
            "The workload ServiceAccount can read the Credential Signing CA secret"
        )
    create = _kubectl_process(
        plan, tools, execute,
        ["auth", "can-i", "create", "certificates.cert-manager.io", "-n", DISPOSABLE_NAMESPACE,
         f"--as=system:serviceaccount:{DISPOSABLE_NAMESPACE}:default"],
    )
    if create.stdout.strip() != "no":
        raise ClusterError("The workload ServiceAccount can create Certificate objects")
    mounts = _kubectl(
        plan, tools, execute,
        ["exec", "deploy/backend", "-c", "backend", "-n", DISPOSABLE_NAMESPACE, "--", "sh", "-c",
         "test -s /run/iam/private/leaf.pem && test -s /run/iam/private/active.pem "
         "&& test -s /run/iam/public/ca.pem && test ! -e /run/iam/private/ca.key "
         "&& test ! -e /run/groups/private/ca.key && echo ok"],
    ).strip()
    if mounts != "ok":
        raise ClusterError("Backend signing mounts are missing or include CA private material")
    developer_ca = _kubectl(
        plan, tools, execute,
        ["get", "configmap", "credential-signing-ca", "-n", str(plan["developer_namespace"]),
         "-o", "jsonpath={.data.ca\\.pem}"],
    )
    disposable_ca = _configmap_pem(plan, tools, "credential-signing-ca")
    if developer_ca == disposable_ca:
        raise ClusterError("Disposable Credential Signing CA matches the developer CA")
    backend_before = _backend_container_identity(plan, tools)
    renew_leaves(plan, tools, CERTIFICATE_NAMES)
    _wait_mounted_leaves_match_secrets(plan, tools)
    _wait_served_transport_leaf(plan, tools)
    wait_issued_iam_leaf(plan, tools, "iam-signing")
    _transport_https_fixture(plan, tools)
    return backend_before


def renew_leaves(plan: dict[str, object], tools: dict[str, str], names: Sequence[str]) -> None:
    """Make cert-manager reissue leaves by shortening their lifetime for a moment."""
    serial_before = _wait_leaf_serials_stable(plan, tools, names)
    lifetimes = {}
    for name in names:
        spec = json.loads(_kubectl(
            plan, tools, execute, ["get", "certificate", name, "-n", DISPOSABLE_NAMESPACE, "-o", "json"]))["spec"]
        lifetimes[name] = {key: spec.get(key) for key in ("duration", "renewBefore")}
    for name in names:
        _kubectl(
            plan, tools, execute,
            ["patch", "certificate", name, "-n", DISPOSABLE_NAMESPACE, "--type", "merge",
             "-p", '{"spec":{"duration":"2h","renewBefore":"1h"}}'],
        )
    deadline = time.monotonic() + 180
    while time.monotonic() < deadline:
        if all(_leaf_serial(plan, tools, name) != serial_before[name] for name in names):
            break
        time.sleep(2)
    else:
        raise ClusterError("Leaves did not renew after cert-manager duration patch")
    for name, lifetime in lifetimes.items():
        _kubectl(
            plan, tools, execute,
            ["patch", "certificate", name, "-n", DISPOSABLE_NAMESPACE, "--type", "merge",
             "-p", json.dumps({"spec": lifetime})],
        )
    wait_reissued_leaves(plan, tools, execute, DISPOSABLE_NAMESPACE, previous_serials=serial_before, names=names)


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


def _wait_served_transport_leaf(
    plan: dict[str, object],
    tools: dict[str, str],
    *,
    timeout: float = 180,
    pause: Callable[[float], None] = time.sleep,
    clock: Callable[[], float] = time.monotonic,
) -> None:
    """The running backend must serve the renewed leaf on its internal HTTPS port."""
    deadline = clock() + timeout
    while True:
        served = _serial(_kubectl(
            plan, tools, execute,
            ["exec", "deploy/backend", "-c", "backend", "-n", DISPOSABLE_NAMESPACE, "--",
             # Only the presented certificate matters here; clients verify it in the broker journey.
             "curl", "-q", "--silent", "--insecure", "--max-time", "10", "--output", "/dev/null",
             "--write-out", "%{certs}", "https://127.0.0.1:8443/api/system/v1/health"],
        ).encode("utf-8"))
        secret = _leaf_serial(plan, tools, "transport-backend")
        if served == secret:
            return
        if clock() >= deadline:
            raise ClusterError(f"Backend still serves transport leaf {served} instead of {secret}")
        pause(3)


def _serial(pem: bytes) -> str:
    decoded = subprocess.run(
        ["openssl", "x509", "-noout", "-serial"], input=pem, check=False, capture_output=True,
    )
    if decoded.returncode != 0:
        raise ClusterError("Expected a PEM certificate")
    return decoded.stdout.decode("ascii").strip()


def _leaf_serial(plan: dict[str, object], tools: dict[str, str], secret: str) -> str:
    leaf_b64 = _kubectl(
        plan, tools, execute,
        ["get", "secret", secret, "-n", DISPOSABLE_NAMESPACE, "-o", "jsonpath={.data.tls\\.crt}"],
    )
    return _serial(base64.b64decode(leaf_b64))


def _mounted_leaf_serial(plan: dict[str, object], tools: dict[str, str], path: str) -> str:
    pem = _kubectl(
        plan, tools, execute,
        ["exec", "deploy/backend", "-c", "backend", "-n", DISPOSABLE_NAMESPACE, "--", "cat", path],
    )
    return _serial(pem.encode("utf-8"))


def _secret_pem(plan: dict[str, object], tools: dict[str, str], secret: str, key: str) -> str:
    b64 = _kubectl(
        plan, tools, execute,
        ["get", "secret", secret, "-n", DISPOSABLE_NAMESPACE, "-o", f"jsonpath={{.data.{key}}}"],
    )
    return base64.b64decode(b64).decode("utf-8")


def _configmap_pem(plan: dict[str, object], tools: dict[str, str], name: str) -> str:
    return _kubectl(
        plan, tools, execute,
        ["get", "configmap", name, "-n", DISPOSABLE_NAMESPACE, "-o", "jsonpath={.data.ca\\.pem}"],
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


def _host_port() -> tuple[str, str]:
    return APPLICATION_HOST, str(DISPOSABLE_HTTPS_PORT)


def _edge_request(method: str, path: str, token: str, *, payload: dict[str, object] | None = None,
                  attestation: str | None = None) -> tuple[int, dict[str, object] | None]:
    host, port = _host_port()
    try:
        return http.api_request(host, port, token, method, path, payload, attestation)
    except RuntimeError as error:
        raise ClusterError(str(error)) from error


def _edge_mutate(cookie_file: str, operation: str, body: dict[str, object]) -> tuple[int, dict[str, object] | None]:
    host, port = _host_port()
    try:
        return http.mutate(host, port, cookie_file, operation, DISPOSABLE_IAM_ISSUER, body)
    except RuntimeError as error:
        raise ClusterError(str(error)) from error


def wait_issued_iam_leaf(plan: dict[str, object], tools: dict[str, str], secret: str) -> None:
    deadline = time.monotonic() + 180
    last = ""
    expected = ""
    while time.monotonic() < deadline:
        expected = _leaf_serial(plan, tools, secret)
        try:
            token = _probe_iam_access_token()
            last = _jwt_leaf_serial(token)
            if last == expected:
                return
        except (ClusterError, RuntimeError, json.JSONDecodeError, KeyError, ValueError, IndexError):
            last = last or "unavailable"
        time.sleep(5)
    raise ClusterError(f"IAM signer did not issue a JWT for the renewed leaf ({last} vs {expected})")


def _probe_iam_access_token() -> str:
    handle, cookie = tempfile.mkstemp(prefix="sharewise-pki-probe-")
    os.close(handle)
    os.chmod(cookie, 0o600)
    try:
        status, body = _edge_mutate(
            cookie, "register",
            {
                "email": f"probe-{secrets.token_hex(8)}@example.invalid",
                "password": secrets.token_urlsafe(24),
                "displayName": "PKI probe",
            },
        )
        if status not in (200, 201) or not isinstance(body, dict):
            raise ClusterError(f"IAM register probe failed (HTTP {status})")
        access = body.get("accessToken")
        if not isinstance(access, str):
            raise ClusterError("IAM register probe returned no access token")
        return access
    finally:
        Path(cookie).unlink(missing_ok=True)


def _refresh_iam_access_token(cookie_file: Path, session_id: str) -> str:
    status, body = _edge_mutate(
        str(cookie_file), "refresh", {"expectedSessionId": session_id},
    )
    if status != 200 or not isinstance(body, dict):
        raise ClusterError(f"IAM session refresh failed (HTTP {status})")
    access = body.get("accessToken")
    if not isinstance(access, str):
        raise ClusterError("IAM session refresh returned no access token")
    return access


def _issue_group_attestation(access_token: str, group_id: str) -> str:
    status, body = _edge_request(
        "POST", "/groups/v1/domain-principal/attestations", access_token,
        payload={"kind": "membership", "scope": group_id},
    )
    attestation = body.get("attestation") if isinstance(body, dict) else None
    if status != 200 or not isinstance(attestation, str) or attestation.count(".") != 2:
        raise ClusterError(f"Group attestation issuance failed (HTTP {status})")
    return attestation


def _backend_container_identity(plan: dict[str, object], tools: dict[str, str]) -> dict[str, str]:
    raw = _kubectl(
        plan, tools, execute,
        ["get", "pod", "-n", DISPOSABLE_NAMESPACE, "-l", "app.kubernetes.io/name=backend", "-o", "json"],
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


def require_reloaded_iam_jwt(plan: dict[str, object], tools: dict[str, str], token_path: Path) -> None:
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


def require_reloaded_groups_jwt(plan: dict[str, object], tools: dict[str, str], token_path: Path) -> None:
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


def pki_replacement_checks(
    plan: dict[str, object],
    tools: dict[str, str],
    ca: Path,
    *,
    token_path: Path,
    account_path: Path,
    attestation_path: Path,
    cookie_path: Path,
    wait_origin_health: Callable[[Path], None],
) -> None:
    old_credential = _configmap_pem(plan, tools, "credential-signing-ca")
    old_transport = _configmap_pem(plan, tools, "transport-ca")
    old_leaf_b64 = _kubectl(
        plan, tools, execute,
        ["get", "secret", "iam-signing", "-n", DISPOSABLE_NAMESPACE, "-o", "jsonpath={.data.tls\\.crt}"],
    )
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
    current = _refresh_iam_access_token(cookie_path, session_id)
    fresh_attestation = _issue_group_attestation(current, group_id)
    attestation_path.write_text(fresh_attestation, encoding="utf-8")
    _jwt_unexpired(old_token, "Pre-replacement IAM JWT")
    _jwt_unexpired(fresh_attestation, "Pre-replacement Group attestation")
    replace_namespace_cas(plan, tools, execute, DISPOSABLE_NAMESPACE)
    # Both read trust anchors only at startup.
    for workload in ("deployment/backend", "deployment/finance-messaging-gateway"):
        _kubectl(plan, tools, execute, ["rollout", "restart", workload, "-n", DISPOSABLE_NAMESPACE])
    for workload in ("deployment/backend", "deployment/finance-messaging-gateway"):
        _kubectl(
            plan, tools, execute,
            ["rollout", "status", workload, "-n", DISPOSABLE_NAMESPACE, "--timeout=180s"],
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
            check=False, capture_output=True, text=True,
        )
        if still_trusted.returncode == 0:
            raise ClusterError("Old IAM leaf still verifies against the replacement Credential Signing CA")
        subprocess.run(
            ["openssl", "verify", "-CAfile", str(scratch / "old-ca.pem"), str(scratch / "old-leaf.pem")],
            check=True, capture_output=True, text=True,
        )
    finally:
        shutil.rmtree(scratch, ignore_errors=True)
    wait_origin_health(ca)
    _jwt_unexpired(old_token, "Pre-replacement IAM JWT")
    withdrawn_status, withdrawn_body = _edge_request("GET", "/groups/v1/groups", old_token)
    _jwt_unexpired(old_token, "Pre-replacement IAM JWT after withdrawal")
    if withdrawn_status != 401:
        raise ClusterError(
            "Pre-replacement IAM JWT was not unauthorized after Credential Signing CA withdrawal "
            f"(HTTP {withdrawn_status})"
        )
    recovered = _refresh_iam_access_token(cookie_path, session_id)
    listing_status, listing = _edge_request("GET", "/groups/v1/groups", recovered)
    items = listing.get("items") if isinstance(listing, dict) else None
    if listing_status != 200 or not isinstance(items, list) or not any(
        isinstance(item, dict) and item.get("id") == group_id for item in items
    ):
        raise ClusterError("Pre-replacement group did not survive Credential Signing CA replacement")
    _jwt_unexpired(fresh_attestation, "Pre-replacement Group attestation")
    stale_status, stale_body = _edge_request(
        "GET", f"/finance/v1/groups/{group_id}/balances", recovered,
        attestation=fresh_attestation,
    )
    _jwt_unexpired(fresh_attestation, "Pre-replacement Group attestation after withdrawal")
    stale_code = stale_body.get("code") if isinstance(stale_body, dict) else None
    if stale_status != 401 or stale_code != "invalid_attestation":
        raise ClusterError(
            "Pre-replacement Group attestation was not unauthorized after Credential Signing CA withdrawal "
            f"(HTTP {stale_status} {stale_code})"
        )
    new_attestation = _issue_group_attestation(recovered, group_id)
    deadline = time.monotonic() + 60
    finance_status = 0
    finance_code = None
    while time.monotonic() < deadline:
        finance_status, finance_body = _edge_request(
            "GET", f"/finance/v1/groups/{group_id}/balances", recovered,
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

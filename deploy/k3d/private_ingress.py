"""Proves on the disposable origin that the public edge never forwards private routes (P93C-T15).

The check acts as the Finance Messaging Gateway with a certified Service JWT, so a forwarded request
would be admitted and commit. The backend's access log is the evidence that nothing was forwarded;
a status code alone cannot distinguish the edge from the backend.
"""

from __future__ import annotations

import base64
import json
import subprocess
import sys
import tempfile
import time
import uuid
from collections.abc import Callable
from datetime import datetime, timezone
from pathlib import Path

_K3D = Path(__file__).resolve().parent
if str(_K3D) not in sys.path:
    sys.path.insert(0, str(_K3D))

from disposable import DISPOSABLE_NAMESPACE, kubectl_exec, overlay_dir  # noqa: E402
from launch import DISPOSABLE_IAM_ISSUER  # noqa: E402
from pki import wait_reissued_leaves  # noqa: E402
from runtime import ClusterError, _kubectl, execute  # noqa: E402

GATEWAY_PRINCIPAL = "finance-messaging-gateway"
GATEWAY_DEPLOYMENT = "finance-messaging-gateway-main"
GATEWAY_CERTIFICATE = "finance-messaging-gateway-signing"
FINANCE_AUDIENCE = "urn:sharewise:api:finance"
GROUPS_AUDIENCE = "urn:sharewise:api:groups"

# The Finance receiver as a broker-backed modulith configures it, plus an unbuffered access log.
RECEIVER_ENVIRONMENT = (
    "SHAREWISE_SERVICE_INBOUND_ENABLED=true",
    f"SHAREWISE_SERVICE_INBOUND_AUDIENCE={FINANCE_AUDIENCE}",
    f"SHAREWISE_SERVICE_INBOUND_PRINCIPALS={GATEWAY_PRINCIPAL}",
    "SHAREWISE_SERVICE_INBOUND_TRUST_ANCHOR_FILE=/run/iam/public/ca.pem",
    "SERVER_TOMCAT_ACCESSLOG_ENABLED=true",
    "SERVER_TOMCAT_ACCESSLOG_DIRECTORY=/tmp/access",
    "SERVER_TOMCAT_ACCESSLOG_ROTATE=false",
    "SERVER_TOMCAT_ACCESSLOG_BUFFERED=false",
)

_EVENTS = "/api/finance/v1/groups/{group}/internal/events"
PROJECTION_PATHS = tuple(f"{_EVENTS}/{fact}" for fact in ("group-created", "member-added", "member-removed"))
CANONICAL_PATHS = (
    *PROJECTION_PATHS,
    _EVENTS,
    "/api/finance/v1/groups/{group}/internal",
    "/api/finance/v1/groups/{group}/internal/",
)
# Spellings that Traefik or the backend might resolve to the private segment.
AMBIGUOUS_PATHS = (
    "/api/finance/v1/groups/{group}//internal/events/group-created",
    "/api/finance/v1/groups/{group}/x/../internal/events/group-created",
    "/api/finance/v1/groups/{group}/x/%2e%2e/internal/events/group-created",
    "/api/finance/v1/groups/{group}/%69nternal/events/group-created",
    "/api/finance/v1/groups/{group}/INTERNAL/events/group-created",
    "/api/finance/v1/groups/{group}%2Finternal/events/group-created",
    "/api/finance/v1/groups/{group}%252Finternal/events/group-created",
    "/api/finance/v1/groups/{group}%5Cinternal/events/group-created",
    "/api/finance/v1/groups/{group}/internal%2Fevents/group-created",
    "/api/finance/v1/groups/{group}/internal;x=1/events/group-created",
    "/api/finance/v1/groups/{group}/internal%3Bx=1/events/group-created",
    "/api/finance/v1/groups/{group}/;x/internal/events/group-created",
    "/api;x/finance/v1/groups/{group}/internal/events/group-created",
    "/api/x/..;/finance/v1/groups/{group}/internal/events/group-created",
)

Curl = Callable[..., "subprocess.CompletedProcess[str]"]


def service_token(certificate_pem: str, key_pem: str, audience: str) -> str:
    """Mint a short-lived gateway Service JWT with the certified leaf in its x5c header."""
    now = int(time.time())
    with tempfile.TemporaryDirectory(prefix="sharewise-gateway-") as name:
        scratch = Path(name)
        key = scratch / "key.pem"
        key.touch(mode=0o600)
        key.write_text(key_pem, encoding="ascii")
        leaf = _openssl(["x509", "-outform", "DER"], certificate_pem.encode("ascii"))
        header = {"alg": "ES256", "typ": "sw-service+jwt", "x5c": [base64.b64encode(leaf).decode("ascii")]}
        claims = {
            "iss": f"urn:sharewise:service:{GATEWAY_PRINCIPAL}", "sub": GATEWAY_DEPLOYMENT, "aud": [audience],
            "iat": now, "nbf": now, "exp": now + 60, "jti": str(uuid.uuid4()),
        }
        signed = f"{_segment(_json(header))}.{_segment(_json(claims))}"
        der = _openssl(["dgst", "-sha256", "-sign", str(key)], signed.encode("ascii"))
    return f"{signed}.{_segment(_raw_signature(der))}"


def fact_body(path: str, group: str, user: str) -> dict[str, object]:
    """The valid fact for a route. A removal supersedes the addition delivered before it."""
    fact: dict[str, object] = {
        "eventId": str(uuid.uuid4()),
        "groupId": group,
        "occurredAt": datetime.now(timezone.utc).strftime("%Y-%m-%dT%H:%M:%SZ"),
    }
    if path.endswith(("member-added", "member-removed")):
        fact["userId"] = user
        fact["membershipRevision"] = 2 if path.endswith("member-removed") else 1
    return fact


def exercise(edge: Callable[[str, str, str | None, dict[str, object] | None], int],
             direct: Callable[[str, str | None, dict[str, object]], tuple[int, dict[str, object]]],
             received: Callable[[], str],
             token: Callable[[str], str]) -> None:
    """Send every private spelling through the edge, then prove the backend saw none of them.

    ``edge`` and ``direct`` send one request and mark it with a unique query parameter; ``received``
    returns the backend's access log.
    """
    group, user = str(uuid.uuid4()), str(uuid.uuid4())
    run = uuid.uuid4().hex

    def marked(path: str, marker: str) -> str:
        return f"{path.replace('{group}', group)}?probe={run}-{marker}"

    status = edge("GET", marked("/api/finance/v1/groups/{group}/balances", "public"), None, None)
    if status != 401:
        raise ClusterError(f"Ordinary Finance route did not challenge an anonymous caller (HTTP {status})")

    attempts = [("POST", path, True) for path in (*CANONICAL_PATHS, *AMBIGUOUS_PATHS)]
    attempts += [("GET", PROJECTION_PATHS[0], True), ("POST", PROJECTION_PATHS[0], False)]
    for index, (method, path, authenticated) in enumerate(attempts):
        status = edge(method, marked(path, f"private-{index}."),
                      token(FINANCE_AUDIENCE) if authenticated else None,
                      fact_body(path, group, user) if method == "POST" else None)
        if status != 404 and (path in CANONICAL_PATHS or status != 400):
            raise ClusterError(f"Public edge answered {method} {path} with HTTP {status} instead of 404")

    for label, evidence in (("anonymous", None), ("foreign-audience", token(GROUPS_AUDIENCE))):
        path = PROJECTION_PATHS[0]
        status, _ = direct(marked(path, label), evidence, fact_body(path, group, user))
        if status != 401:
            raise ClusterError(f"Backend did not reject the {label} projection request (HTTP {status})")
    # A fact that had already passed the edge would now answer NO_OP.
    for path in PROJECTION_PATHS:
        fact = fact_body(path, group, user)
        status, body = direct(marked(path, "direct"), token(FINANCE_AUDIENCE), fact)
        expected = {"eventId": fact["eventId"], "groupId": group, "outcome": "COMMITTED"}
        if status != 200 or body != expected:
            raise ClusterError(f"Internal projection {path} was not committed (HTTP {status} {body})")

    log = received()
    for marker in ("public", "anonymous", "foreign-audience", "direct"):
        if f"{run}-{marker}" not in log:
            raise ClusterError(f"Backend access log does not show the {marker} request; it proves nothing")
    leaked = [path for index, (_, path, _) in enumerate(attempts) if f"{run}-private-{index}." in log]
    if leaked:
        raise ClusterError(f"Public edge forwarded private paths to the backend: {', '.join(leaked)}")


def private_ingress_checks(plan: dict[str, object], tools: dict[str, str], ca: Path, curl_https: Curl) -> None:
    """Enable the projection receiver on the disposable backend and exercise both ways in."""
    manifest = overlay_dir(plan, str(plan["image_tag"])) / "gateway-signing.yaml"
    _kubectl(plan, tools, execute, ["apply", "-f", str(manifest)])
    wait_reissued_leaves(plan, tools, execute, DISPOSABLE_NAMESPACE, names=(GATEWAY_CERTIFICATE,))
    _kubectl(plan, tools, execute,
             ["set", "env", "deployment/backend", "-n", DISPOSABLE_NAMESPACE, *RECEIVER_ENVIRONMENT])
    _kubectl(plan, tools, execute,
             ["rollout", "status", "deployment/backend", "-n", DISPOSABLE_NAMESPACE, "--timeout=300s"])
    secret = json.loads(_kubectl(
        plan, tools, execute,
        ["get", "secret", GATEWAY_CERTIFICATE, "-n", DISPOSABLE_NAMESPACE, "-o", "json"]))["data"]
    certificate, key = (base64.b64decode(secret[name]).decode("ascii") for name in ("tls.crt", "tls.key"))

    def edge(method: str, path: str, bearer: str | None, fact: dict[str, object] | None) -> int:
        result = curl_https(
            f"{DISPOSABLE_IAM_ISSUER}{path}", ca=ca, config=_curl_config(bearer, fact),
            extra=["--path-as-is", "--request", method, "--config", "-",
                   "--output", "/dev/null", "--write-out", "%{http_code}"])
        if result.returncode != 0 or not result.stdout.strip().isdigit():
            raise ClusterError(f"Edge probe {method} {path} failed: {result.stderr or result.stdout}")
        return int(result.stdout)

    def direct(path: str, bearer: str | None, fact: dict[str, object]) -> tuple[int, dict[str, object]]:
        output = kubectl_exec(
            plan, tools, execute, DISPOSABLE_NAMESPACE, "deploy/backend",
            ["curl", "-q", "--silent", "--show-error", "--max-time", "20", "--config", "-",
             "--write-out", "\\n%{http_code}", f"http://127.0.0.1:8080{path}"],
            input_body=_curl_config(bearer, fact))
        body, _, status = output.strip().rpartition("\n")
        return int(status), json.loads(body)

    def received() -> str:
        return kubectl_exec(plan, tools, execute, DISPOSABLE_NAMESPACE, "deploy/backend",
                            ["sh", "-c", "cat /tmp/access/*"])

    _wait_public_backend(edge)
    exercise(edge, direct, received, lambda audience: service_token(certificate, key, audience))


def _wait_public_backend(edge: Callable[[str, str, str | None, dict[str, object] | None], int]) -> None:
    """Traefik may still answer 502 or 503 shortly after the backend was replaced."""
    deadline = time.monotonic() + 60
    status = 0
    while time.monotonic() < deadline:
        status = edge("GET", "/api/system/v1/health", None, None)
        if status == 200:
            return
        time.sleep(1)
    raise ClusterError(f"Edge did not reach the restarted backend (HTTP {status})")


def _curl_config(bearer: str | None, fact: dict[str, object] | None) -> str:
    """Curl options for stdin, so credentials stay out of the process arguments."""
    config = "" if bearer is None else f"header = {json.dumps('Authorization: Bearer ' + bearer)}\n"
    if fact is not None:
        config += 'header = "Content-Type: application/json"\n'
        config += f"data-binary = {json.dumps(json.dumps(fact))}\n"
    return config


def _openssl(args: list[str], data: bytes) -> bytes:
    completed = subprocess.run(["openssl", *args], input=data, capture_output=True, check=False)
    if completed.returncode != 0:
        raise ClusterError(f"openssl {args[0]} failed: {completed.stderr.decode('utf-8', 'replace').strip()}")
    return completed.stdout


def _json(value: dict[str, object]) -> bytes:
    return json.dumps(value, separators=(",", ":")).encode("ascii")


def _segment(value: bytes) -> str:
    return base64.urlsafe_b64encode(value).rstrip(b"=").decode("ascii")


def _raw_signature(der: bytes) -> bytes:
    """JWS uses the fixed-width r and s; OpenSSL emits a DER sequence of two short integers."""
    r_length = der[3]
    r = der[4:4 + r_length]
    s = der[6 + r_length:]
    return b"".join(value.lstrip(b"\0").rjust(32, b"\0") for value in (r, s))

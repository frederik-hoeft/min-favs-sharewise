#!/usr/bin/env python3
"""Disposable k3d smoke: published origin plus a private in-cluster fixture."""

from __future__ import annotations

import argparse
import base64
import json
import os
import shutil
import subprocess
import sys
import tempfile
import time
from pathlib import Path

_K3D = Path(__file__).resolve().parent
if str(_K3D) not in sys.path:
    sys.path.insert(0, str(_K3D))

from cluster import ClusterError, execute, progress  # noqa: E402
from pki import CERTIFICATE_NAMES, replace_namespace_cas  # noqa: E402
from runtime import _kubectl  # noqa: E402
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


def pki_checks(plan: dict[str, object], tools: dict[str, str]) -> None:
    for name in CERTIFICATE_NAMES:
        ready = _kubectl(
            plan,
            tools,
            execute,
            [
                "get",
                "certificate",
                name,
                "-n",
                DISPOSABLE_NAMESPACE,
                "-o",
                "jsonpath={.status.conditions[?(@.type==\"Ready\")].status}",
            ],
        ).strip()
        if ready != "True":
            raise ClusterError(f"Certificate {name} is not Ready ({ready})")
    denied = subprocess.run(
        [
            tools["kubectl"],
            "--kubeconfig",
            str(plan["kubeconfig"]),
            "auth",
            "can-i",
            "get",
            "secret/credential-signing-ca",
            "-n",
            DISPOSABLE_NAMESPACE,
            f"--as=system:serviceaccount:{DISPOSABLE_NAMESPACE}:default",
        ],
        text=True,
        capture_output=True,
        check=False,
    )
    if denied.stdout.strip() != "no":
        raise ClusterError(
            "The workload ServiceAccount can read the Credential Signing CA secret"
        )
    create = subprocess.run(
        [
            tools["kubectl"],
            "--kubeconfig",
            str(plan["kubeconfig"]),
            "auth",
            "can-i",
            "create",
            "certificates.cert-manager.io",
            "-n",
            DISPOSABLE_NAMESPACE,
            f"--as=system:serviceaccount:{DISPOSABLE_NAMESPACE}:default",
        ],
        text=True,
        capture_output=True,
        check=False,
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
    serial_before = _leaf_serial(plan, tools, "iam-signing")
    pod_uid = _kubectl(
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
            "jsonpath={.items[0].metadata.uid}",
        ],
    ).strip()
    secret_before = _kubectl(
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
            "jsonpath={.metadata.resourceVersion}",
        ],
    ).strip()
    _kubectl(
        plan,
        tools,
        execute,
        [
            "patch",
            "certificate",
            "iam-signing",
            "-n",
            DISPOSABLE_NAMESPACE,
            "--type",
            "merge",
            "-p",
            '{"spec":{"duration":"2h","renewBefore":"1h"}}',
        ],
    )
    renewed = False
    for _ in range(30):
        secret_after = _kubectl(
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
                "jsonpath={.metadata.resourceVersion}",
            ],
        ).strip()
        if secret_after and secret_after != secret_before:
            renewed = True
            break
        time.sleep(2)
    _kubectl(
        plan,
        tools,
        execute,
        [
            "patch",
            "certificate",
            "iam-signing",
            "-n",
            DISPOSABLE_NAMESPACE,
            "--type",
            "merge",
            "-p",
            '{"spec":{"duration":"168h","renewBefore":"48h"}}',
        ],
    )
    if not renewed:
        raise ClusterError("IAM signing leaf did not renew after cert-manager duration patch")
    serial_after = _leaf_serial(plan, tools, "iam-signing")
    if serial_after == serial_before:
        raise ClusterError("IAM signing leaf serial did not change after cert-manager renewal")
    # ReloadingJwtSigner refreshes at most every two minutes. Wait so the next
    # issued IAM JWT can carry the renewed leaf rather than the previous snapshot.
    time.sleep(130)
    pod_uid_after = _kubectl(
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
            "jsonpath={.items[0].metadata.uid}",
        ],
    ).strip()
    if pod_uid_after != pod_uid:
        raise ClusterError("IAM leaf renewal restarted the backend pod")
    ca_pem = _kubectl(
        plan,
        tools,
        execute,
        [
            "get",
            "configmap",
            "transport-ca",
            "-n",
            DISPOSABLE_NAMESPACE,
            "-o",
            "jsonpath={.data.ca\\.pem}",
        ],
    )
    leaf_b64 = _kubectl(
        plan,
        tools,
        execute,
        [
            "get",
            "secret",
            "transport-backend",
            "-n",
            DISPOSABLE_NAMESPACE,
            "-o",
            "jsonpath={.data.tls\\.crt}",
        ],
    )
    scratch = Path(tempfile.mkdtemp(prefix="sharewise-transport-"))
    try:
        (scratch / "ca.pem").write_text(ca_pem, encoding="utf-8")
        (scratch / "leaf.pem").write_bytes(base64.b64decode(leaf_b64))
        verify = subprocess.run(
            ["openssl", "verify", "-CAfile", str(scratch / "ca.pem"), str(scratch / "leaf.pem")],
            check=False,
            capture_output=True,
            text=True,
        )
        if verify.returncode != 0:
            raise ClusterError(f"Transport leaf is not anchored in the Transport CA: {verify.stderr}")
    finally:
        shutil.rmtree(scratch, ignore_errors=True)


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


def pki_replacement_checks(plan: dict[str, object], tools: dict[str, str], ca: Path) -> None:
    old_credential = _kubectl(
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
    new_credential = _kubectl(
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
    origin = DISPOSABLE_IAM_ISSUER
    health = curl_https(f"{origin}/api/system/v1/health", ca=ca)
    if health.returncode != 0 or '"status":"UP"' not in health.stdout:
        raise ClusterError("Backend did not recover after Credential Signing CA replacement")
    token_path = Path(str(plan["state_dir"])) / "smoke-iam-token"
    try:
        old_token = token_path.read_text(encoding="utf-8").strip() if token_path.is_file() else ""
        if not old_token:
            raise ClusterError("Missing pre-replacement IAM token for C12 withdrawal")
        withdrawn = curl_https(
            f"{origin}/api/groups/v1/groups",
            ca=ca,
            extra=["--config", "-", "--output", "/dev/null", "--write-out", "%{http_code}"],
            config=f'header = "Authorization: Bearer {old_token}"\n',
        )
        if withdrawn.stdout.strip() != "401":
            raise ClusterError(
                "Pre-replacement IAM JWT was not unauthorized after Credential Signing CA withdrawal "
                f"(HTTP {withdrawn.stdout.strip()})"
            )
    finally:
        token_path.unlink(missing_ok=True)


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
        pki_checks(document, tools)
        pem = export_iam_public_key(document, tools, execute)
        public_file = Path(str(document["state_dir"])) / "smoke-iam-public.pem"
        public_file.write_text(pem, encoding="utf-8")
        progress("Running API HTTPS smoke")
        run_api_smoke(document, ca, public_file)
        require_reloaded_iam_jwt(document, tools)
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

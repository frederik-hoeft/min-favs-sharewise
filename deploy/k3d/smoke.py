#!/usr/bin/env python3
"""Disposable k3d smoke: published origin plus a private in-cluster fixture."""

from __future__ import annotations

import argparse
import os
import shutil
import subprocess
import sys
import tempfile
import time
from collections.abc import Callable
from dataclasses import dataclass
from pathlib import Path

_K3D = Path(__file__).resolve().parent
if str(_K3D) not in sys.path:
    sys.path.insert(0, str(_K3D))

from broker_journey import broker_journey_checks  # noqa: E402
from cluster import ClusterError, execute, progress  # noqa: E402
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
from pki_lifecycle import (  # noqa: E402
    pki_checks,
    pki_replacement_checks,
    require_reloaded_groups_jwt,
    require_reloaded_iam_jwt,
    _require_backend_container_unchanged,
)
from private_ingress import private_ingress_checks  # noqa: E402


MARKER = "identity.p91c_k3d_smoke_marker"
APP_SECRET = "sharewise.database.app-password"
MIGRATOR_SECRET = "sharewise.database.migrator-password"


LEAKED_FIXTURE_CODES = frozenset({"200", "401", "403"})
UNPUBLISHED_FIXTURE_CODES = frozenset({"404", "503"})


@dataclass(frozen=True)
class CredentialHandoff:
    """Private exported IAM/Group material for C11/C12. Outer smoke owns cleanup."""

    directory: Path
    token: Path
    account: Path
    attestation: Path
    cookie: Path

    @classmethod
    def create(cls) -> CredentialHandoff:
        directory = Path(tempfile.mkdtemp(prefix="sharewise-smoke-creds-"))
        os.chmod(directory, 0o700)
        return cls(
            directory,
            directory / "iam.token",
            directory / "account.json",
            directory / "groups.attestation",
            directory / "iam.cookie",
        )

    def close(self) -> None:
        shutil.rmtree(self.directory, ignore_errors=True)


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
    host: str = APPLICATION_HOST,
    connect_port: int | None = None,
    config: str | None = None,
    body: str | None = None,
) -> subprocess.CompletedProcess[str]:
    https_port = port or DISPOSABLE_HTTPS_PORT
    argv = [
        "curl", "-q", "--silent", "--show-error", "--max-time", "20",
        "--cacert", str(ca),
        "--connect-to", connect_to(https_port, host=host, connect_port=connect_port),
        *(extra or []),
        url,
    ]
    stdin = config if config is not None else body
    return subprocess.run(argv, text=True, capture_output=True, check=False, input=stdin)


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
        f"Backend did not recover behind the public origin after its restart: {last}"
    )


def origin_checks(
    ca: Path,
    *,
    https: int = DISPOSABLE_HTTPS_PORT,
    http: int = DISPOSABLE_HTTP_PORT,
    host: str = APPLICATION_HOST,
    connect_https: int | None = None,
    connect_http: int | None = None,
) -> None:
    origin = f"https://{host}" if https == 443 else f"https://{host}:{https}"
    health = curl_https(
        f"{origin}/api/system/v1/health",
        ca=ca,
        port=https,
        host=host,
        connect_port=connect_https,
    )
    if health.returncode != 0 or '"status":"UP"' not in health.stdout:
        raise ClusterError(
            f"Unexpected HTTPS API readiness response: {health.stdout or health.stderr}"
        )
    for path in ("/", "/app/groups", "/app/groups/view", "/invite"):
        result = curl_https(
            f"{origin}{path}",
            ca=ca,
            port=https,
            host=host,
            connect_port=connect_https,
            extra=["--output", "/dev/null", "--write-out", "%{http_code}"],
        )
        if result.stdout.strip() != "200":
            raise ClusterError(f"Expected HTTP 200 for static route {path}; got {result.stdout}")
    redirect = subprocess.run(
        [
            "curl", "-q", "--silent", "--output", "/dev/null",
            "--write-out", "%{http_code} %{redirect_url}", "--max-time", "10",
            "--connect-to", connect_to(http, host=host, connect_port=connect_http),
            f"http://{host}{'' if http == 80 else f':{http}'}/example",
        ],
        text=True, capture_output=True, check=False,
    )
    text = redirect.stdout.strip()
    if not text.startswith(("301 ", "308 ")) or f"{origin}/example" not in text:
        raise ClusterError(f"Unexpected HTTP redirect: {text}")
    forged = curl_https(
        f"{origin}/",
        ca=ca,
        port=https,
        host=host,
        connect_port=connect_https,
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
        port=https,
        host=host,
        connect_port=connect_https,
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
        port=https,
        host=host,
        connect_port=connect_https,
        extra=[
            "-H", f"X-ShareWise-Size-Probe: {'A' * 65536}",
            "--output", "/dev/null",
            "--write-out", "%{http_code}",
        ],
    )
    oversized_code = oversized.stdout.strip()
    if oversized.returncode == 0 and oversized_code == "200":
        raise ClusterError("A 64KiB header was accepted beyond server.max-http-request-header-size")
    public_health = curl_https(
        f"{origin}/health",
        ca=ca,
        port=https,
        host=host,
        connect_port=connect_https,
        extra=["--output", "/dev/null", "--write-out", "%{http_code}"],
    )
    if public_health.stdout.strip() != "404":
        raise ClusterError(
            "Frontend loopback /health was published on the origin "
            f"(HTTP {public_health.stdout.strip() or public_health.stderr})"
        )
    too_large = curl_https(
        f"{origin}/api/system/v1/health",
        ca=ca,
        port=https,
        host=host,
        connect_port=connect_https,
        extra=[
            "-X", "POST",
            "--data-binary", "@-",
            "--output", "/dev/null",
            "--write-out", "%{http_code}",
        ],
        body="x" * (1048576 + 1),
    )
    if too_large.stdout.strip() != "413":
        raise ClusterError(
            "Traefik did not reject a request body larger than 1 MiB "
            f"(HTTP {too_large.stdout.strip() or too_large.stderr})"
        )


def postgres_sql(
    plan: dict[str, object],
    tools: dict[str, str],
    role: str,
    secret: str,
    sql: str,
    *,
    namespace: str = DISPOSABLE_NAMESPACE,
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
            "statefulset/postgres",
            "-n",
            namespace,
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
    *,
    namespace: str = DISPOSABLE_NAMESPACE,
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
            "statefulset/postgres",
            "-n",
            namespace,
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
            "statefulset/postgres",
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
    _kubectl(plan, tools, execute, ["rollout", "restart", "statefulset/postgres", "-n", DISPOSABLE_NAMESPACE])
    _kubectl(
        plan, tools, execute,
        ["rollout", "status", "statefulset/postgres", "-n", DISPOSABLE_NAMESPACE, "--timeout=180s"],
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


def run_api_smoke(plan: dict[str, object], ca: Path, public_pem: Path, handoff: CredentialHandoff) -> None:
    checkout = Path(str(plan["checkout"]))
    script = checkout / "deploy" / "scripts" / "api-http-smoke.py"
    env = {
        **os.environ,
        "SHAREWISE_SMOKE_IAM_PUBLIC_KEY": str(public_pem),
        "SHAREWISE_SMOKE_TOKEN_FILE": str(handoff.token),
        "SHAREWISE_SMOKE_ACCOUNT_FILE": str(handoff.account),
        "SHAREWISE_SMOKE_ATTESTATION_FILE": str(handoff.attestation),
        "SHAREWISE_SMOKE_COOKIE_FILE": str(handoff.cookie),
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
    environ = os.environ
    keep = args.keep
    created = False
    handoff: CredentialHandoff | None = None
    try:
        document = origin_plan(checkout=checkout)
        tools = tools_for(document, environ)
        refuse_if_occupied(document, tools, execute)
        before = developer_fingerprint(document, tools, execute)
        tag = deploy(document, environ=environ)
        created = True
        ca = Path(str(document["state_dir"])) / "assets" / "tls" / "fullchain.pem"
        os.environ["SHAREWISE_SMOKE_TRANSPORT"] = "host"
        os.environ["SHAREWISE_K3D_SMOKE_NAMESPACE"] = DISPOSABLE_NAMESPACE
        os.environ["SHAREWISE_SMOKE_CA"] = str(ca)
        os.environ["SHAREWISE_SMOKE_CONNECT"] = connect_to(DISPOSABLE_HTTPS_PORT)
        os.environ["KUBECONFIG"] = str(document["kubeconfig"])
        handoff = CredentialHandoff.create()
        progress("Checking the published HTTPS origin")
        origin_checks(ca)
        progress("Checking cert-manager PKI mounts and isolation")
        backend_before = pki_checks(document, tools, ca)
        pem = export_iam_public_key(document, tools, execute)
        public_file = Path(str(document["state_dir"])) / "smoke-iam-public.pem"
        public_file.write_text(pem, encoding="utf-8")
        progress("Running API HTTPS smoke")
        run_api_smoke(document, ca, public_file, handoff)
        require_reloaded_iam_jwt(document, tools, handoff.token)
        require_reloaded_groups_jwt(document, tools, handoff.attestation)
        _require_backend_container_unchanged(
            document, tools, backend_before, after_issuance="renewed IAM and Groups JWT issuance",
        )
        progress("Replacing disposable CAs and proving old trust is withdrawn")
        pki_replacement_checks(
            document, tools, ca,
            token_path=handoff.token,
            account_path=handoff.account,
            attestation_path=handoff.attestation,
            cookie_path=handoff.cookie,
            wait_origin_health=_wait_origin_health,
        )
        progress("Checking PostgreSQL persistence")
        persistence_checks(document, tools, ca)
        # Reconfigures the backend, so it follows every check of the default workload.
        progress("Checking that the public origin keeps projection routes private")
        private_ingress_checks(document, tools, ca, curl_https=curl_https, wait_origin_health=_wait_origin_health)
        progress("Delivering Group facts to Finance through RabbitMQ and the Messaging Gateway")
        broker_journey_checks(
            document, tools, ca, tag=tag,
            sql=lambda statement: postgres_sql(document, tools, "sharewise_app", APP_SECRET, statement),
            wait_origin_health=_wait_origin_health,
        )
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
    finally:
        if handoff is not None:
            handoff.close()


if __name__ == "__main__":
    sys.exit(main())

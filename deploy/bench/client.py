#!/usr/bin/env python3
"""Benchmark client entrypoint: curl over the cluster HTTPS edge.

Secrets travel in a curl config on stdin, never as process arguments. This
process runs inside the dedicated client Job and does not call Docker Compose.
"""

from __future__ import annotations

import json
import os
import subprocess
import sys
import tempfile
import time
from pathlib import Path
from typing import Any

import summary as accounting
import workload


class CurlTransport:
    def __init__(
        self,
        host: str,
        port: str,
        cookie_dir: Path,
        connect_host: str,
        connect_port: str,
    ):
        self.host = host
        self.port = port
        self.cookie_dir = cookie_dir
        self.connect_host = connect_host
        self.connect_port = connect_port
        self.origin_host = host if port in {"443", "https"} else f"{host}:{port}"

    def request(
        self,
        method: str,
        path: str,
        *,
        json_body: dict[str, Any] | None = None,
        bearer: str | None = None,
        attestation: str | None = None,
        cookie: str | None = None,
        csrf: str | None = None,
        origin: str | None = None,
    ) -> workload.HttpResponse:
        config = ""
        if bearer is not None:
            config += f"header = {json.dumps('Authorization: Bearer ' + bearer)}\n"
        if attestation is not None:
            config += f"header = {json.dumps('ShareWise-Attestation: ' + attestation)}\n"
        if csrf is not None:
            config += f"header = {json.dumps('X-XSRF-TOKEN: ' + csrf)}\n"
        if origin is not None:
            config += f"header = {json.dumps('Origin: ' + origin)}\n"
        if json_body is not None:
            config += 'header = "Content-Type: application/json"\n'
            config += f"data-binary = {json.dumps(json.dumps(json_body))}\n"
        argv = [
            "curl", "-q", "--silent", "--show-error",
            "--max-time", "20",
            "--connect-to", f"{self.host}:{self.port}:{self.connect_host}:{self.connect_port}",
            "--write-out", "\\n%{http_code}",
            "--request", method,
            "--config", "-",
        ]
        launcher = os.environ.get("SHAREWISE_BENCH_LAUNCHER", "")
        ca = os.environ.get("SHAREWISE_BENCH_CA", "")
        if ca:
            if not Path(ca).is_file():
                raise RuntimeError("SHAREWISE_BENCH_CA does not exist")
            argv.extend(["--cacert", ca])
        elif launcher == "k3d":
            raise RuntimeError("k3d benchmark client requires SHAREWISE_BENCH_CA")
        else:
            argv.append("--insecure")
        if cookie is not None:
            jar_path = self.cookie_dir / f"{cookie}.jar"
            jar_path.touch(exist_ok=True)
            jar = str(jar_path)
            argv.extend(["--cookie", jar, "--cookie-jar", jar])
        argv.append(f"https://{self.origin_host}{path}")
        started = time.monotonic()
        try:
            completed = subprocess.run(
                argv, input=config, text=True, capture_output=True, timeout=25,
            )
        except subprocess.TimeoutExpired:
            return workload.HttpResponse(0, None, time.monotonic() - started, timed_out=True)
        latency = time.monotonic() - started
        if completed.returncode == 28:
            return workload.HttpResponse(0, None, latency, timed_out=True)
        if completed.returncode != 0:
            return workload.HttpResponse(0, None, latency, timed_out=False)
        output = completed.stdout
        body_text, separator, status = output.rpartition("\n")
        if not separator or not status.isdigit():
            return workload.HttpResponse(0, None, latency, timed_out=True)
        parsed = None
        if body_text.strip():
            try:
                loaded = json.loads(body_text)
            except json.JSONDecodeError:
                loaded = None
            parsed = loaded if isinstance(loaded, dict) else None
        return workload.HttpResponse(int(status), parsed, latency, timed_out=False)


def identities(count: int) -> list[tuple[str, str]]:
    import secrets
    return [
        (f"bench-{index}-{secrets.token_hex(6)}@example.invalid", secrets.token_urlsafe(32))
        for index in range(count)
    ]


def main() -> int:
    host = os.environ["SHAREWISE_PUBLIC_HOST"]
    port = os.environ.get("SHAREWISE_HTTPS_PORT", "443")
    origin = f"https://{host}" if port in {"443", "https"} else f"https://{host}:{port}"
    report_path = Path(os.environ["SHAREWISE_BENCH_REPORT"])
    revision = os.environ.get("SHAREWISE_BENCH_REVISION", "unknown")
    dirty = os.environ.get("SHAREWISE_BENCH_DIRTY", "false").lower() == "true"
    parameters = accounting.parse_parameters()
    report_path.parent.mkdir(parents=True, exist_ok=True)
    launcher = os.environ.get("SHAREWISE_BENCH_LAUNCHER", "k3d")
    infra_revision = os.environ.get("SHAREWISE_INFRA_REVISION")
    infra_dirty = os.environ.get("SHAREWISE_INFRA_DIRTY", "false").lower() == "true"
    if launcher == "k3d" and not infra_revision:
        raise RuntimeError("k3d benchmark client requires SHAREWISE_INFRA_REVISION")
    connect_host = os.environ.get("SHAREWISE_BENCH_CONNECT_HOST")
    connect_port = os.environ.get("SHAREWISE_BENCH_CONNECT_PORT")
    if not connect_host or not connect_port:
        raise RuntimeError("benchmark client requires SHAREWISE_BENCH_CONNECT_HOST and SHAREWISE_BENCH_CONNECT_PORT")
    with tempfile.TemporaryDirectory(prefix="sharewise-bench-cookies-") as cookie_home:
        try:
            report = workload.run(
                parameters=parameters,
                transport=CurlTransport(
                    host, port, Path(cookie_home),
                    connect_host=connect_host, connect_port=connect_port,
                ),
                clock=workload.Clock(),
                identities=identities(parameters["users"]),
                origin=origin,
                launcher=launcher,
                revision=revision,
                dirty=dirty,
                infra_revision=infra_revision,
                infra_dirty=infra_dirty,
            )
        except workload.WorkloadError as error:
            if error.report is not None:
                report_path.write_text(accounting.report_json(error.report))
            print(error, file=sys.stderr)
            return 1
    report_path.write_text(accounting.report_json(report))
    return 0


if __name__ == "__main__":
    sys.exit(main())

"""Secret-safe HTTPS requests and cookie handling for the API smoke."""

from __future__ import annotations

import json
import os
from pathlib import Path
import re

from .constants import REFRESH_COOKIE
from . import runtime

def edge_options(host: str, port: str) -> list[str]:
    options = ["curl", "-q", "--silent", "--show-error", "--max-time", "20",
               "--write-out", "\\n%{http_code}"]
    ca = os.environ.get("SHAREWISE_SMOKE_CA")
    if not ca:
        raise RuntimeError("API smoke requires SHAREWISE_SMOKE_CA")
    if not Path(ca).is_file():
        raise RuntimeError("SHAREWISE_SMOKE_CA does not exist")
    options += ["--cacert", ca]
    connect = os.environ.get("SHAREWISE_SMOKE_CONNECT")
    if connect:
        options += ["--connect-to", connect]
    return options


def curl(host: str, port: str, cookie_file: str, path: str,
         origin: str | None = None, payload: str | None = None,
         csrf: str | None = None) -> tuple[int, dict | None]:
    url = f"https://{host}:{port}/api/iam/v1/auth/{path}"
    options = edge_options(host, port) + ["--cookie", cookie_file, "--cookie-jar", cookie_file]
    if payload is not None:
        options += ["-X", "POST", "-H", "Content-Type: application/json",
                    "-H", f"Origin: {origin}", "-H", f"X-XSRF-TOKEN: {csrf}",
                    "--data-binary", "@-"]
    return json_request(options, url, payload)


def json_request(options: list[str], url: str, input_body: str | None) -> tuple[int, dict | None]:
    output = runtime.compose_exec(*options, url, input_body=input_body)
    body, separator, status = output.rpartition("\n")
    if not separator or not re.fullmatch(r"[1-5][0-9]{2}", status):
        raise RuntimeError("Smoke API returned an invalid HTTP status")
    if not body.strip():
        return int(status), None
    try:
        parsed = json.loads(body)
    except json.JSONDecodeError:
        raise RuntimeError("Smoke API returned an invalid JSON response") from None
    if not isinstance(parsed, dict):
        raise RuntimeError("Smoke API returned a non-object JSON response")
    return int(status), parsed


def csrf_token(host: str, port: str, cookie_file: str) -> str:
    status, response = curl(host, port, cookie_file, "csrf")
    if status != 200 or not isinstance(response, dict) or not isinstance(response.get("token"), str) or not response["token"]:
        raise RuntimeError("IAM CSRF bootstrap failed")
    return response["token"]


def mutate(host: str, port: str, cookie_file: str, operation: str,
           origin: str, body: dict) -> tuple[int, dict | None]:
    # Credential mutations clear the CSRF cookie, so bootstrap before each one.
    csrf = csrf_token(host, port, cookie_file)
    return curl(host, port, cookie_file, operation, origin=origin,
                payload=json.dumps(body), csrf=csrf)


def refresh_cookie(cookie_file: str) -> str | None:
    """Inspect curl's Netscape cookie jar in the backend; never log its secret."""
    matches = []
    for line in runtime.compose_exec("cat", cookie_file).splitlines():
        if line.startswith("#") and not line.startswith("#HttpOnly_"):
            continue
        fields = line.split("\t")
        if len(fields) != 7 or fields[5] != REFRESH_COOKIE:
            continue
        # __Host- must be secure, host-only, HttpOnly and scoped to /.
        if (not fields[0].startswith("#HttpOnly_") or fields[1] != "FALSE"
                or fields[2] != "/" or fields[3] != "TRUE"
                or not fields[6]):
            raise RuntimeError("IAM refresh cookie attributes are invalid")
        matches.append(fields[6])
    if len(matches) > 1:
        raise RuntimeError("IAM returned duplicate refresh cookies")
    return matches[0] if matches else None


def api_request(host: str, port: str, bearer: str | None, method: str, path: str,
                payload: dict | None = None, attestation: str | None = None) -> tuple[int, dict | None]:
    # curl config on stdin keeps credentials, attestations and invitation bodies out of process argv.
    config = "" if bearer is None else f"header = {json.dumps('Authorization: Bearer ' + bearer)}\n"
    if attestation is not None:
        config += f"header = {json.dumps('ShareWise-Attestation: ' + attestation)}\n"
    if payload is not None:
        config += 'header = "Content-Type: application/json"\n'
        config += f"data-binary = {json.dumps(json.dumps(payload))}\n"
    options = edge_options(host, port) + ["--request", method, "--config", "-"]
    return json_request(options, f"https://{host}:{port}/api{path}", config)


def group_request(host: str, port: str, bearer: str | None, method: str, path: str,
                  payload: dict | None = None) -> tuple[int, dict | None]:
    return api_request(host, port, bearer, method, f"/groups/v1{path}", payload)



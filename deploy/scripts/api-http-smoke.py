#!/usr/bin/env python3
"""Disposable IAM, Group and Finance smoke through the real HTTPS Compose edge.

Requires Python stdlib, OpenSSL and Docker/Compose; never prints credentials,
cookie values, access JWTs, attestations or invitation tokens. Called by test-compose.sh after the stack
is ready, and run by hand in the rehearsal (deploy/host/README.md).
"""

import argparse
import base64
import json
import os
from pathlib import Path
import re
import secrets
import subprocess
import sys
import tempfile
import time
import uuid


REFRESH_COOKIE = "__Host-sharewise-refresh"
DISPOSABLE_PROJECT = re.compile(r"sharewise-local-smoke[a-z0-9_-]*|sharewise-rehearsal")


_service_containers: dict[str, str] = {}
# Upper bound for every single Docker CLI invocation, so a stalled CLI or daemon cannot hang the smoke.
CLI_TIMEOUT = 30.0


class CliTimeout(RuntimeError):
    """A Docker CLI invocation exceeded its bound; whatever it started may still be running."""


def bounded_run(argv: list[str], timeout: float, input_body: str | None = None):
    try:
        return subprocess.run(argv, input=input_body,
                              stdin=None if input_body is not None else subprocess.DEVNULL,
                              text=True, capture_output=True, check=False, timeout=max(timeout, 0.1))
    except subprocess.TimeoutExpired:
        # The message names no argument: argv and the body may carry secrets.
        raise CliTimeout("Docker CLI did not answer in time") from None


def service_container(cli: str, service: str) -> str:
    if service not in _service_containers:
        try:
            found = bounded_run([cli, "compose", "ps", "-q", service], CLI_TIMEOUT)
        except CliTimeout:
            raise RuntimeError(f"No running Compose container for {service} (Docker CLI timed out)") from None
        container = found.stdout.strip()
        if found.returncode != 0 or not re.fullmatch(r"\S+", container):
            raise RuntimeError(f"No running Compose container for {service}")
        _service_containers[service] = container
    return _service_containers[service]


INPUT_TRANSFER_INCOMPLETE = 97
RESULT_END = "#sharewise-exec-end"
# Runs a command inside the service container and leaves its exit status and stdout in private
# files. "$1.out" always exists before "$1.status", which is published atomically and only once
# the command has finished. A staged body ("$1.in") must have the expected byte count ("$2");
# -1 means no body. An incomplete body never reaches the command and yields status 97.
RUN_TO_FILES = (
    'p="$1"; n="$2"; shift 2; umask 077; '
    'if [ "$n" -ge 0 ]; then '
    'c=$(wc -c 2>/dev/null < "$p.in") || c=-1; '
    'if [ "$((c))" -eq "$n" ]; then "$@" < "$p.in" > "$p.out" 2>/dev/null; s=$?; '
    'else : > "$p.out"; s=%d; fi; rm -f "$p.in"; '
    'else "$@" < /dev/null > "$p.out" 2>/dev/null; s=$?; fi; '
    'echo "$s" > "$p.status.tmp" && mv "$p.status.tmp" "$p.status"' % INPUT_TRANSFER_INCOMPLETE
)
# The end marker is printed only if both files were read completely.
READ_RESULT = 'test -f "$1.status" || exit 3; cat "$1.status" "$1.out" && printf %%s "%s"' % RESULT_END


def container_run(cli: str, container: str, *args: str, input_body: str | None = None,
                  timeout: float = CLI_TIMEOUT):
    return bounded_run([cli, "exec", *(["-i"] if input_body is not None else []), container, *args],
                       min(timeout, CLI_TIMEOUT), input_body)


def compose_exec(*args: str, input_body: str | None = None, service: str = "backend",
                 timeout: float = 45.0) -> str:
    if os.environ.get("SHAREWISE_SMOKE_TRANSPORT") == "host":
        return host_exec(*args, input_body=input_body, service=service, timeout=timeout)
    # With Docker Desktop in a dev container, `compose exec -T` and `exec` intermittently returned
    # an empty stdout, reliably so for slower commands such as a registration. The command's
    # result therefore never travels on its own exec stream: it runs exactly once and leaves its
    # exit status and stdout in private files in the container, which a separate, idempotent
    # read collects (retried until complete) before a last exec removes them. A body is staged
    # into such a file first. Secrets stay out of argv. Every CLI call is bounded and the whole
    # operation ends by its deadline; a launch whose CLI timed out is never repeated, because
    # the command may already be running in the container.
    cli = os.environ.get("CONTAINER_CLI", "docker")
    container = service_container(cli, service)
    prefix = f"/tmp/sharewise-exec-{secrets.token_hex(12)}"
    deadline = time.monotonic() + timeout
    try:
        output = run_and_collect(cli, container, service, prefix, deadline, args, input_body)
    except BaseException:
        try:
            remove_exec_files(cli, container, prefix)  # best effort; the original failure wins
        except BaseException:
            pass
        raise
    if not remove_exec_files(cli, container, prefix):
        raise RuntimeError(f"Compose smoke could not remove its temporary files in {service}")
    # A CLI that timed out may leave a container-side process running that writes these files
    # after removal; the smoke has failed in that case, and the disposable stack is discarded.
    return output


COLLECTION_RESERVE = 5.0


def remaining(deadline: float) -> float:
    return deadline - time.monotonic()


def run_and_collect(cli: str, container: str, service: str, prefix: str, deadline: float,
                    args: tuple[str, ...], input_body: str | None) -> str:
    expected = -1
    if input_body is not None:
        try:
            stage = container_run(cli, container, "sh", "-c", 'umask 077; cat > "$1"', "sh", prefix + ".in",
                                  input_body=input_body, timeout=remaining(deadline))
        except CliTimeout:
            raise RuntimeError(f"Compose smoke could not stage input in {service} (Docker CLI timed out)") from None
        if stage.returncode != 0:
            raise RuntimeError(f"Compose smoke could not stage input in {service}")
        expected = len(input_body.encode())
    # Launched exactly once. Neither its output nor its exit code is relied upon, and a timed-out
    # launch is not retried: the result files decide whether the command ran. A few seconds of the
    # deadline stay reserved for collecting the result of a launch whose CLI stalled afterwards.
    try:
        container_run(cli, container, "sh", "-c", RUN_TO_FILES, "sh", prefix, str(expected), *args,
                      timeout=remaining(deadline) - COLLECTION_RESERVE)
    except CliTimeout:
        pass
    while True:
        try:
            read = container_run(cli, container, "sh", "-c", READ_RESULT, "sh", prefix, timeout=remaining(deadline))
            if read.returncode == 0 and read.stdout.endswith(RESULT_END):
                break
        except CliTimeout:
            pass
        if remaining(deadline) <= 0:
            raise RuntimeError(f"Compose smoke could not collect a command result in {service}")
        time.sleep(min(0.5, max(remaining(deadline), 0)))
    status, _, output = read.stdout[:-len(RESULT_END)].partition("\n")
    if status == str(INPUT_TRANSFER_INCOMPLETE) and input_body is not None:
        raise RuntimeError(f"Compose smoke input transfer to {service} was incomplete")
    if status != "0":
        # Do not propagate curl/HTTP debug output: it may contain secrets.
        raise RuntimeError(f"Compose smoke command failed in {service}")
    return output


def remove_exec_files(cli: str, container: str, prefix: str) -> bool:
    """Removes the private files, which may hold credentials; True only if removal is confirmed."""
    names = [prefix + suffix for suffix in (".in", ".out", ".status", ".status.tmp")]
    try:
        removed = container_run(cli, container, "sh", "-c", 'rm -f "$@"; for f; do [ ! -e "$f" ] || exit 1; done',
                                "sh", *names)
    except CliTimeout:
        return False
    return removed.returncode == 0


def remove_cookie_jars(*cookie_files: str | None) -> None:
    """Removes every credential-bearing cookie jar; a pending failure wins over a removal failure."""
    pending = sys.exc_info()[1] is not None
    failed = False
    for cookie_file in cookie_files:
        if cookie_file is None:
            continue
        try:
            compose_exec("rm", "-f", cookie_file)
        except Exception:
            failed = True
    if failed and not pending:
        raise RuntimeError("Compose smoke could not remove a cookie jar")


def host_exec(*args: str, input_body: str | None = None, service: str = "backend",
              timeout: float = 45.0) -> str:
    if service == "postgres":
        kubeconfig = os.environ.get("KUBECONFIG")
        namespace = os.environ.get("SHAREWISE_K3D_SMOKE_NAMESPACE")
        kubectl = os.environ.get("KUBECTL_BIN") or "kubectl"
        if not kubeconfig or not namespace:
            raise RuntimeError("k3d API smoke is missing kubeconfig or disposable namespace")
        command = [
            kubectl, "--kubeconfig", kubeconfig, "exec", "-i", "deploy/postgres",
            "-n", namespace, "--", *args,
        ]
        try:
            completed = bounded_run(command, timeout, input_body)
        except CliTimeout:
            raise RuntimeError("k3d smoke SQL helper did not finish in time") from None
        if completed.returncode != 0:
            raise RuntimeError("k3d smoke command failed in postgres")
        return completed.stdout
    if args[:1] == ("mktemp",):
        handle, path = tempfile.mkstemp(prefix="sharewise-smoke-")
        os.close(handle)
        return path + "\n"
    if args[:1] == ("cp",) and len(args) == 3:
        Path(args[2]).write_bytes(Path(args[1]).read_bytes())
        return ""
    if args[:1] == ("cat",) and len(args) == 2:
        return Path(args[1]).read_text(encoding="utf-8")
    if args[:2] == ("rm", "-f") and len(args) == 3:
        Path(args[2]).unlink(missing_ok=True)
        return ""
    if args[:1] == ("curl",):
        try:
            completed = bounded_run(list(args), timeout, input_body)
        except CliTimeout:
            raise RuntimeError("k3d smoke curl did not finish in time") from None
        if completed.returncode != 0:
            raise RuntimeError("k3d smoke command failed in backend")
        return completed.stdout
    raise RuntimeError("Unsupported k3d smoke host command")


def edge_options(host: str, port: str) -> list[str]:
    options = ["curl", "-q", "--silent", "--show-error", "--max-time", "20",
               "--write-out", "\\n%{http_code}"]
    ca = os.environ.get("SHAREWISE_SMOKE_CA")
    if ca:
        options += ["--cacert", ca]
    else:
        options += ["--insecure"]
    connect = os.environ.get("SHAREWISE_SMOKE_CONNECT")
    if connect:
        options += ["--connect-to", connect]
    elif os.environ.get("SHAREWISE_SMOKE_TRANSPORT") != "host":
        options += ["--connect-to", f"{host}:{port}:frontend:443"]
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
    output = compose_exec(*options, url, input_body=input_body)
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
    for line in compose_exec("cat", cookie_file).splitlines():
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


def der_integer(integer: bytes) -> bytes:
    value = integer.lstrip(b"\x00") or b"\x00"
    if value[0] & 0x80:
        value = b"\x00" + value
    return b"\x02" + bytes([len(value)]) + value


def verify_es256(jwt: str, ca_pem: str, issuer: str, audience: str) -> dict:
    pieces = jwt.split(".")
    if len(pieces) != 3:
        raise RuntimeError("IAM returned a noncompact JWT")

    def decode(value: str) -> bytes:
        return base64.urlsafe_b64decode(value + "=" * (-len(value) % 4))

    header = json.loads(decode(pieces[0]))
    claims = json.loads(decode(pieces[1]))
    signature = decode(pieces[2])
    if header.get("alg") != "ES256" or header.get("typ") != "sw-iam-access+jwt":
        raise RuntimeError("Unexpected IAM JWT algorithm/type")
    chain = header.get("x5c")
    if not isinstance(chain, list) or not chain or not isinstance(chain[0], str):
        raise RuntimeError("IAM JWT is missing a certificate chain")
    if claims.get("iss") != issuer or audience not in ([claims.get("aud")] if isinstance(claims.get("aud"), str)
                                               else claims.get("aud", [])):
        raise RuntimeError("IAM JWT issuer/audience mismatch")
    if not isinstance(claims.get("exp"), int) or claims["exp"] <= time.time():
        raise RuntimeError("IAM JWT is already expired")
    if len(signature) != 64:
        raise RuntimeError("Expected ES256 raw signature")
    signature_der = der_integer(signature[:32]) + der_integer(signature[32:])
    signature_der = b"\x30" + bytes([len(signature_der)]) + signature_der
    leaf_der = base64.b64decode(chain[0])
    with tempfile.TemporaryDirectory(prefix="sharewise-iam-verify-") as dirname:
        directory = Path(dirname)
        (directory / "ca.pem").write_text(ca_pem)
        (directory / "leaf.der").write_bytes(leaf_der)
        convert = subprocess.run([
            "openssl", "x509", "-inform", "DER", "-in", str(directory / "leaf.der"),
            "-out", str(directory / "leaf.pem"),
        ], capture_output=True, check=False, timeout=CLI_TIMEOUT)
        if convert.returncode != 0:
            raise RuntimeError("IAM JWT certificate chain is not a valid X.509 certificate")
        verified = subprocess.run([
            "openssl", "verify", "-CAfile", str(directory / "ca.pem"), str(directory / "leaf.pem"),
        ], capture_output=True, check=False, timeout=CLI_TIMEOUT)
        if verified.returncode != 0:
            raise RuntimeError("IAM JWT certificate is not anchored in the exported CA")
        public = subprocess.run([
            "openssl", "x509", "-in", str(directory / "leaf.pem"), "-noout", "-pubkey",
        ], capture_output=True, check=False, timeout=CLI_TIMEOUT, text=True)
        if public.returncode != 0 or "BEGIN PUBLIC KEY" not in public.stdout:
            raise RuntimeError("IAM JWT leaf has no extractable public key")
        (directory / "public.pem").write_text(public.stdout)
        (directory / "signed").write_bytes(f"{pieces[0]}.{pieces[1]}".encode("ascii"))
        (directory / "signature").write_bytes(signature_der)
        result = subprocess.run([
            "openssl", "dgst", "-sha256", "-verify", str(directory / "public.pem"),
            "-signature", str(directory / "signature"), str(directory / "signed"),
        ], capture_output=True, check=False, timeout=CLI_TIMEOUT)
        if result.returncode != 0:
            raise RuntimeError("IAM JWT signature does not verify against the certified leaf")
    return claims


def authenticated_response(response: dict | None, public_pem: str,
                           issuer: str, audience: str) -> tuple[str, str, str]:
    if not isinstance(response, dict) or response.get("tokenType") != "Bearer":
        raise RuntimeError("IAM authentication response was unsuccessful")
    token = response.get("accessToken")
    session_id = response.get("sessionId")
    if not isinstance(token, str) or not isinstance(session_id, str):
        raise RuntimeError("IAM authentication response lacked credentials or session identity")
    canonical_uuid(session_id, "IAM session ID")
    claims = verify_es256(token, public_pem, issuer, audience)
    if claims.get("sid") != session_id:
        raise RuntimeError("IAM JWT session binding does not match the authentication response")
    return token, session_id, canonical_uuid(claims.get("sub"), "IAM user ID")


def canonical_uuid(value: object, label: str) -> str:
    if isinstance(value, str):
        try:
            if str(uuid.UUID(value)) == value:
                return value
        except ValueError:
            pass
    raise RuntimeError(f"Invalid {label} in smoke response")


def require(condition: bool, message: str) -> None:
    if not condition:
        raise RuntimeError(message)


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


def provision_group_users(*user_ids: str) -> None:
    # Temporary fixture seam until IAM-to-Group provisioning is implemented.
    # Never seed groups, memberships or invitations directly; exercise their APIs.
    values = ", ".join(f"('{canonical_uuid(user_id, 'fixture user ID')}')" for user_id in user_ids)
    compose_exec("sh", "-ec", '''
        PGPASSWORD="$(cat /run/secrets/sharewise.database.app-password)"; export PGPASSWORD
        exec psql -X -h 127.0.0.1 -U sharewise_app -d sharewise -v ON_ERROR_STOP=1 -q
    ''',
                 input_body=f"INSERT INTO groups.users (id) VALUES {values} ON CONFLICT DO NOTHING;\n",
                 service="postgres")


def group_lifecycle(host: str, port: str, owner: str, owner_id: str,
                    guest: str, guest_id: str) -> None:
    def expect(bearer, method, path, status, *, payload=None, code=None):
        actual, body = group_request(host, port, bearer, method, path, payload)
        require(actual == status, f"Group smoke {method} {path}: expected HTTP {status}, got {actual}")
        if code is not None:
            require(body is not None and body.get("code") == code,
                    f"Group smoke {method} {path}: unexpected problem code")
        if status == 204:
            require(body is None, f"Group smoke {method} {path}: expected empty response")
        elif body is None:
            raise RuntimeError(f"Group smoke {method} {path}: missing response body")
        return body

    name = "Compose smoke group"
    created = expect(owner, "POST", "/groups", 201, payload={"name": name})
    group_id = canonical_uuid(created.get("id"), "group ID")
    require(created.get("name") == name and created.get("callerRole") == "admin"
            and created.get("memberCount") == 1, "Group creation did not establish the owner membership")
    path = f"/groups/{group_id}"
    workspace_path = path + "/workspace"
    invitations_path = path + "/invitations"
    mine = expect(owner, "GET", "/groups", 200)
    require(any(item.get("id") == group_id and item.get("callerRole") == "admin"
                for item in mine.get("items", [])), "Created group missing from owner list")
    outsider = expect(guest, "GET", "/groups", 200)
    require(outsider.get("items") == [], "New invitee unexpectedly has groups")
    expect(None, "GET", workspace_path, 401, code="authentication_required")
    expect(guest, "GET", workspace_path, 404, code="group_not_found")

    issued = expect(owner, "POST", invitations_path, 201, payload={"maxUses": 1})
    invitation = issued.get("invitation") or {}
    invitation_id = canonical_uuid(invitation.get("id"), "invitation ID")
    token = issued.get("token")
    require(isinstance(token, str) and bool(token), "Invitation creation did not return a token")
    require(invitation.get("useCount") == 0 and invitation.get("maxUses") == 1,
            "Invitation creation did not establish the usage limit")
    preview = expect(guest, "POST", "/invitations/preview", 200, payload={"token": token})
    require(preview == {"groupName": name}, "Invitation preview returned unexpected group information")
    expect(guest, "GET", workspace_path, 404, code="group_not_found")
    redeemed = expect(guest, "POST", "/invitations/redeem", 200, payload={"token": token})
    require(redeemed == {"groupId": group_id, "outcome": "joined"}, "Invitation did not join the expected group")
    listing = expect(owner, "GET", invitations_path, 200)
    items = listing.get("items")
    require(token not in json.dumps(listing) and isinstance(items, list) and len(items) == 1 and isinstance(items[0], dict)
            and items[0].get("id") == invitation_id and items[0].get("useCount") == 1
            and items[0].get("maxUses") == 1
            and set(items[0]) <= {"id", "createdAt", "expiresAt", "maxUses", "useCount"},
            "Invitation listing did not reflect consumption or exposed unexpected fields")
    expect(guest, "POST", "/invitations/preview", 404, payload={"token": token}, code="group_invitation_unavailable")
    expect(guest, "GET", invitations_path, 403, code="group_admin_required")

    workspace = expect(guest, "GET", workspace_path, 200)
    members = workspace.get("members", [])
    require(workspace.get("group", {}).get("callerRole") == "member"
            and workspace.get("group", {}).get("memberCount") == 2
            and len(members) == 2
            and {member.get("userId"): member.get("role") for member in members} == {owner_id: "admin", guest_id: "member"},
            "Workspace did not expose the expected two memberships")
    guest_membership = canonical_uuid(workspace.get("callerMembershipId"), "invitee membership ID")
    require(any(member.get("id") == guest_membership and member.get("userId") == guest_id for member in members),
            "Workspace caller membership does not match invitee")
    expect(owner, "PUT", path + f"/members/{guest_membership}/role", 204, payload={"role": "admin"})
    # The previously issued guest JWT must immediately gain the new Group role.
    expect(guest, "DELETE", invitations_path + f"/{invitation_id}", 204)
    require(expect(guest, "GET", invitations_path, 200).get("items") == [], "Revoked invitation remains listed")
    owner_workspace = expect(owner, "GET", workspace_path, 200)
    owner_membership = canonical_uuid(owner_workspace.get("callerMembershipId"), "owner membership ID")
    expect(owner, "DELETE", path + f"/members/{owner_membership}", 204)
    expect(owner, "GET", workspace_path, 404, code="group_not_found")
    final = expect(guest, "GET", workspace_path, 200)
    require(final.get("group", {}).get("callerRole") == "admin" and final.get("group", {}).get("memberCount") == 1
            and [(member.get("userId"), member.get("role")) for member in final.get("members", [])] == [(guest_id, "admin")],
            "Group departure did not preserve the remaining administrator")


def finance_lifecycle(host: str, port: str, owner: str, owner_id: str,
                      guest: str, guest_id: str) -> None:
    """P4.5 FA-09: the Finance authorization flow through the real edge, Group issuer and projection."""
    def call(bearer, method, path, *, payload=None, attestation=None):
        return api_request(host, port, bearer, method, path, payload, attestation)

    def expect(bearer, method, path, status, *, payload=None, attestation=None, code=None):
        actual, body = call(bearer, method, path, payload=payload, attestation=attestation)
        require(actual == status, f"Finance smoke {method} {path}: expected HTTP {status}, got {actual}")
        if code is not None:
            actual_code = body.get("code") if body is not None else None
            require(actual_code == code, f"Finance smoke {method} {path}: expected {code}, got {actual_code}")
        require(body is not None, f"Finance smoke {method} {path}: missing response body")
        return body

    def attest(bearer, group_id):
        issued = expect(bearer, "POST", "/groups/v1/domain-principal/attestations", 200,
                        payload={"kind": "membership", "scope": group_id})
        attestation = issued.get("attestation")
        require(isinstance(attestation, str) and attestation.count(".") == 2, "Attestation issuance returned no JWT")
        return attestation

    def eventually(description, probe, timeout=60.0):
        # Group facts reach Finance through the asynchronous membership projection.
        deadline = time.monotonic() + timeout
        while True:
            result, observed = probe()
            if result is not None:
                return result
            require(time.monotonic() < deadline,
                    f"Finance smoke: timed out waiting for {description}; last observed {observed}")
            time.sleep(1)

    created = expect(owner, "POST", "/groups/v1/groups", 201, payload={"name": "Compose finance smoke"})
    group_id = canonical_uuid(created.get("id"), "group ID")
    issued = expect(owner, "POST", f"/groups/v1/groups/{group_id}/invitations", 201, payload={"maxUses": 1})
    redeemed = expect(guest, "POST", "/groups/v1/invitations/redeem", 200, payload={"token": issued.get("token")})
    require(redeemed == {"groupId": group_id, "outcome": "joined"}, "Finance smoke invitation did not join the group")
    finance = f"/finance/v1/groups/{group_id}"

    challenge = expect(owner, "GET", finance + "/balances", 401, code="attestation_required")
    authorization = challenge.get("authorization") or {}
    require(authorization.get("requirementId") == "group-membership"
            and authorization.get("credential") == {"authority": "groups", "kind": "membership", "scope": group_id},
            "Finance challenge did not name the group membership credential")
    owner_evidence = attest(owner, group_id)
    guest_evidence = attest(guest, group_id)

    def both_active():
        status, body = call(owner, "GET", finance + "/actors", attestation=owner_evidence)
        code = body.get("code") if body is not None else None
        if status == 409 and code == "finance_group_not_ready":
            return None, f"HTTP {status} {code}"
        require(status == 200 and body is not None, f"Finance smoke actors: unexpected HTTP {status} {code}")
        states = {item.get("userId"): item.get("status") for item in body.get("items", [])}
        return (states if states == {owner_id: "active", guest_id: "active"} else None), states
    eventually("both Finance actors", both_active)
    # Fresh evidence, so the remaining steps never depend on how long the projection took.
    owner_evidence = attest(owner, group_id)
    guest_evidence = attest(guest, group_id)
    if os.environ.get("SHAREWISE_SMOKE_TRANSPORT") == "host":
        distinct = [attest(owner, group_id) for _ in range(5)]
        require(len(set(distinct)) == 5, "C10 attestations were not five distinct JWTs")
        four_status, _ = call(owner, "GET", finance + "/balances", attestation=",".join(distinct[:4]))
        require(four_status == 200, "Four valid supplementary credentials within the budget were rejected")
        over_count, over_body = call(owner, "GET", finance + "/balances", attestation=",".join(distinct))
        require(over_count == 401, "Max-count attestation combination was not rejected at the live edge")
        require(isinstance(over_body, dict) and over_body.get("code") == "invalid_attestation",
                "Max-count attestation combination did not fail as invalid_attestation")

    expect(owner, "GET", finance + "/balances", 401, attestation=guest_evidence, code="invalid_attestation")
    created_expense = expect(guest, "POST", finance + "/expenses", 201, attestation=guest_evidence, payload={
        "name": "Smoke dinner", "totalAmountMinor": 1000, "splitStrategy": "equal",
        "participantIds": [owner_id, guest_id]})
    require(created_expense.get("groupId") == group_id and created_expense.get("revision") == "0000000000000001",
            "Expense creation did not return the first revision")
    expense_key = canonical_uuid(created_expense.get("key"), "expense key")
    listing = expect(owner, "GET", finance + "/expenses", 200, attestation=owner_evidence)
    require([item.get("key") for item in listing.get("items", [])] == [expense_key], "Expense missing from the list")
    balances = expect(owner, "GET", finance + "/balances", 200, attestation=owner_evidence)
    positions = {item.get("userId"): (item.get("balance") or {}).get("amountMinor") for item in balances.get("items", [])}
    require(balances.get("revision") == "0000000000000001" and positions == {owner_id: "-500", guest_id: "500"},
            "Balances do not reflect the equal split")

    transition = {"newState": "closed", "expectedRevision": "0000000000000001"}
    expect(guest, "POST", finance + "/transitions", 403, attestation=guest_evidence, payload=transition,
           code="finance_administrator_required")
    closed = expect(owner, "POST", finance + "/transitions", 200, attestation=owner_evidence, payload=transition)
    require(closed == {"groupId": group_id, "revision": "0000000000000002", "state": "closed"},
            "Close did not return the committed transition")
    expect(guest, "POST", finance + "/expenses", 409, attestation=guest_evidence, code="finance_group_not_open", payload={
        "name": "Late taxi", "totalAmountMinor": 200, "splitStrategy": "equal", "participantIds": [guest_id]})
    reopened = expect(owner, "POST", finance + "/transitions", 200, attestation=owner_evidence,
                      payload={"newState": "open", "expectedRevision": "0000000000000002"})
    require(reopened.get("state") == "open" and reopened.get("revision") == "0000000000000003", "Reopen failed")


SMOKE_DISPLAY_NAME = "Smoke participant"


def profile_lifecycle(host: str, port: str, owner: str, owner_id: str,
                      guest: str, guest_id: str) -> None:
    # No Group projection or membership is needed for authenticated-public lookup.
    route = "/iam/v1/profiles/lookup"
    unknown = str(uuid.uuid4())
    payload = {"userIds": [owner_id, guest_id, owner_id, unknown]}
    status, _ = api_request(host, port, None, "POST", route, payload)
    require(status == 401, "Anonymous profile lookup was not denied")
    status, found = api_request(host, port, guest, "POST", route, payload)
    require(status == 200 and found == {"profiles": [
        {"userId": owner_id, "displayName": SMOKE_DISPLAY_NAME},
        {"userId": guest_id, "displayName": SMOKE_DISPLAY_NAME},
    ]}, "Profile lookup did not preserve distinct IDs, names and the minimal response contract")
    renamed = "Smoke participant renamed"
    status, own = api_request(host, port, owner, "PATCH", "/iam/v1/account", {"displayName": renamed})
    require(status == 200 and isinstance(own, dict) and own.get("userId") == owner_id
            and own.get("displayName") == renamed, "Own profile rename was unsuccessful")
    status, found = api_request(host, port, guest, "POST", route, payload)
    require(status == 200 and found == {"profiles": [
        {"userId": owner_id, "displayName": renamed},
        {"userId": guest_id, "displayName": SMOKE_DISPLAY_NAME},
    ]}, "Renamed profile was not visible through authenticated lookup")


def exercise_groups(args: argparse.Namespace, origin: str, public: str, owner: str, owner_id: str) -> None:
    cookie_file = compose_exec("mktemp", "/tmp/sharewise-group-cookie.XXXXXXXX").strip()
    try:
        status, response = mutate(args.host, args.port, cookie_file, "register", origin,
                                  {"email": f"smoke-{secrets.token_hex(12)}@example.invalid",
                                   "password": secrets.token_urlsafe(32), "displayName": SMOKE_DISPLAY_NAME})
        require(status == 201, "Group invitee registration failed")
        guest, session_id, guest_id = authenticated_response(response, public, args.issuer, args.audience)
        require(guest_id != owner_id, "Group smoke requires distinct accounts")
        profile_lifecycle(args.host, args.port, owner, owner_id, guest, guest_id)
        provision_group_users(owner_id, guest_id)
        group_lifecycle(args.host, args.port, owner, owner_id, guest, guest_id)
        finance_lifecycle(args.host, args.port, owner, owner_id, guest, guest_id)
        status, body = mutate(args.host, args.port, cookie_file, "logout", origin, {"expectedSessionId": session_id})
        require(status == 204 and body is None and refresh_cookie(cookie_file) is None, "Group invitee logout failed")
    finally:
        remove_cookie_jars(cookie_file)
    print("Profile HTTPS lookup and rename, Group creation, access control, invitation, membership and departure checks passed.")
    print("Finance challenge, attestation, projection, expense, balance and lifecycle checks passed.")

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
    cookie_file = compose_exec("mktemp", "/tmp/sharewise-iam-cookie.XXXXXXXX").strip()
    retained_cookie_file = None
    try:
        email = f"smoke-{secrets.token_hex(12)}@example.invalid"
        password = secrets.token_urlsafe(32)
        payload = {"email": email, "password": password}
        origin = f"https://{args.host}:{args.port}"
        public_file = os.environ.get("SHAREWISE_SMOKE_IAM_PUBLIC_KEY")
        try:
            if public_file:
                public = Path(public_file).read_text(encoding="utf-8")
            else:
                public = subprocess.run([str(Path(__file__).resolve().parent / "iam-keys.sh"), "export"],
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
        retained_cookie_file = compose_exec("mktemp", "/tmp/sharewise-iam-retained.XXXXXXXX").strip()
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
        remove_cookie_jars(retained_cookie_file, cookie_file)
    print("IAM HTTPS registration, login, refresh rotation, logout and ES256 verification passed.")


if __name__ == "__main__":
    main()

"""JWT and identifier helpers for the API smoke."""

from __future__ import annotations

import base64
import json
from pathlib import Path
import subprocess
import tempfile
import time
import uuid

from .constants import CLI_TIMEOUT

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



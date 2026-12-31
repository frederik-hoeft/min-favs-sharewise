"""Pinned cert-manager install and per-namespace CA bootstrap for local k3d."""

from __future__ import annotations

import base64
import hashlib
import json
import os
import shutil
import socket
import ssl
import subprocess
import sys
import tempfile
import threading
import time
import urllib.request
from collections.abc import Callable, Mapping, Sequence
from http.server import BaseHTTPRequestHandler, HTTPServer
from pathlib import Path

_K3D = Path(__file__).resolve().parent
if str(_K3D) not in sys.path:
    sys.path.insert(0, str(_K3D))

from launch import load_versions, versions_path  # noqa: E402
from runtime import (  # noqa: E402
    ClusterError,
    Execute,
    _kubectl,
    _require_ok,
    inspect_namespaced,
    progress,
    reset_command,
)

CA_SECRETS = ("credential-signing-ca", "transport-ca")
CERTIFICATE_NAMES = (
    "iam-signing",
    "groups-signing",
    "finance-service-signing",
    "groups-service-signing",
    "finance-messaging-gateway-signing",
    "transport-backend",
)
SIGNING_CERTIFICATE_NAMES = tuple(name for name in CERTIFICATE_NAMES if name != "transport-backend")
MOUNTED_LEAVES = {
    "iam-signing": "/run/iam/private/leaf.pem",
    "groups-signing": "/run/groups/private/leaf.pem",
}
LEGACY_KEY_PVCS = (
    "iam-signing-private",
    "iam-verification-public",
    "groups-signing-private",
    "groups-verification-public",
)
_CA_SUBJECTS = {
    "credential": "ShareWise Credential Signing CA",
    "transport": "ShareWise Transport CA",
}


def namespace_cas_present(
    plan: Mapping[str, object],
    tools: Mapping[str, str],
    run: Execute,
    namespace: str,
) -> bool:
    secrets = [
        inspect_namespaced(plan, tools, run, "secret", name, namespace)
        for name in CA_SECRETS
    ]
    configmaps = [
        inspect_namespaced(plan, tools, run, "configmap", name, namespace)
        for name in CA_SECRETS
    ]
    if any(secrets) or any(configmaps):
        if not (all(secrets) and all(configmaps)):
            raise ClusterError(
                f"Partial PKI CA material in {namespace}; restore the Credential "
                "Signing and Transport CA secrets and configmaps or run "
                f"{reset_command(plan)}."
            )
        return True
    return False


def ensure_cert_manager(
    plan: Mapping[str, object],
    tools: Mapping[str, str],
    run: Execute,
) -> None:
    if inspect_namespaced(plan, tools, run, "deployment", "cert-manager", "cert-manager"):
        _wait_cert_manager(plan, tools, run)
        return
    versions = load_versions(versions_path(Path(str(plan["checkout"]))))
    for key in ("CERT_MANAGER_VERSION", "CERT_MANAGER_MANIFEST_URL", "CERT_MANAGER_MANIFEST_SHA256"):
        if key not in versions or not versions[key]:
            raise ClusterError(f"Missing required version key: {key}")
    manifest = _cached_cert_manager_manifest(plan, versions)
    progress(f"Installing cert-manager {versions['CERT_MANAGER_VERSION']}")
    _kubectl(plan, tools, run, ["apply", "-f", str(manifest)])
    _wait_cert_manager(plan, tools, run)


def ensure_namespace_cas(
    plan: Mapping[str, object],
    tools: Mapping[str, str],
    run: Execute,
    namespace: str,
    *,
    established: bool = False,
) -> None:
    if namespace_cas_present(plan, tools, run, namespace):
        return
    if established:
        legacy = [
            inspect_namespaced(plan, tools, run, "pvc", name, namespace)
            for name in LEGACY_KEY_PVCS
        ]
        if not any(legacy):
            raise ClusterError(
                f"Established deployment {namespace} is missing Credential Signing or Transport CA "
                "material; refusing to generate replacement roots. Restore the CA secrets or run "
                f"{reset_command(plan)}."
            )
        progress(f"Cutting {namespace} over from key-init volumes to cert-manager CAs")
    progress(f"Bootstrapping deployment CAs in {namespace}")
    _install_cas(plan, tools, run, namespace)
    _retire_legacy_key_pvcs(plan, tools, run, namespace)


def replace_namespace_cas(
    plan: Mapping[str, object],
    tools: Mapping[str, str],
    run: Execute,
    namespace: str,
) -> None:
    """Privileged emergency root replacement. Reissues every leaf under new CAs."""
    kube = ["--kubeconfig", str(plan["kubeconfig"])]
    progress(f"Replacing Credential Signing and Transport CAs in {namespace}")
    previous_serials = {
        name: _secret_leaf_serial(plan, tools, run, namespace, name)
        for name in CERTIFICATE_NAMES
        if inspect_namespaced(plan, tools, run, "secret", name, namespace)
    }
    for name in CA_SECRETS:
        run([
            tools["kubectl"], *kube, "delete", "secret", name,
            "-n", namespace, "--ignore-not-found=true", "--wait=true",
        ])
        run([
            tools["kubectl"], *kube, "delete", "configmap", name,
            "-n", namespace, "--ignore-not-found=true", "--wait=true",
        ])
    for name in CERTIFICATE_NAMES:
        run([
            tools["kubectl"], *kube, "delete", "secret", name,
            "-n", namespace, "--ignore-not-found=true", "--wait=false",
        ])
    _install_cas(plan, tools, run, namespace)
    wait_reissued_leaves(plan, tools, run, namespace, previous_serials=previous_serials)


def _install_cas(
    plan: Mapping[str, object],
    tools: Mapping[str, str],
    run: Execute,
    namespace: str,
) -> None:
    scratch = Path(tempfile.mkdtemp(prefix="sharewise-pki-", dir=str(plan["state_dir"])))
    try:
        os.chmod(scratch, 0o700)
        for purpose, secret_name in (
            ("credential", "credential-signing-ca"),
            ("transport", "transport-ca"),
        ):
            cert, key = _issue_ca_files(purpose, scratch)
            kube = ["--kubeconfig", str(plan["kubeconfig"])]
            _require_ok(
                run([
                    tools["kubectl"], *kube, "create", "secret", "tls", secret_name,
                    "-n", namespace,
                    "--cert", str(cert),
                    "--key", str(key),
                ]),
                f"create {secret_name} CA secret",
            )
            _require_ok(
                run([
                    tools["kubectl"], *kube, "create", "configmap", secret_name,
                    "-n", namespace,
                    "--from-file", f"ca.pem={cert}",
                ]),
                f"create {secret_name} public trust",
            )
    finally:
        shutil.rmtree(scratch, ignore_errors=True)


class LeafExpectation:
    """Certified identity a reissued leaf Secret must present."""

    def __init__(
        self,
        secret_name: str,
        ca_name: str,
        uris: Sequence[str],
        dns_names: Sequence[str],
    ) -> None:
        self.secret_name = secret_name
        self.ca_name = ca_name
        self.uris = tuple(uris)
        self.dns_names = tuple(dns_names)


def leaf_expectation(certificate: Mapping[str, object]) -> LeafExpectation:
    metadata = certificate.get("metadata")
    spec = certificate.get("spec")
    if not isinstance(metadata, Mapping) or not isinstance(spec, Mapping):
        raise ClusterError("Certificate object is missing metadata or spec")
    issuer_ref = spec.get("issuerRef")
    issuer = issuer_ref.get("name") if isinstance(issuer_ref, Mapping) else None
    if not isinstance(issuer, str) or issuer not in CA_SECRETS:
        raise ClusterError(f"Certificate {metadata.get('name')} issuer is not a deployment CA")
    return LeafExpectation(
        secret_name=str(spec.get("secretName") or metadata["name"]),
        ca_name=issuer,
        uris=tuple(spec.get("uris") or ()),
        dns_names=tuple(spec.get("dnsNames") or ()),
    )


def assert_leaf_material(
    ca_pem: str,
    cert_pem: str,
    key_pem: str,
    expected: LeafExpectation,
    *,
    previous_serial: str = "",
) -> str:
    """Return the leaf serial after proving CA, key and SAN identity."""
    leaf = _first_certificate_pem(cert_pem)
    serial = _pem_serial(leaf)
    if previous_serial and serial == previous_serial:
        raise ClusterError(f"{expected.secret_name} still presents the pre-replacement leaf {serial}")
    scratch = Path(tempfile.mkdtemp(prefix="sharewise-leaf-"))
    try:
        os.chmod(scratch, 0o700)
        ca_file = scratch / "ca.pem"
        leaf_file = scratch / "leaf.pem"
        key_file = scratch / "key.pem"
        ca_file.write_text(ca_pem, encoding="utf-8")
        leaf_file.write_text(leaf, encoding="utf-8")
        key_file.write_text(key_pem, encoding="utf-8")
        os.chmod(key_file, 0o600)
        verified = subprocess.run(
            ["openssl", "verify", "-CAfile", str(ca_file), str(leaf_file)],
            check=False,
            capture_output=True,
            text=True,
        )
        if verified.returncode != 0:
            raise ClusterError(
                f"{expected.secret_name} does not validate against {expected.ca_name}: "
                f"{verified.stderr.strip() or verified.stdout.strip()}"
            )
        cert_pub = subprocess.run(
            ["openssl", "x509", "-in", str(leaf_file), "-noout", "-pubkey"],
            check=False,
            capture_output=True,
            text=True,
        )
        key_pub = subprocess.run(
            ["openssl", "pkey", "-in", str(key_file), "-pubout"],
            check=False,
            capture_output=True,
            text=True,
        )
        if cert_pub.returncode != 0 or key_pub.returncode != 0 or cert_pub.stdout != key_pub.stdout:
            raise ClusterError(f"{expected.secret_name} certificate does not match its private key")
        san = subprocess.run(
            ["openssl", "x509", "-in", str(leaf_file), "-noout", "-ext", "subjectAltName"],
            check=False,
            capture_output=True,
            text=True,
        )
        uris, dns_names = _parse_san(san.stdout if san.returncode == 0 else "")
        if expected.uris and tuple(sorted(uris)) != tuple(sorted(expected.uris)):
            raise ClusterError(
                f"{expected.secret_name} URI SAN {uris} does not match {expected.uris}"
            )
        if expected.dns_names and tuple(sorted(dns_names)) != tuple(sorted(expected.dns_names)):
            raise ClusterError(
                f"{expected.secret_name} DNS SAN {dns_names} does not match {expected.dns_names}"
            )
        if expected.uris and not uris:
            raise ClusterError(f"{expected.secret_name} is missing the certified URI SAN")
        if expected.dns_names and not dns_names:
            raise ClusterError(f"{expected.secret_name} is missing the certified DNS SAN")
    finally:
        shutil.rmtree(scratch, ignore_errors=True)
    return serial


def assert_hostname_verified_https(
    ca_pem: str,
    cert_pem: str,
    key_pem: str,
    hostname: str,
) -> None:
    """Serve the leaf over TLS and require hostname-verified success against this CA."""
    scratch = Path(tempfile.mkdtemp(prefix="sharewise-https-"))
    server: HTTPServer | None = None
    thread: threading.Thread | None = None
    try:
        os.chmod(scratch, 0o700)
        ca_file = scratch / "ca.pem"
        cert_file = scratch / "leaf.pem"
        key_file = scratch / "key.pem"
        ca_file.write_text(ca_pem, encoding="utf-8")
        cert_file.write_text(_first_certificate_pem(cert_pem), encoding="utf-8")
        key_file.write_text(key_pem, encoding="utf-8")
        os.chmod(key_file, 0o600)
        context = ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER)
        context.load_cert_chain(str(cert_file), str(key_file))

        class Handler(BaseHTTPRequestHandler):
            def do_GET(self) -> None:
                body = b"ok"
                self.send_response(200)
                self.send_header("Content-Length", str(len(body)))
                self.end_headers()
                self.wfile.write(body)

            def log_message(self, format: str, *args: object) -> None:
                return

        server = HTTPServer(("127.0.0.1", 0), Handler)
        server.socket = context.wrap_socket(server.socket, server_side=True)
        thread = threading.Thread(target=server.serve_forever, daemon=True)
        thread.start()
        port = server.server_address[1]
        trusted = ssl.create_default_context(cafile=str(ca_file))
        try:
            with socket.create_connection(("127.0.0.1", port), timeout=5) as raw:
                with trusted.wrap_socket(raw, server_hostname=hostname) as tls:
                    tls.sendall(
                        f"GET / HTTP/1.1\r\nHost: {hostname}\r\nConnection: close\r\n\r\n".encode("ascii")
                    )
                    response = tls.recv(64)
        except ssl.SSLError as error:
            raise ClusterError(f"Hostname-verified HTTPS fixture failed for {hostname}: {error}") from error
        if b"200" not in response:
            raise ClusterError(f"Hostname-verified HTTPS fixture did not succeed for {hostname}")
    finally:
        if server is not None:
            server.shutdown()
            server.server_close()
        if thread is not None:
            thread.join(timeout=2)
        shutil.rmtree(scratch, ignore_errors=True)


def wait_certificates(
    plan: Mapping[str, object],
    tools: Mapping[str, str],
    run: Execute,
    namespace: str,
) -> None:
    wait_reissued_leaves(plan, tools, run, namespace)


def wait_reissued_leaves(
    plan: Mapping[str, object],
    tools: Mapping[str, str],
    run: Execute,
    namespace: str,
    *,
    previous_serials: Mapping[str, str] | None = None,
    timeout: float = 180,
    pause: Callable[[float], None] = time.sleep,
    clock: Callable[[], float] = time.monotonic,
    names: Sequence[str] = CERTIFICATE_NAMES,
) -> dict[str, str]:
    """Poll until each Certificate Secret matches the replacement CA and identity."""
    previous = dict(previous_serials or {})
    deadline = clock() + timeout
    last_error = "leaf Secrets were not reissued"
    serials: dict[str, str] = {}
    while clock() < deadline:
        try:
            serials = {}
            for name in names:
                serials[name] = _load_and_verify_leaf(
                    plan, tools, run, namespace, name, previous.get(name, ""),
                )
            return serials
        except ClusterError as error:
            last_error = str(error)
            pause(2)
    raise ClusterError(
        f"Timed out waiting for reissued leaf material in {namespace}: {last_error}"
    )


def _load_and_verify_leaf(
    plan: Mapping[str, object],
    tools: Mapping[str, str],
    run: Execute,
    namespace: str,
    name: str,
    previous_serial: str,
) -> str:
    certificate = json.loads(_kubectl(plan, tools, run, ["get", "certificate", name, "-n", namespace, "-o", "json"]))
    expected = leaf_expectation(certificate)
    secret = json.loads(
        _kubectl(plan, tools, run, ["get", "secret", expected.secret_name, "-n", namespace, "-o", "json"])
    )
    data = secret.get("data") if isinstance(secret, Mapping) else None
    if not isinstance(data, Mapping) or "tls.crt" not in data or "tls.key" not in data:
        raise ClusterError(f"Secret {expected.secret_name} is missing tls.crt/tls.key")
    ca = json.loads(_kubectl(plan, tools, run, ["get", "configmap", expected.ca_name, "-n", namespace, "-o", "json"]))
    ca_data = ca.get("data") if isinstance(ca, Mapping) else None
    if not isinstance(ca_data, Mapping) or "ca.pem" not in ca_data:
        raise ClusterError(f"ConfigMap {expected.ca_name} is missing ca.pem")
    cert_pem = _b64_text(data["tls.crt"])
    key_pem = _b64_text(data["tls.key"])
    return assert_leaf_material(
        str(ca_data["ca.pem"]),
        cert_pem,
        key_pem,
        expected,
        previous_serial=previous_serial,
    )


def _secret_leaf_serial(
    plan: Mapping[str, object],
    tools: Mapping[str, str],
    run: Execute,
    namespace: str,
    name: str,
) -> str:
    secret = json.loads(_kubectl(plan, tools, run, ["get", "secret", name, "-n", namespace, "-o", "json"]))
    data = secret.get("data") if isinstance(secret, Mapping) else None
    if not isinstance(data, Mapping) or "tls.crt" not in data:
        raise ClusterError(f"Secret {name} is missing tls.crt")
    return _pem_serial(_first_certificate_pem(_b64_text(data["tls.crt"])))


def _b64_text(value: object) -> str:
    if not isinstance(value, str) or not value:
        raise ClusterError("Secret payload is not base64 text")
    return base64.b64decode(value).decode("utf-8")


def _first_certificate_pem(block: str) -> str:
    begin = "-----BEGIN CERTIFICATE-----"
    end = "-----END CERTIFICATE-----"
    start = block.find(begin)
    stop = block.find(end, start)
    if start < 0 or stop < 0:
        raise ClusterError("Certificate material is not PEM")
    return block[start:stop + len(end)] + "\n"


def _pem_serial(cert_pem: str) -> str:
    decoded = subprocess.run(
        ["openssl", "x509", "-noout", "-serial"],
        input=cert_pem,
        check=False,
        capture_output=True,
        text=True,
    )
    if decoded.returncode != 0 or not decoded.stdout.strip():
        raise ClusterError("Certificate serial could not be read")
    return decoded.stdout.strip()


def _parse_san(text: str) -> tuple[list[str], list[str]]:
    uris: list[str] = []
    dns_names: list[str] = []
    for raw in text.replace("\n", " ").split(","):
        item = raw.strip()
        if item.startswith("URI:"):
            uris.append(item[4:].strip())
        elif "URI:" in item:
            uris.append(item[item.index("URI:") + 4:].strip())
        if item.startswith("DNS:"):
            dns_names.append(item[4:].strip())
        elif "DNS:" in item:
            dns_names.append(item[item.index("DNS:") + 4:].strip())
    return uris, dns_names


def _wait_cert_manager(
    plan: Mapping[str, object],
    tools: Mapping[str, str],
    run: Execute,
) -> None:
    for name in ("cert-manager", "cert-manager-webhook", "cert-manager-cainjector"):
        _kubectl(
            plan,
            tools,
            run,
            [
                "wait",
                "--for=condition=Available",
                f"deployment/{name}",
                "-n",
                "cert-manager",
                "--timeout=180s",
            ],
        )


def _cached_cert_manager_manifest(
    plan: Mapping[str, object],
    versions: Mapping[str, str],
) -> Path:
    cache = Path(str(plan["state_dir"])) / "cache"
    cache.mkdir(parents=True, exist_ok=True)
    dest = cache / f"cert-manager-{versions['CERT_MANAGER_VERSION']}.yaml"
    expected = versions["CERT_MANAGER_MANIFEST_SHA256"]
    if dest.is_file() and _sha256(dest) == expected:
        return dest
    url = versions["CERT_MANAGER_MANIFEST_URL"]
    if not url.startswith("https://github.com/cert-manager/cert-manager/releases/download/"):
        raise ClusterError("cert-manager manifest URL is not the pinned GitHub release")
    tmp = dest.with_suffix(".yaml.partial")
    try:
        urllib.request.urlretrieve(url, tmp)
        actual = _sha256(tmp)
        if actual != expected:
            raise ClusterError(
                f"cert-manager manifest checksum mismatch: expected {expected}, got {actual}"
            )
        tmp.replace(dest)
    finally:
        if tmp.exists():
            tmp.unlink(missing_ok=True)
    return dest


def _issue_ca_files(purpose: str, scratch: Path) -> tuple[Path, Path]:
    directory = scratch / purpose
    directory.mkdir(parents=True)
    key = directory / "ca.key"
    cert = directory / "ca.pem"
    subject = _CA_SUBJECTS[purpose]
    _require_ok(
        subprocess.run(
            [
                "openssl", "genpkey", "-algorithm", "EC",
                "-pkeyopt", "ec_paramgen_curve:prime256v1",
                "-out", str(key),
            ],
            check=False, capture_output=True, text=True,
        ),
        f"generate {purpose} CA key",
    )
    os.chmod(key, 0o600)
    _require_ok(
        subprocess.run(
            [
                "openssl", "req", "-new", "-x509", "-key", str(key), "-days", "1825",
                "-subj", f"/CN={subject}",
                "-addext", "basicConstraints=critical,CA:TRUE",
                "-addext", "keyUsage=critical,keyCertSign,cRLSign",
                "-out", str(cert),
            ],
            check=False, capture_output=True, text=True,
        ),
        f"issue {purpose} CA certificate",
    )
    os.chmod(cert, 0o644)
    return cert, key


def _retire_legacy_key_pvcs(
    plan: Mapping[str, object],
    tools: Mapping[str, str],
    run: Execute,
    namespace: str,
) -> None:
    kube = ["--kubeconfig", str(plan["kubeconfig"])]
    for name in LEGACY_KEY_PVCS:
        run([
            tools["kubectl"], *kube, "delete", "pvc", name,
            "-n", namespace, "--ignore-not-found=true", "--wait=false",
        ])


def _sha256(path: Path) -> str:
    digest = hashlib.sha256()
    with path.open("rb") as handle:
        for chunk in iter(lambda: handle.read(1024 * 1024), b""):
            digest.update(chunk)
    return digest.hexdigest()

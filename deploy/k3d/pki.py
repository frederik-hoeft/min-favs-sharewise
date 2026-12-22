"""Pinned cert-manager install and per-namespace CA bootstrap for local k3d."""

from __future__ import annotations

import hashlib
import os
import shutil
import subprocess
import sys
import tempfile
import urllib.request
from collections.abc import Mapping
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
)

CA_SECRETS = ("credential-signing-ca", "transport-ca")
CERTIFICATE_NAMES = (
    "iam-signing",
    "groups-signing",
    "finance-service-signing",
    "groups-service-signing",
    "transport-backend",
)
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
                "Signing and Transport CA secrets and configmaps or run k3d.sh destroy --yes."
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
                "k3d.sh destroy --yes."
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
    wait_certificates(plan, tools, run, namespace)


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


def wait_certificates(
    plan: Mapping[str, object],
    tools: Mapping[str, str],
    run: Execute,
    namespace: str,
) -> None:
    for name in CERTIFICATE_NAMES:
        _kubectl(
            plan,
            tools,
            run,
            [
                "wait",
                "--for=condition=Ready",
                f"certificate/{name}",
                "-n",
                namespace,
                "--timeout=180s",
            ],
        )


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

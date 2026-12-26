"""Daemon-free replacement-CA leaf verification (H1-F5 T38)."""

from __future__ import annotations

import importlib.util
import os
from pathlib import Path
import shutil
import subprocess
import sys
import tempfile
from types import SimpleNamespace
import unittest

ROOT = Path(__file__).resolve().parents[2]
K3D = ROOT / "deploy" / "k3d"


def load(name: str, path: Path):
    spec = importlib.util.spec_from_file_location(name, path)
    module = importlib.util.module_from_spec(spec)
    assert spec.loader is not None
    sys.modules[name] = module
    spec.loader.exec_module(module)
    return module


pki = load("k3d_pki_tests", K3D / "pki.py")


def _run(argv: list[str], **kwargs) -> subprocess.CompletedProcess[str]:
    return subprocess.run(argv, check=True, capture_output=True, text=True, **kwargs)


def _issue_ca(directory: Path, subject: str) -> tuple[Path, Path]:
    directory.mkdir(parents=True, exist_ok=True)
    key = directory / "ca.key"
    cert = directory / "ca.pem"
    _run([
        "openssl", "genpkey", "-algorithm", "EC", "-pkeyopt", "ec_paramgen_curve:prime256v1",
        "-out", str(key),
    ])
    os.chmod(key, 0o600)
    _run([
        "openssl", "req", "-new", "-x509", "-key", str(key), "-days", "365",
        "-subj", f"/CN={subject}",
        "-addext", "basicConstraints=critical,CA:TRUE",
        "-addext", "keyUsage=critical,keyCertSign,cRLSign",
        "-out", str(cert),
    ])
    return cert, key


def _issue_leaf(directory: Path, ca: Path, ca_key: Path, san: str) -> tuple[Path, Path]:
    directory.mkdir(parents=True, exist_ok=True)
    key = directory / "leaf.key"
    csr = directory / "leaf.csr"
    cert = directory / "leaf.pem"
    _run([
        "openssl", "genpkey", "-algorithm", "EC", "-pkeyopt", "ec_paramgen_curve:prime256v1",
        "-out", str(key),
    ])
    os.chmod(key, 0o600)
    _run([
        "openssl", "req", "-new", "-key", str(key), "-subj", "/CN=leaf",
        "-addext", f"subjectAltName={san}", "-out", str(csr),
    ])
    _run([
        "openssl", "x509", "-req", "-in", str(csr), "-CA", str(ca), "-CAkey", str(ca_key),
        "-CAcreateserial", "-days", "7", "-copy_extensions", "copy", "-out", str(cert),
    ])
    return cert, key


class LeafMaterialTests(unittest.TestCase):
    def setUp(self) -> None:
        self.scratch = Path(tempfile.mkdtemp(prefix="sharewise-leaf-test-"))
        os.chmod(self.scratch, 0o700)

    def tearDown(self) -> None:
        shutil.rmtree(self.scratch, ignore_errors=True)

    def test_signing_leaf_matches_ca_key_and_uri_san(self) -> None:
        ca, ca_key = _issue_ca(self.scratch / "ca", "ShareWise Credential Signing CA")
        uri = "urn:sharewise:signer:iam:access:iam-local-1"
        leaf_dir = self.scratch / "leaf"
        leaf_dir.mkdir()
        cert, key = _issue_leaf(leaf_dir, ca, ca_key, f"URI:{uri}")
        expected = pki.LeafExpectation("iam-signing", "credential-signing-ca", (uri,), ())
        serial = pki.assert_leaf_material(ca.read_text(), cert.read_text(), key.read_text(), expected)
        self.assertTrue(serial.startswith("serial="))

    def test_wrong_ca_old_leaf_missing_san_and_mismatched_key_fail(self) -> None:
        ca, ca_key = _issue_ca(self.scratch / "ca", "ShareWise Credential Signing CA")
        other, other_key = _issue_ca(self.scratch / "other", "Other CA")
        uri = "urn:sharewise:signer:iam:access:iam-local-1"
        good_dir = self.scratch / "good"
        good_dir.mkdir()
        cert, key = _issue_leaf(good_dir, ca, ca_key, f"URI:{uri}")
        expected = pki.LeafExpectation("iam-signing", "credential-signing-ca", (uri,), ())
        with self.assertRaises(pki.ClusterError) as wrong_ca:
            pki.assert_leaf_material(other.read_text(), cert.read_text(), key.read_text(), expected)
        self.assertIn("does not validate", str(wrong_ca.exception))
        serial = pki.assert_leaf_material(ca.read_text(), cert.read_text(), key.read_text(), expected)
        with self.assertRaises(pki.ClusterError) as stale:
            pki.assert_leaf_material(
                ca.read_text(), cert.read_text(), key.read_text(), expected, previous_serial=serial,
            )
        self.assertIn("pre-replacement leaf", str(stale.exception))
        other_leaf_dir = self.scratch / "other-leaf"
        other_leaf_dir.mkdir()
        wrong_san, wrong_key = _issue_leaf(
            other_leaf_dir, ca, ca_key, "URI:urn:sharewise:signer:iam:access:iam-main",
        )
        with self.assertRaises(pki.ClusterError) as san:
            pki.assert_leaf_material(ca.read_text(), wrong_san.read_text(), wrong_key.read_text(), expected)
        self.assertIn("URI SAN", str(san.exception))
        with self.assertRaises(pki.ClusterError) as mismatch:
            pki.assert_leaf_material(ca.read_text(), cert.read_text(), wrong_key.read_text(), expected)
        self.assertIn("does not match its private key", str(mismatch.exception))

    def test_transport_leaf_serves_hostname_verified_https(self) -> None:
        ca, ca_key = _issue_ca(self.scratch / "transport-ca", "ShareWise Transport CA")
        leaf_dir = self.scratch / "transport-leaf"
        leaf_dir.mkdir()
        dns = "backend"
        cert, key = _issue_leaf(
            leaf_dir, ca, ca_key,
            f"DNS:{dns},DNS:backend.sharewise.svc,DNS:backend.sharewise.svc.cluster.local",
        )
        expected = pki.LeafExpectation(
            "transport-backend",
            "transport-ca",
            (),
            (dns, "backend.sharewise.svc", "backend.sharewise.svc.cluster.local"),
        )
        pki.assert_leaf_material(ca.read_text(), cert.read_text(), key.read_text(), expected)
        pki.assert_hostname_verified_https(ca.read_text(), cert.read_text(), key.read_text(), dns)
        other, _other_key = _issue_ca(self.scratch / "old-transport", "Old Transport CA")
        with self.assertRaises(pki.ClusterError) as withdrawn:
            pki.assert_hostname_verified_https(other.read_text(), cert.read_text(), key.read_text(), dns)
        self.assertIn("Hostname-verified HTTPS fixture failed", str(withdrawn.exception))


class WaitReissuedLeavesTests(unittest.TestCase):
    def test_polls_until_material_matches_and_rejects_stale_ready_leaf(self) -> None:
        attempts = {"count": 0}

        def pause(_seconds: float) -> None:
            return

        def clock() -> float:
            return attempts["count"] * 3

        original = pki._load_and_verify_leaf

        def fake_load(plan, tools, run, namespace, name, previous_serial):
            attempts["count"] += 1
            if attempts["count"] < 3:
                raise pki.ClusterError("Secret iam-signing is missing tls.crt/tls.key")
            if attempts["count"] < 5:
                raise pki.ClusterError("iam-signing still presents the pre-replacement leaf serial=OLD")
            return f"serial=NEW-{name}"

        pki._load_and_verify_leaf = fake_load  # type: ignore[method-assign]
        try:
            serials = pki.wait_reissued_leaves(
                {"kubeconfig": "unused"},
                {"kubectl": "kubectl"},
                lambda argv: SimpleNamespace(returncode=0, stdout="{}", stderr=""),
                "sharewise-smoke",
                previous_serials={"iam-signing": "serial=OLD"},
                timeout=30,
                pause=pause,
                clock=clock,
                names=("iam-signing",),
            )
        finally:
            pki._load_and_verify_leaf = original  # type: ignore[method-assign]
        self.assertEqual(serials, {"iam-signing": "serial=NEW-iam-signing"})
        self.assertGreaterEqual(attempts["count"], 5)

    def test_leaf_expectation_reads_certificate_spec(self) -> None:
        expected = pki.leaf_expectation({
            "metadata": {"name": "iam-signing"},
            "spec": {
                "secretName": "iam-signing",
                "issuerRef": {"name": "credential-signing-ca"},
                "uris": ["urn:sharewise:signer:iam:access:iam-local-1"],
            },
        })
        self.assertEqual(expected.ca_name, "credential-signing-ca")
        self.assertEqual(expected.uris, ("urn:sharewise:signer:iam:access:iam-local-1",))
        self.assertEqual(expected.dns_names, ())

    def test_replace_namespace_cas_waits_for_leaf_material_not_ready_only(self) -> None:
        source = (K3D / "pki.py").read_text(encoding="utf-8")
        self.assertIn("wait_reissued_leaves", source)
        self.assertIn("assert_leaf_material", source)
        replace = source.split("def replace_namespace_cas", 1)[1].split("def _install_cas", 1)[0]
        self.assertIn("wait_reissued_leaves", replace)
        self.assertNotIn("wait_certificates", replace)
        self.assertLess(replace.find("previous_serials"), replace.find("delete"))
        smoke_source = (K3D / "smoke.py").read_text(encoding="utf-8")
        lifecycle_source = (K3D / "pki_lifecycle.py").read_text(encoding="utf-8")
        self.assertNotIn("time.sleep(130)", smoke_source)
        self.assertNotIn("time.sleep(130)", lifecycle_source)
        self.assertIn("wait_issued_iam_leaf", lifecycle_source)
        self.assertIn("assert_hostname_verified_https", lifecycle_source)
        self.assertIn("_wait_mounted_leaves_match_secrets", lifecycle_source)
        self.assertIn("_require_backend_container_unchanged", lifecycle_source)
        self.assertIn("containerID", lifecycle_source)
        self.assertIn("restartCount", lifecycle_source)
        self.assertIn("after withdrawal", lifecycle_source)
        self.assertIn("CredentialHandoff", smoke_source)
        self.assertIn("handoff.close()", smoke_source)

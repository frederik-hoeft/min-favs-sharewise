"""IAM key-init contract, independent of Docker and PostgreSQL.

The same POSIX entrypoint runs in the one-shot Compose service. These tests use
real OpenSSL and temporary volume directories, without exposing private keys.
"""

import os
from pathlib import Path
import shutil
import subprocess
import tempfile
import unittest

ROOT = Path(__file__).resolve().parents[2]
INIT = ROOT / "deploy/iam-key-init/init-iam-keys.sh"
CA_INIT = ROOT / "deploy/iam-key-init/init-credential-ca.sh"
COMPOSE = (ROOT / "deploy/compose.yaml").read_text()


@unittest.skipUnless(shutil.which("openssl"), "OpenSSL is required")
class IamKeyInitializationTests(unittest.TestCase):
    def setUp(self) -> None:
        self.temp = tempfile.TemporaryDirectory()
        self.addCleanup(self.temp.cleanup)
        self.root = Path(self.temp.name)
        self.private = self.root / "private"
        self.public = self.root / "public"
        self.ca_private = self.root / "ca-private"
        self.ca_public = self.root / "ca-public"
        self.private.mkdir()
        self.public.mkdir()
        self.ca_private.mkdir()
        self.ca_public.mkdir()
        # Production init runs as root to grant backend GID 10001 read access.
        # This test also works under an unprivileged CI runner, where chown needs
        # to be simulated but chmod and real OpenSSL generation still execute.
        self.environment = os.environ.copy()
        if os.geteuid() != 0:
            mock_bin = self.root / "bin"
            mock_bin.mkdir()
            chown = mock_bin / "chown"
            chown.write_text("#!/bin/sh\nexit 0\n")
            chown.chmod(0o755)
            self.environment["PATH"] = f"{mock_bin}:{self.environment.get('PATH', '')}"

    def run_ca(self, mode: str = "generate-if-absent", purpose: str = "credential") -> subprocess.CompletedProcess[str]:
        return subprocess.run(
            ["sh", str(CA_INIT)],
            env=self.environment | {
                "JWT_CA_PURPOSE": purpose,
                "JWT_CA_MODE": mode,
                "JWT_CA_PRIVATE_DIR": str(self.ca_private),
                "JWT_CA_PUBLIC_DIR": str(self.ca_public),
            },
            capture_output=True,
            text=True,
            check=False,
        )

    def run_init(self, key_id: str = "iam-local-1", mode: str = "generate-if-absent") -> subprocess.CompletedProcess[str]:
        return subprocess.run(
            ["sh", str(INIT)],
            env=self.environment | {
                "IAM_KEY_ID": key_id,
                "IAM_KEY_MODE": mode,
                "IAM_PRIVATE_DIR": str(self.private),
                "IAM_PUBLIC_DIR": str(self.public),
                "IAM_CA_DIR": str(self.ca_private),
            },
            capture_output=True,
            text=True,
            check=False,
        )

    def test_new_key_is_p256_pkcs8_and_public_ca_with_separate_permissions(self) -> None:
        ca = self.run_ca()
        self.assertEqual(ca.returncode, 0, ca.stderr)
        generated = self.run_init()
        self.assertEqual(generated.returncode, 0, generated.stderr)
        self.assertEqual(generated.stdout, "")
        self.assertFalse((self.private / ".iam-lock").exists())
        private = self.private / "active.pem"
        leaf = self.private / "leaf.pem"
        public = self.public / "ca.pem"
        self.assertTrue(private.read_text().startswith("-----BEGIN PRIVATE KEY-----"))
        self.assertTrue(leaf.read_text().startswith("-----BEGIN CERTIFICATE-----"))
        self.assertTrue(public.read_text().startswith("-----BEGIN CERTIFICATE-----"))
        self.assertEqual((self.private / "key-id").read_text(), "iam-local-1")
        self.assertEqual((self.public / "key-id").read_text(), "iam-local-1")
        self.assertEqual(private.stat().st_mode & 0o777, 0o440)
        self.assertEqual(leaf.stat().st_mode & 0o777, 0o440)
        self.assertEqual(public.stat().st_mode & 0o777, 0o444)
        self.assertEqual(self.private.stat().st_mode & 0o777, 0o750)
        self.assertEqual(self.public.stat().st_mode & 0o777, 0o755)
        if os.geteuid() == 0:
            self.assertEqual(private.stat().st_gid, 10001)
        self.assertNotIn("PRIVATE KEY", public.read_text())
        self.assertFalse(any(self.public.glob("*private*")))
        self.assertFalse((self.private / "ca.key").exists())
        self.assertEqual((self.public / "ca.pem").read_bytes(), (self.ca_public / "ca.pem").read_bytes())
        self.assertIn("ASN1 OID: prime256v1", subprocess.check_output(
            ["openssl", "pkey", "-in", str(private), "-text", "-noout"], text=True))
        self.assertIn("URI:urn:sharewise:signer:iam:access:iam-local-1", subprocess.check_output(
            ["openssl", "x509", "-in", str(leaf), "-noout", "-text"], text=True))
        subprocess.run(["openssl", "verify", "-CAfile", str(public), str(leaf)], check=True,
                       stdout=subprocess.DEVNULL)

    def test_valid_sec1_key_is_rejected_as_incompatible_with_jvm_loader(self) -> None:
        self.assertEqual(self.run_ca().returncode, 0)
        subprocess.run([
            "openssl", "ecparam", "-name", "prime256v1", "-genkey", "-noout",
            "-out", str(self.private / "active.pem"),
        ], check=True, stdout=subprocess.DEVNULL)
        subprocess.run([
            "openssl", "pkey", "-in", str(self.private / "active.pem"),
            "-pubout", "-out", str(self.public / "active.pem"),
        ], check=True, stdout=subprocess.DEVNULL)
        (self.private / "key-id").write_text("iam-local-1")
        (self.public / "key-id").write_text("iam-local-1")
        before = (self.private / "active.pem").read_bytes()
        rejected = self.run_init(mode="require-existing")
        self.assertNotEqual(rejected.returncode, 0)
        self.assertIn("PKCS#8", rejected.stderr)
        self.assertEqual((self.private / "active.pem").read_bytes(), before)

    def test_concatenated_pkcs8_blocks_are_rejected(self) -> None:
        self.assertEqual(self.run_ca().returncode, 0)
        self.assertEqual(self.run_init().returncode, 0)
        private = self.private / "active.pem"
        original = private.read_bytes()
        private.chmod(0o644)
        private.write_bytes(original + original)
        rejected = self.run_init(mode="require-existing")
        self.assertNotEqual(rejected.returncode, 0)
        self.assertIn("exactly one", rejected.stderr)
        self.assertEqual(private.read_bytes(), original + original)

    def test_idempotence_and_require_existing_mode_do_not_rotate(self) -> None:
        self.assertEqual(self.run_ca().returncode, 0)
        self.assertNotEqual(self.run_init(mode="require-existing").returncode, 0)
        self.assertEqual(self.run_init().returncode, 0)
        private_before = (self.private / "active.pem").read_bytes()
        public_before = (self.public / "ca.pem").read_bytes()
        leaf_before = (self.private / "leaf.pem").read_bytes()
        again = self.run_init(mode="require-existing")
        self.assertEqual(again.returncode, 0, again.stderr)
        self.assertEqual((self.private / "active.pem").read_bytes(), private_before)
        self.assertEqual((self.public / "ca.pem").read_bytes(), public_before)
        self.assertEqual((self.private / "leaf.pem").read_bytes(), leaf_before)
        wrong_id = self.run_init(key_id="iam-local-2")
        self.assertNotEqual(wrong_id.returncode, 0)
        self.assertIn("refusing implicit rotation", wrong_id.stderr)
        self.assertEqual((self.private / "active.pem").read_bytes(), private_before)

    def test_partial_or_invalid_state_fails_closed(self) -> None:
        self.assertEqual(self.run_ca().returncode, 0)
        self.assertEqual(self.run_init().returncode, 0)
        (self.public / "ca.pem").unlink()
        incomplete = self.run_init()
        self.assertNotEqual(incomplete.returncode, 0)
        self.assertIn("Partial IAM signing key fixture", incomplete.stderr)
        self.assertTrue((self.private / "active.pem").exists())

    def test_stale_private_staging_is_not_silently_discarded(self) -> None:
        self.assertEqual(self.run_ca().returncode, 0)
        stage = self.private / ".iam-init.interrupted"
        stage.mkdir()
        (stage / "private.pem").write_text("sensitive incomplete fixture")
        rejected = self.run_init()
        self.assertNotEqual(rejected.returncode, 0)
        self.assertIn("staging artifacts", rejected.stderr)
        self.assertTrue((stage / "private.pem").exists())
        self.assertFalse((self.private / "active.pem").exists())

    def test_concurrent_or_interrupted_initializer_is_rejected(self) -> None:
        self.assertEqual(self.run_ca().returncode, 0)
        lock = self.private / ".iam-lock"
        lock.mkdir()
        blocked = self.run_init()
        self.assertNotEqual(blocked.returncode, 0)
        self.assertIn("already running or interrupted", blocked.stderr)
        self.assertFalse((self.private / "active.pem").exists())
        lock.rmdir()
        self.assertEqual(self.run_init().returncode, 0)
        self.assertFalse(lock.exists())

    def test_tampered_public_key_is_rejected_without_replacement(self) -> None:
        self.assertEqual(self.run_ca().returncode, 0)
        self.assertEqual(self.run_init().returncode, 0)
        private_before = (self.private / "active.pem").read_bytes()
        ca = self.public / "ca.pem"
        ca.chmod(0o644)
        ca.write_text("-----BEGIN CERTIFICATE-----\nbad\n-----END CERTIFICATE-----\n")
        rejected = self.run_init()
        self.assertNotEqual(rejected.returncode, 0)
        self.assertIn("Invalid IAM trust anchor", rejected.stderr)
        self.assertEqual((self.private / "active.pem").read_bytes(), private_before)

    def test_symlink_and_invalid_id_are_rejected(self) -> None:
        self.assertEqual(self.run_ca().returncode, 0)
        outside = self.root / "outside"
        outside.write_text("do not touch")
        (self.private / "active.pem").symlink_to(outside)
        self.assertNotEqual(self.run_init().returncode, 0)
        self.assertEqual(outside.read_text(), "do not touch")
        (self.private / "active.pem").unlink()
        self.assertNotEqual(self.run_init(key_id="../../bad").returncode, 0)
        self.assertNotEqual(self.run_init(key_id="-bad").returncode, 0)
        self.assertNotEqual(self.run_init(key_id="a" * 65).returncode, 0)
        self.assertFalse((self.private / "active.pem").exists())

    def test_operator_cli_exports_only_the_public_pem(self) -> None:
        # A fake Docker CLI verifies that the wrapper dispatches the public-only
        # service and does not write secrets or helper text to stdout.
        deploy = self.root / "deploy"
        scripts = deploy / "scripts"
        scripts.mkdir(parents=True)
        (deploy / ".env").write_text("COMPOSE_PROJECT_NAME=sharewise-local\n")
        shutil.copy2(ROOT / "deploy/scripts/lib-compose.sh", scripts / "lib-compose.sh")
        shutil.copy2(ROOT / "deploy/scripts/iam-keys.sh", scripts / "iam-keys.sh")
        shutil.copy2(ROOT / "deploy/scripts/jwt-keys.sh", scripts / "jwt-keys.sh")
        docker = self.root / "mock-docker"
        docker.write_text("#!/bin/sh\nprintf '%s\\n' \"$*\" >> \"$IAM_MOCK_LOG\"\n"
                          "case \"$*\" in *iam-public-export*) printf '%s\\n' PUBLIC_PEM;; esac\n")
        docker.chmod(0o755)
        calls = self.root / "calls"
        environment = self.environment | {
            "CONTAINER_CLI": str(docker),
            "IAM_MOCK_LOG": str(calls),
        }
        exported = subprocess.run(
            ["bash", str(scripts / "iam-keys.sh"), "export"],
            env=environment, capture_output=True, text=True, check=False,
        )
        self.assertEqual(exported.returncode, 0, exported.stderr)
        self.assertEqual(exported.stdout, "PUBLIC_PEM\n")
        self.assertIn("compose --profile setup run --rm --no-deps -T iam-public-export", calls.read_text())
        self.assertNotIn("iam-signing", calls.read_text())
        self.assertNotIn("iam-key-init", calls.read_text())

    def test_group_provisioning_uses_independent_key_material(self) -> None:
        self.assertEqual(self.run_ca().returncode, 0)
        self.assertEqual(self.run_init().returncode, 0)
        private = self.root / "groups-private"
        public = self.root / "groups-public"
        private.mkdir()
        public.mkdir()
        command = ["sh", str(INIT.with_name("init-jwt-keys.sh"))]
        environment = self.environment | {"JWT_KEY_AUTHORITY": "groups", "JWT_KEY_ID": "groups-local-1",
            "JWT_KEY_MODE": "generate-if-absent", "JWT_PRIVATE_DIR": str(private), "JWT_PUBLIC_DIR": str(public),
            "JWT_CA_DIR": str(self.ca_private)}
        generated = subprocess.run(command, env=environment, capture_output=True, text=True)
        self.assertEqual(generated.returncode, 0, generated.stderr)
        self.assertEqual((public / "ca.pem").read_bytes(), (self.public / "ca.pem").read_bytes())
        self.assertNotEqual((private / "active.pem").read_bytes(), (self.private / "active.pem").read_bytes())
        self.assertEqual((private / "key-id").read_text(), "groups-local-1")
        self.assertIn("URI:urn:sharewise:signer:groups:membership:groups-local-1", subprocess.check_output(
            ["openssl", "x509", "-in", str(private / "leaf.pem"), "-noout", "-text"], text=True))
        old = (public / "ca.pem").read_bytes()
        self.assertEqual(subprocess.run(command, env=environment | {"JWT_KEY_MODE": "require-existing"},
            capture_output=True).returncode, 0)
        self.assertEqual((public / "ca.pem").read_bytes(), old)
        self.assertIn("groups_signing_private:/run/groups/private:ro", COMPOSE)
        self.assertIn("groups_verification_public:/run/groups/public:ro", COMPOSE)
        self.assertIn("credential-ca-init:", COMPOSE)
        self.assertIn("credential_signing_ca_private:/keys/ca:ro", COMPOSE)

    def test_leaf_issuance_does_not_write_into_a_read_only_ca_directory(self) -> None:
        self.assertEqual(self.run_ca().returncode, 0)
        ca_listing = {path.name: path.stat().st_mtime_ns for path in self.ca_private.iterdir()}
        self.ca_private.chmod(0o555)
        self.addCleanup(self.ca_private.chmod, 0o755)
        generated = self.run_init()
        self.assertEqual(generated.returncode, 0, generated.stderr)
        reissued = self.run_init(mode="reissue")
        self.assertEqual(reissued.returncode, 0, reissued.stderr)
        self.assertFalse((self.ca_private / "ca.srl").exists())
        self.assertEqual({path.name: path.stat().st_mtime_ns for path in self.ca_private.iterdir()}, ca_listing)
        subprocess.run(["openssl", "verify", "-CAfile", str(self.public / "ca.pem"),
                        str(self.private / "leaf.pem")], check=True, stdout=subprocess.DEVNULL)

    def test_reissue_replaces_the_leaf_and_keeps_the_ca(self) -> None:
        self.assertEqual(self.run_ca().returncode, 0)
        self.assertEqual(self.run_init().returncode, 0)
        ca_before = (self.ca_private / "ca.pem").read_bytes()
        leaf_before = (self.private / "leaf.pem").read_bytes()
        key_before = (self.private / "active.pem").read_bytes()
        reissued = self.run_init(mode="reissue")
        self.assertEqual(reissued.returncode, 0, reissued.stderr)
        self.assertEqual((self.ca_private / "ca.pem").read_bytes(), ca_before)
        self.assertNotEqual((self.private / "leaf.pem").read_bytes(), leaf_before)
        self.assertNotEqual((self.private / "active.pem").read_bytes(), key_before)
        subprocess.run(["openssl", "verify", "-CAfile", str(self.public / "ca.pem"),
                        str(self.private / "leaf.pem")], check=True, stdout=subprocess.DEVNULL)

    def test_credential_ca_is_retained_and_not_implicitly_replaced(self) -> None:
        self.assertNotEqual(self.run_ca(mode="require-existing").returncode, 0)
        self.assertEqual(self.run_ca().returncode, 0)
        ca_before = (self.ca_private / "ca.key").read_bytes()
        again = self.run_ca(mode="require-existing")
        self.assertEqual(again.returncode, 0, again.stderr)
        self.assertEqual((self.ca_private / "ca.key").read_bytes(), ca_before)
        self.assertNotIn("PRIVATE KEY", (self.ca_public / "ca.pem").read_text())
        self.assertEqual((self.ca_private / "ca.key").stat().st_mode & 0o777, 0o400)
        self.assertEqual(self.run_init().returncode, 0)
        other_private = self.root / "other-ca-private"
        other_public = self.root / "other-ca-public"
        other_private.mkdir()
        other_public.mkdir()
        other = subprocess.run(
            ["sh", str(CA_INIT)],
            env=self.environment | {
                "JWT_CA_PURPOSE": "credential",
                "JWT_CA_MODE": "generate-if-absent",
                "JWT_CA_PRIVATE_DIR": str(other_private),
                "JWT_CA_PUBLIC_DIR": str(other_public),
            },
            capture_output=True,
            text=True,
            check=False,
        )
        self.assertEqual(other.returncode, 0, other.stderr)
        mismatched = self.public / "ca.pem"
        mismatched.chmod(0o644)
        mismatched.write_bytes((other_public / "ca.pem").read_bytes())
        refused = self.run_init(mode="require-existing")
        self.assertNotEqual(refused.returncode, 0)
        self.assertIn("shared Credential Signing CA", refused.stderr)
        replaced = self.run_ca(mode="replace-ca")
        self.assertEqual(replaced.returncode, 0, replaced.stderr)
        self.assertNotEqual((self.ca_private / "ca.key").read_bytes(), ca_before)
        exporter = COMPOSE.split("\n  groups-public-export:\n", 1)[1].split("\n  # Only public", 1)[0]
        self.assertIn("groups_verification_public:/keys/public:ro", exporter)
        self.assertNotIn("signing_private", exporter)
        self.assertIn("network_mode: none", exporter)

    def test_public_exporter_cannot_mount_private_volume(self) -> None:
        self.assertIn("iam_signing_private:/keys/private", COMPOSE)
        self.assertIn("iam_verification_public:/keys/public", COMPOSE)
        self.assertIn("iam_signing_private:/run/iam/private:ro", COMPOSE)
        self.assertIn("iam_verification_public:/run/iam/public:ro", COMPOSE)
        exporter = COMPOSE.split("\n  iam-public-export:\n", 1)[1].split("\nnetworks:\n", 1)[0]
        self.assertIn("iam_verification_public:/keys/public:ro", exporter)
        self.assertNotIn("iam_signing_private", exporter)
        self.assertIn("network_mode: none", exporter)
        backend = COMPOSE.split("\n  backend:\n", 1)[1].split("\n  frontend:\n", 1)[0]
        self.assertIn("condition: service_completed_successfully", backend)
        self.assertIn('SHAREWISE_IAM_AUTH_ENABLED: "true"', backend)
        self.assertNotIn("    ports:", exporter)


if __name__ == "__main__":
    unittest.main()

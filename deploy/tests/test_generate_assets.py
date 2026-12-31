"""Fail-closed local k3d database and TLS fixture generation."""

from pathlib import Path
import shutil
import subprocess
import tempfile
import unittest


ROOT = Path(__file__).resolve().parents[2]
SCRIPT = ROOT / "deploy/scripts/generate-assets.sh"
NAMES = (
    "postgres_admin_password",
    "sharewise.database.app-password",
    "sharewise.database.migrator-password",
)
MONITOR = "sharewise.database.monitor-password"


@unittest.skipUnless(shutil.which("openssl"), "OpenSSL is required")
class GenerateAssetsTests(unittest.TestCase):
    def generate(self, asset_dir: Path, host: str) -> subprocess.CompletedProcess[str]:
        return subprocess.run(
            ["bash", str(SCRIPT), str(asset_dir), host],
            capture_output=True, text=True, check=False,
        )

    def test_generates_distinct_hex_secrets_and_preserves_them(self) -> None:
        with tempfile.TemporaryDirectory() as dirname:
            assets = Path(dirname)
            first = self.generate(assets, "localhost")
            self.assertEqual(first.returncode, 0, first.stderr)
            secret_dir = assets / "secrets"
            values = [(secret_dir / name).read_bytes() for name in NAMES]
            monitor = (secret_dir / MONITOR).read_bytes()
            for value in values:
                self.assertRegex(value.decode("ascii"), r"^[0-9a-f]{64}$")
            self.assertRegex(monitor.decode("ascii"), r"^[0-9a-f]{64}$")
            self.assertEqual(len(set(values)), len(values))
            self.assertNotIn(monitor, values)
            self.assertEqual(secret_dir.stat().st_mode & 0o777, 0o700)
            self.assertEqual((assets / "tls/privkey.pem").stat().st_mode & 0o777, 0o600)
            cert = assets / "tls/fullchain.pem"
            cert_before = cert.read_bytes()
            self.assertIn("DNS:localhost", subprocess.check_output(
                ["openssl", "x509", "-in", str(cert), "-noout", "-ext", "subjectAltName"],
                text=True))
            second = self.generate(assets, "localhost")
            self.assertEqual(second.returncode, 0, second.stderr)
            self.assertEqual((secret_dir / NAMES[0]).read_bytes(), values[0])
            self.assertEqual((secret_dir / MONITOR).read_bytes(), monitor)
            self.assertEqual(cert.read_bytes(), cert_before)

    def test_adds_a_monitor_password_beside_existing_core_secrets(self) -> None:
        with tempfile.TemporaryDirectory() as dirname:
            assets = Path(dirname)
            first = self.generate(assets, "localhost")
            self.assertEqual(first.returncode, 0, first.stderr)
            secret_dir = assets / "secrets"
            core = {name: (secret_dir / name).read_bytes() for name in NAMES}
            (secret_dir / MONITOR).unlink()
            second = self.generate(assets, "localhost")
            self.assertEqual(second.returncode, 0, second.stderr)
            for name, value in core.items():
                self.assertEqual((secret_dir / name).read_bytes(), value)
            added = (secret_dir / MONITOR).read_bytes()
            self.assertRegex(added.decode("ascii"), r"^[0-9a-f]{64}$")
            self.assertNotIn(added, core.values())

    def test_partial_secrets_fail_closed(self) -> None:
        with tempfile.TemporaryDirectory() as dirname:
            assets = Path(dirname)
            self.assertEqual(self.generate(assets, "localhost").returncode, 0)
            secret = assets / "secrets" / NAMES[0]
            remaining = assets / "secrets" / NAMES[1]
            remaining_before = remaining.read_bytes()
            secret.unlink()
            failed = self.generate(assets, "localhost")
            self.assertNotEqual(failed.returncode, 0)
            self.assertIn("Partial local password fixture", failed.stderr)
            self.assertFalse(secret.exists())
            self.assertEqual(remaining.read_bytes(), remaining_before)

    def test_hostname_mismatch_fails_without_replacing_material(self) -> None:
        with tempfile.TemporaryDirectory() as dirname:
            assets = Path(dirname)
            first = self.generate(assets, "localhost")
            self.assertEqual(first.returncode, 0, first.stderr)
            secret = assets / "secrets" / NAMES[0]
            cert = assets / "tls/fullchain.pem"
            secret_before = secret.read_bytes()
            cert_before = cert.read_bytes()
            failed = self.generate(assets, "sharewise.test")
            self.assertNotEqual(failed.returncode, 0)
            self.assertIn("certificate does not cover", failed.stderr)
            self.assertEqual(secret.read_bytes(), secret_before)
            self.assertEqual(cert.read_bytes(), cert_before)

    def test_partial_tls_fails_closed(self) -> None:
        with tempfile.TemporaryDirectory() as dirname:
            assets = Path(dirname)
            self.assertEqual(self.generate(assets, "localhost").returncode, 0)
            (assets / "tls/privkey.pem").unlink()
            failed = self.generate(assets, "localhost")
            self.assertNotEqual(failed.returncode, 0)
            self.assertIn("Partial local TLS fixture", failed.stderr)
            self.assertTrue((assets / "tls/fullchain.pem").exists())
            self.assertFalse((assets / "tls/privkey.pem").exists())

"""Retired local Compose smoke points at the k3d replacement (P91C-T14)."""

from pathlib import Path
import subprocess
import unittest

DEPLOY = Path(__file__).resolve().parents[1]
ROOT = DEPLOY.parent
SCRIPT = DEPLOY / "scripts" / "test-compose.sh"


class RetiredComposeSmokeTests(unittest.TestCase):
    def test_refuses_to_start_compose(self) -> None:
        result = subprocess.run(["bash", str(SCRIPT)], capture_output=True, text=True)
        self.assertEqual(result.returncode, 2)
        self.assertEqual(result.stdout, "")
        self.assertIn("test-k3d.sh", result.stderr)
        self.assertIn("no longer a supported development environment", result.stderr)
        self.assertIn("deploy/host/README.md", result.stderr)

    def test_flags_also_refuse(self) -> None:
        for args in (["--keep"], ["--browser"], ["-h"], ["--help"]):
            with self.subTest(args=args):
                result = subprocess.run(["bash", str(SCRIPT), *args], capture_output=True, text=True)
                self.assertEqual(result.returncode, 2)
                self.assertIn("test-k3d.sh", result.stderr)


if __name__ == "__main__":
    unittest.main()

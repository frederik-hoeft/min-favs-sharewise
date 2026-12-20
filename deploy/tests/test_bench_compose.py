"""Retired local Compose benchmark points at the k3d replacement (P91C-T14)."""

from pathlib import Path
import stat
import subprocess
import unittest

ROOT = Path(__file__).resolve().parents[2]
SCRIPT = ROOT / "deploy" / "scripts" / "bench-compose.sh"


class RetiredComposeBenchTests(unittest.TestCase):
    def test_refuses_to_start_compose(self) -> None:
        result = subprocess.run(["bash", str(SCRIPT)], capture_output=True, text=True)
        self.assertEqual(result.returncode, 2)
        self.assertEqual(result.stdout, "")
        self.assertIn("bench-k3d.sh", result.stderr)
        self.assertIn("no longer a supported development environment", result.stderr)

    def test_script_is_executable(self) -> None:
        self.assertTrue(SCRIPT.stat().st_mode & stat.S_IXUSR)
        listed = subprocess.run(
            ["git", "ls-files", "-s", "deploy/scripts/bench-compose.sh"],
            cwd=ROOT, capture_output=True, text=True, check=True,
        ).stdout
        if listed.strip():
            self.assertTrue(listed.startswith("100755"))


if __name__ == "__main__":
    unittest.main()

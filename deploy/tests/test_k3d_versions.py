"""Pinned k3d client versions are complete literals."""

from pathlib import Path
import os
import pwd
import re
import subprocess
import unittest

ROOT = Path(__file__).resolve().parents[2]
VERSIONS = ROOT / "deploy/k3d/versions.env"
INSTALLER = ROOT / "deploy/k3d/install-clients.sh"
REQUIRED_KEYS = (
    "K3D_VERSION",
    "K3S_IMAGE",
    "KUBECTL_VERSION",
    "K3D_SHA256_LINUX_AMD64",
    "K3D_SHA256_LINUX_ARM64",
    "KUBECTL_SHA256_LINUX_AMD64",
    "KUBECTL_SHA256_LINUX_ARM64",
)
SHA256 = re.compile(r"^[0-9a-f]{64}$")


def load_versions(path: Path) -> dict[str, str]:
    values: dict[str, str] = {}
    for line in path.read_text(encoding="utf-8").splitlines():
        stripped = line.strip()
        if not stripped or stripped.startswith("#"):
            continue
        key, value = stripped.split("=", 1)
        values[key] = value
    return values


class K3dVersionFileTests(unittest.TestCase):
    def test_required_keys_are_literal_pins(self) -> None:
        values = load_versions(VERSIONS)
        for key in REQUIRED_KEYS:
            self.assertIn(key, values)
            self.assertRegex(key, r"^[A-Z][A-Z0-9_]*$")
            self.assertNotRegex(values[key], r"[`$]|\$\(")
        self.assertRegex(values["K3D_VERSION"], r"^v\d+\.\d+\.\d+$")
        self.assertRegex(values["KUBECTL_VERSION"], r"^v\d+\.\d+\.\d+$")
        self.assertTrue(values["K3S_IMAGE"].startswith("docker.io/rancher/k3s:v"))
        for key, value in values.items():
            if "SHA256" in key:
                self.assertRegex(value, SHA256)

    def test_installer_refuses_non_root(self) -> None:
        command = [str(INSTALLER), str(VERSIONS)]
        extra: dict[str, object] = {}
        if os.geteuid() == 0:
            nobody = pwd.getpwnam("nobody")

            def drop_privileges() -> None:
                os.setgid(nobody.pw_gid)
                os.setuid(nobody.pw_uid)

            extra["preexec_fn"] = drop_privileges
        result = subprocess.run(
            command,
            capture_output=True,
            text=True,
            check=False,
            **extra,
        )
        self.assertNotEqual(result.returncode, 0)
        self.assertIn("root", result.stderr.lower())
        self.assertNotIn("curl:", result.stderr.lower())

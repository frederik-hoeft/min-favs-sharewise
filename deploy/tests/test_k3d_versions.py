"""Pinned k3d client versions are complete literals."""

from pathlib import Path
import importlib.util
import os
import pwd
import re
import subprocess
import sys
import unittest

ROOT = Path(__file__).resolve().parents[2]
VERSIONS = ROOT / "deploy/k3d/versions.env"
INSTALLER = ROOT / "deploy/k3d/install-clients.sh"
LAUNCH_MODULE = ROOT / "deploy/k3d/launch.py"
LAUNCH_SPEC = importlib.util.spec_from_file_location("k3d_launch_versions", LAUNCH_MODULE)
launch = importlib.util.module_from_spec(LAUNCH_SPEC)
assert LAUNCH_SPEC.loader is not None
sys.modules["k3d_launch_versions"] = launch
LAUNCH_SPEC.loader.exec_module(launch)
REQUIRED_KEYS = (
    "K3D_VERSION",
    "K3S_IMAGE",
    "KUBECTL_VERSION",
    "K3D_REGISTRY_DOCKERD_IMAGE",
    "K3D_SHA256_LINUX_AMD64",
    "K3D_SHA256_LINUX_ARM64",
    "KUBECTL_SHA256_LINUX_AMD64",
    "KUBECTL_SHA256_LINUX_ARM64",
    "CERT_MANAGER_VERSION",
    "CERT_MANAGER_MANIFEST_URL",
    "CERT_MANAGER_MANIFEST_SHA256",
    "CMCTL_VERSION",
    "CMCTL_SHA256_LINUX_AMD64",
    "CMCTL_SHA256_LINUX_ARM64",
    "SOPS_VERSION",
    "SOPS_SHA256_LINUX_AMD64",
    "SOPS_SHA256_LINUX_ARM64",
    "AGE_VERSION",
    "AGE_SHA256_LINUX_AMD64",
    "AGE_SHA256_LINUX_ARM64",
    "FLUX_VERSION",
    "FLUX_INSTALL_URL",
    "FLUX_INSTALL_SHA256",
    "FLUX_SHA256_LINUX_AMD64",
    "FLUX_SHA256_LINUX_ARM64",
    "HELM_VERSION",
    "HELM_SHA256_LINUX_AMD64",
    "HELM_SHA256_LINUX_ARM64",
)
SHA256 = re.compile(r"^[0-9a-f]{64}$")


class K3dVersionFileTests(unittest.TestCase):
    def test_required_keys_are_literal_pins(self) -> None:
        values = launch.load_versions(VERSIONS)
        for key in REQUIRED_KEYS:
            self.assertIn(key, values)
            self.assertRegex(key, r"^[A-Z][A-Z0-9_]*$")
            self.assertNotRegex(values[key], r"[`$]|\$\(")
        self.assertRegex(values["K3D_VERSION"], r"^v\d+\.\d+\.\d+$")
        self.assertRegex(values["KUBECTL_VERSION"], r"^v\d+\.\d+\.\d+$")
        self.assertRegex(values["CERT_MANAGER_VERSION"], r"^v\d+\.\d+\.\d+$")
        self.assertRegex(values["CMCTL_VERSION"], r"^v\d+\.\d+\.\d+$")
        self.assertRegex(values["SOPS_VERSION"], r"^v\d+\.\d+\.\d+$")
        self.assertRegex(values["AGE_VERSION"], r"^v\d+\.\d+\.\d+$")
        self.assertRegex(values["FLUX_VERSION"], r"^v\d+\.\d+\.\d+$")
        self.assertRegex(values["HELM_VERSION"], r"^v\d+\.\d+\.\d+$")
        self.assertTrue(
            values["FLUX_INSTALL_URL"].startswith(
                "https://github.com/fluxcd/flux2/releases/download/"
            )
        )
        self.assertTrue(
            values["CERT_MANAGER_MANIFEST_URL"].startswith(
                "https://github.com/cert-manager/cert-manager/releases/download/"
            )
        )
        self.assertTrue(values["K3S_IMAGE"].startswith("docker.io/rancher/k3s:v"))
        self.assertIn("@sha256:", values["K3D_REGISTRY_DOCKERD_IMAGE"])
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

    def test_installer_probes_cmctl_as_client_only(self) -> None:
        source = INSTALLER.read_text(encoding="utf-8")
        self.assertIn('cmctl" version --client', source)
        self.assertNotRegex(source, r'cmctl" version 2>/dev/null')

    def test_installer_probes_helm_version_from_the_binary(self) -> None:
        source = INSTALLER.read_text(encoding="utf-8")
        self.assertIn('helm" version --template', source)
        self.assertIn("https://get.helm.sh/helm-", source)

    def test_installer_usage_documents_kubectl_only(self) -> None:
        result = subprocess.run(
            [str(INSTALLER)],
            capture_output=True,
            text=True,
            check=False,
        )
        self.assertEqual(result.returncode, 2)
        self.assertIn("--kubectl-only", result.stderr)

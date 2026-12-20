"""Daemon-free k3d launcher boundaries (P91C-T07, P91C-T09)."""

from __future__ import annotations

import importlib.util
import io
import os
from pathlib import Path
import shutil
import socket
import stat
import subprocess
import sys
import tempfile
from unittest.mock import patch
import unittest

ROOT = Path(__file__).resolve().parents[2]
CLUSTER_MODULE = ROOT / "deploy" / "k3d" / "cluster.py"
SPEC = importlib.util.spec_from_file_location("k3d_cluster", CLUSTER_MODULE)
cluster = importlib.util.module_from_spec(SPEC)
assert SPEC.loader is not None
sys.modules["k3d_cluster"] = cluster
SPEC.loader.exec_module(cluster)

LAUNCH_MODULE = ROOT / "deploy" / "k3d" / "launch.py"
LAUNCH_SPEC = importlib.util.spec_from_file_location("k3d_launch_cluster_tests", LAUNCH_MODULE)
launch = importlib.util.module_from_spec(LAUNCH_SPEC)
assert LAUNCH_SPEC.loader is not None
sys.modules["k3d_launch_cluster_tests"] = launch
LAUNCH_SPEC.loader.exec_module(launch)

FAKE_TOOL = r'''#!/usr/bin/env python3
import os
import sys
log = os.environ["SHAREWISE_TOOL_CALLS"]
with open(log, "a", encoding="utf-8") as handle:
    handle.write(os.path.basename(sys.argv[0]) + " " + " ".join(sys.argv[1:]) + "\n")
args = sys.argv[1:]
name = os.path.basename(sys.argv[0])
if name == "docker" and args[:1] == ["inspect"]:
    sys.exit(1)
if name == "docker" and args[:1] == ["build"]:
    sys.exit(1)
if name == "k3d" and args[:2] == ["cluster", "list"]:
    sys.exit(0)
if name == "k3d" and args[:2] == ["kubeconfig", "get"]:
    sys.stdout.write("apiVersion: v1\nkind: Config\n")
    sys.exit(0)
if name == "k3d" and args[:1] == ["version"]:
    sys.stdout.write("k3d version v5.9.0\nk3s version v1.35.5-k3s1 (default)\n")
    sys.exit(0)
if name == "kubectl" and "version" in args:
    sys.stdout.write('{"clientVersion":{"gitVersion":"v1.35.5"}}\n')
    sys.exit(0)
if name == "kubectl" and "get" in args:
    sys.stdout.write("NAME READY\nk3d-sharewise-local-k3d-server-0 Ready\n")
    sys.exit(0)
if name == "kubectl" and "logs" in args:
    sys.stdout.write("probe log line\n")
    sys.exit(0)
sys.exit(0)
'''


class OverlayContractTests(unittest.TestCase):
    def test_shared_overlays_keep_topology_and_explicit_environment_differences(self) -> None:
        base = (ROOT / "deploy/cluster/base/kustomization.yaml").read_text(encoding="utf-8")
        local = (ROOT / "deploy/cluster/overlays/local/kustomization.yaml").read_text(encoding="utf-8")
        production = (ROOT / "deploy/cluster/overlays/production/kustomization.yaml").read_text(encoding="utf-8")
        local_ingress = (ROOT / "deploy/cluster/overlays/local/ingress.yaml").read_text(encoding="utf-8")
        production_ingress = (ROOT / "deploy/cluster/overlays/production/ingress.yaml").read_text(encoding="utf-8")
        certificate = (ROOT / "deploy/cluster/overlays/production/certificate.yaml").read_text(encoding="utf-8")
        for required in ("postgres.yaml", "backend.yaml", "frontend.yaml", "iam-key-init.yaml", "groups-key-init.yaml"):
            self.assertIn(required, base)
        self.assertIn("../../base", local)
        self.assertIn("namespace: sharewise", local)
        self.assertIn("../../base", production)
        self.assertIn("namespace: sharewise", production)
        self.assertIn("api-body-limit", local_ingress)
        self.assertIn("maxRequestBodyBytes: 1048576", local_ingress)
        self.assertIn("sharewise-db-backend", (ROOT / "deploy/cluster/base/backend.yaml").read_text(encoding="utf-8"))
        self.assertNotIn("secretName: sharewise-db\n", (ROOT / "deploy/cluster/base/backend.yaml").read_text(encoding="utf-8"))
        self.assertIn("Host(`localhost`)", local_ingress)
        self.assertIn("localhost:28443", local_ingress)
        self.assertIn("PathPrefix(`/api`)", local_ingress)
        self.assertIn("secretName: sharewise-tls", local_ingress)
        self.assertIn("prod.invalid", production_ingress)
        self.assertIn("PathPrefix(`/api`)", production_ingress)
        self.assertIn("secretName: sharewise-tls", production_ingress)
        self.assertIn("prod.invalid", certificate)
        self.assertIn("secretName: sharewise-tls", certificate)
        self.assertIn("kind: Certificate", certificate)
        self.assertIn("registry.example.invalid/sharewise-backend", production)
        self.assertNotIn("prod.invalid", local_ingress)
        self.assertNotIn("host.docker.internal", production_ingress)
        self.assertNotIn("host.docker.internal", local_ingress)
        kubectl = shutil.which("kubectl")
        if kubectl is None:
            return
        local_render = subprocess.run(
            [kubectl, "kustomize", str(ROOT / "deploy/cluster/overlays/local")],
            check=True, capture_output=True, text=True,
        ).stdout
        production_render = subprocess.run(
            [kubectl, "kustomize", str(ROOT / "deploy/cluster/overlays/production")],
            check=True, capture_output=True, text=True,
        ).stdout
        self.assertIn("kind: Deployment", local_render)
        self.assertIn("namespace: sharewise", local_render)
        self.assertIn("Host(`localhost`)", local_render)
        self.assertNotIn("kind: Certificate", local_render)
        self.assertIn("kind: Certificate", production_render)
        self.assertIn("prod.invalid", production_render)
        self.assertIn("secretName: sharewise-tls", production_render)
        origin = (ROOT / "deploy/k3d/origin/kustomization.yaml").read_text(encoding="utf-8")
        origin_ingress = (ROOT / "deploy/k3d/origin/ingress.yaml").read_text(encoding="utf-8")
        self.assertIn("namespace: sharewise-smoke", origin)
        self.assertIn("smokewebsecure", origin_ingress)
        self.assertIn("https://localhost:28445", origin)
        self.assertIn("Host(`localhost`)", origin_ingress)
        self.assertNotIn("smokeweb", local_ingress)
        self.assertNotIn("sharewise-smoke", local)
        self.assertNotIn("sharewise-smoke", production)
        self.assertNotIn("fixturewebsecure", local_ingress)


class ProbeManifestTests(unittest.TestCase):
    def test_probe_workloads_do_not_mount_the_docker_socket(self) -> None:
        manifest = (ROOT / "deploy/k3d/probes/manifests.yaml").read_text(encoding="utf-8")
        self.assertNotIn("docker.sock", manifest)
        self.assertIn("automountServiceAccountToken: false", manifest)
        self.assertIn("type: Recreate", manifest)
        self.assertIn("dev.sharewise.local/probe-server:dev", manifest)
        self.assertIn("dev.sharewise.local/probe-client:dev", manifest)


class StatusPortLabelTests(unittest.TestCase):
    def test_published_ports_are_labeled_for_operators(self) -> None:
        document = launch.plan("status", checkout=ROOT)
        lines = cluster.describe_published_ports(
            document,
            "80/tcp -> 127.0.0.1:18180\n"
            "443/tcp -> 127.0.0.1:28443\n"
            "6443/tcp -> 127.0.0.1:16443\n"
            "9101/tcp -> 127.0.0.1:18181\n"
            "9443/tcp -> 127.0.0.1:28445\n",
        )
        text = "\n".join(lines)
        self.assertIn("developer HTTP", text)
        self.assertIn("developer HTTPS", text)
        self.assertIn("Kubernetes API", text)
        self.assertIn("disposable HTTPS", text)
        self.assertIn("127.0.0.1:28443", text)
        self.assertIn("127.0.0.1:28445", text)


class ProbeRolloutTests(unittest.TestCase):
    def test_up_waits_for_probe_deployment_rollout(self) -> None:
        source = CLUSTER_MODULE.read_text(encoding="utf-8")
        self.assertIn('["rollout", "status", f"deployment/{name}"', source)
        self.assertIn("probe-server", source)
        self.assertIn("probe-client", source)


class RegistryConfigTests(unittest.TestCase):
    def test_generated_config_mirrors_only_the_dev_registry_and_binds_loopback_ports(self) -> None:
        document = launch.plan("up", checkout=ROOT)
        text = cluster.k3d_config_text(document)
        self.assertIn("dev.sharewise.local", text)
        self.assertIn("k3d-sharewise-local-registry:5000", text)
        self.assertNotIn("/var/run/docker.sock", text)
        self.assertNotIn("registries:\n  create:", text)
        self.assertIn("@sha256:", str(document["registry_image"]))
        self.assertEqual(text.count("hostPort"), 1)
        self.assertIn('hostPort: "16443"', text)
        self.assertIn("127.0.0.1:18181:9101", text)
        self.assertIn("127.0.0.1:28445:9443", text)
        self.assertNotIn("remoteURL: \"*\"", text)


class StatusLogsTests(unittest.TestCase):
    def test_status_and_logs_print_kubectl_output(self) -> None:
        with tempfile.TemporaryDirectory() as temp:
            directory = Path(temp)
            checkout = directory / "checkout"
            shutil.copytree(ROOT / "deploy" / "k3d", checkout / "deploy" / "k3d")
            calls = directory / "calls"
            calls.write_text("", encoding="utf-8")
            sock_path = directory / "docker.sock"
            listener = socket.socket(socket.AF_UNIX, socket.SOCK_STREAM)
            self.addCleanup(listener.close)
            listener.bind(str(sock_path))
            fake_dir = directory / "bin"
            fake_dir.mkdir()
            for name in ("docker", "k3d", "kubectl"):
                tool = fake_dir / name
                tool.write_text(FAKE_TOOL, encoding="utf-8")
                tool.chmod(0o755)
            environ = {
                **os.environ,
                "PATH": f"{fake_dir}{os.pathsep}{os.environ.get('PATH', '')}",
                "DOCKER_HOST": f"unix://{sock_path}",
                "SHAREWISE_TOOL_CALLS": str(calls),
                "CONTAINER_CLI": str(fake_dir / "docker"),
                "K3D_BIN": str(fake_dir / "k3d"),
                "KUBECTL_BIN": str(fake_dir / "kubectl"),
            }
            stdout = io.StringIO()
            stderr = io.StringIO()
            with patch.dict(os.environ, environ, clear=True):
                with patch("sys.stdout", stdout), patch("sys.stderr", stderr):
                    status = cluster.main(["status", "--checkout", str(checkout)])
                    logs = cluster.main(["logs", "--checkout", str(checkout)])
            self.assertEqual(status, 0)
            self.assertEqual(logs, 0)
            self.assertIn("Ready", stdout.getvalue())
            self.assertIn("probe log line", stdout.getvalue())
            self.assertIn("App origin", stdout.getvalue())
            self.assertNotIn("LAST SEEN", stdout.getvalue())
            self.assertNotIn("Killing", stdout.getvalue())


class MissingSocketTests(unittest.TestCase):
    def test_missing_socket_does_not_execute_fake_tools(self) -> None:
        with tempfile.TemporaryDirectory() as temp:
            directory = Path(temp)
            calls = directory / "calls"
            fake_dir = directory / "bin"
            fake_dir.mkdir()
            for name in ("docker", "k3d", "kubectl"):
                tool = fake_dir / name
                tool.write_text(FAKE_TOOL, encoding="utf-8")
                tool.chmod(0o755)
            environ = {
                **os.environ,
                "PATH": f"{fake_dir}{os.pathsep}{os.environ.get('PATH', '')}",
                "DOCKER_HOST": f"unix://{directory / 'missing.sock'}",
                "SHAREWISE_TOOL_CALLS": str(calls),
                "CONTAINER_CLI": str(fake_dir / "docker"),
                "K3D_BIN": str(fake_dir / "k3d"),
                "KUBECTL_BIN": str(fake_dir / "kubectl"),
            }
            stdout = io.StringIO()
            stderr = io.StringIO()
            with patch.dict(os.environ, environ, clear=True):
                with patch("sys.stdout", stdout), patch("sys.stderr", stderr):
                    status = cluster.main(["up", "--checkout", str(ROOT)])
            self.assertEqual(status, 1)
            self.assertEqual(stdout.getvalue(), "")
            self.assertIn("Docker socket not found", stderr.getvalue())
            self.assertFalse(calls.exists())


class FailedBuildTests(unittest.TestCase):
    def test_failed_build_does_not_apply_workloads(self) -> None:
        real_kubeconfig = ROOT / "deploy" / ".k3d" / "kubeconfig"
        real_before = real_kubeconfig.read_text(encoding="utf-8") if real_kubeconfig.exists() else None
        with tempfile.TemporaryDirectory() as temp:
            directory = Path(temp)
            checkout = directory / "checkout"
            shutil.copytree(ROOT / "deploy" / "k3d", checkout / "deploy" / "k3d")
            calls = directory / "calls"
            calls.write_text("", encoding="utf-8")
            sock_path = directory / "docker.sock"
            listener = socket.socket(socket.AF_UNIX, socket.SOCK_STREAM)
            self.addCleanup(listener.close)
            listener.bind(str(sock_path))
            self.assertTrue(stat.S_ISSOCK(sock_path.stat().st_mode))
            fake_dir = directory / "bin"
            fake_dir.mkdir()
            for name in ("docker", "k3d", "kubectl"):
                tool = fake_dir / name
                tool.write_text(FAKE_TOOL, encoding="utf-8")
                tool.chmod(0o755)
            environ = {
                **os.environ,
                "PATH": f"{fake_dir}{os.pathsep}{os.environ.get('PATH', '')}",
                "DOCKER_HOST": f"unix://{sock_path}",
                "SHAREWISE_TOOL_CALLS": str(calls),
                "CONTAINER_CLI": str(fake_dir / "docker"),
                "K3D_BIN": str(fake_dir / "k3d"),
                "KUBECTL_BIN": str(fake_dir / "kubectl"),
            }
            stdout = io.StringIO()
            stderr = io.StringIO()
            with patch.dict(os.environ, environ, clear=True):
                with patch("sys.stdout", stdout), patch("sys.stderr", stderr):
                    status = cluster.main(["up", "--checkout", str(checkout)])
            self.assertEqual(status, 1)
            self.assertIn("build failed", stderr.getvalue())
            log = calls.read_text(encoding="utf-8")
            self.assertIn("k3d registry create", log)
            self.assertIn("127.0.0.1:15000", log)
            self.assertIn("docker build", log)
            self.assertNotIn("kubectl apply", log)
            self.assertNotIn("docker tag", log)
            if real_before is None:
                self.assertFalse(real_kubeconfig.exists())
            else:
                self.assertEqual(real_kubeconfig.read_text(encoding="utf-8"), real_before)
            self.assertTrue((checkout / "deploy" / ".k3d" / "kubeconfig").exists())

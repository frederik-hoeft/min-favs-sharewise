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
from types import SimpleNamespace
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
    sys.stderr.write("Error: No such object: " + (args[-1] if args else "") + "\n")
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
        for required in (
            "postgres.yaml",
            "backend.yaml",
            "frontend.yaml",
            "networkpolicy.yaml",
            "pki/issuers.yaml",
            "pki/certificates.yaml",
        ):
            self.assertIn(required, base)
        self.assertNotIn("iam-key-init.yaml", base)
        backend = (ROOT / "deploy/cluster/base/backend.yaml").read_text(encoding="utf-8")
        self.assertIn("secretName: iam-signing", backend)
        self.assertIn("name: credential-signing-ca", backend)
        self.assertNotIn("iam-signing-private", backend)
        certificates = (ROOT / "deploy/cluster/base/pki/certificates.yaml").read_text(encoding="utf-8")
        self.assertIn("rotationPolicy: Always", certificates)
        self.assertIn("urn:sharewise:signer:iam:access:iam-local-1", certificates)
        self.assertIn("urn:sharewise:signer:service:finance:finance-shard-0", certificates)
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
        self.assertIn("sharewise.hoeft.foo", production_ingress)
        self.assertIn("PathPrefix(`/api`)", production_ingress)
        self.assertIn("secretName: sharewise-tls", production_ingress)
        self.assertIn("sharewise.hoeft.foo", certificate)
        self.assertIn("secretName: sharewise-tls", certificate)
        self.assertIn("kind: Certificate", certificate)
        self.assertIn("registry.example.invalid/sharewise-backend", production)
        self.assertNotIn("sharewise-postgres", production)
        self.assertIn('Host: "sharewise.hoeft.foo"', production_ingress)
        self.assertIn('X-Forwarded-Prefix: ""', production_ingress)
        staging = (ROOT / "deploy/cluster/overlays/staging/kustomization.yaml").read_text(encoding="utf-8")
        staging_ingress = (ROOT / "deploy/cluster/overlays/staging/ingress.yaml").read_text(encoding="utf-8")
        self.assertIn("https://sharewise-staging.hoeft.foo", staging)
        self.assertIn("Host(`sharewise-staging.hoeft.foo`)", staging_ingress)
        self.assertNotIn("sharewise.hoeft.foo", staging)
        self.assertNotIn("localhost:28447", staging)
        cluster_init = ROOT / "deploy/cluster/base/initdb/10-create-roles.sh"
        compose_init = ROOT / "deploy/postgres/10-create-roles.sh"
        self.assertEqual(cluster_init.read_bytes(), compose_init.read_bytes())
        postgres = (ROOT / "deploy/cluster/base/postgres.yaml").read_text(encoding="utf-8")
        self.assertIn("kind: StatefulSet", postgres)
        self.assertIn("claimName: postgres-data", postgres)
        self.assertIn(launch.POSTGRES_IMAGE, postgres)
        self.assertNotIn("prod.invalid", local_ingress)
        self.assertNotIn("sharewise.hoeft.foo", local_ingress)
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
        self.assertIn("kind: StatefulSet", local_render)
        self.assertIn("kind: NetworkPolicy", local_render)
        self.assertIn(launch.POSTGRES_IMAGE, local_render)
        self.assertNotIn("dev.sharewise.local/postgres", local_render)
        self.assertIn("namespace: sharewise", local_render)
        self.assertIn("Host(`localhost`)", local_render)
        self.assertIn("kind: Certificate", local_render)
        self.assertIn("iam-signing", local_render)
        self.assertIn("urn:sharewise:signer:iam:access:iam-local-1", local_render)
        self.assertNotIn("urn:sharewise:signer:iam:access:iam-main", local_render)
        self.assertIn("kind: Certificate", production_render)
        self.assertIn("kind: StatefulSet", production_render)
        self.assertNotIn("backend-fixture", production_render)
        self.assertIn(launch.POSTGRES_IMAGE, production_render)
        self.assertIn("sharewise.hoeft.foo", production_render)
        self.assertIn("name: transport-ca", certificate)
        self.assertIn("secretName: sharewise-tls", production_render)
        self.assertIn("urn:sharewise:signer:iam:access:iam-main", production_render)
        self.assertNotIn("finance-service-signing", production_render)
        self.assertNotIn("groups-service-signing", production_render)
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
        staging_render = subprocess.run(
            [kubectl, "kustomize", str(ROOT / "deploy/cluster/overlays/staging")],
            check=True, capture_output=True, text=True,
        ).stdout
        self.assertIn("kind: StatefulSet", staging_render)
        self.assertIn(launch.POSTGRES_IMAGE, staging_render)
        self.assertIn("https://sharewise-staging.hoeft.foo", staging_render)
        self.assertIn("Host(`sharewise-staging.hoeft.foo`)", staging_render)
        self.assertIn("kind: Certificate", staging_render)
        self.assertIn("secretName: sharewise-tls", staging_render)
        self.assertIn("commonName: sharewise-staging.hoeft.foo", staging_render)
        self.assertIn("gitlab-registry", staging_render)
        self.assertIn("gitlab-registry", production_render)
        self.assertIn("imagePullSecrets", production_render)
        self.assertRegex(
            staging_render,
            r"docker\.gitlab\.gwdg\.de/min-favs/sharewise/backend@sha256:[0-9a-f]{64}",
        )
        self.assertRegex(
            staging_render,
            r"docker\.gitlab\.gwdg\.de/min-favs/sharewise/frontend@sha256:[0-9a-f]{64}",
        )
        self.assertNotIn("localhost:28447", staging_render)
        self.assertNotIn("finance-service-signing", staging_render)
        self.assertNotIn("groups-service-signing", staging_render)
        self.assertNotIn("kind: Deployment\nmetadata:\n  name: cloudflared", staging_render)
        self.assertNotIn("secrets.example.yaml", staging_render)
        self.assertRegex(staging_render, r"name: sharewise-origin-[a-z0-9]+")
        self.assertIn("name: postgres-init\n", staging_render)
        self.assertNotRegex(staging_render, r"name: postgres-init-[a-z0-9]+")
        hashed = None
        for line in staging_render.splitlines():
            stripped = line.strip()
            if stripped.startswith("name: sharewise-origin-"):
                hashed = stripped.split(": ", 1)[1]
                break
        self.assertIsNotNone(hashed)
        self.assertGreaterEqual(staging_render.count(str(hashed)), 2)
        local_origin = None
        for line in local_render.splitlines():
            stripped = line.strip()
            if stripped.startswith("name: sharewise-origin-"):
                local_origin = stripped.split(": ", 1)[1]
                break
        self.assertIsNotNone(local_origin)
        self.assertIn(f"name: {local_origin}", local_render)
        certificate_staging = (ROOT / "deploy/cluster/overlays/staging/certificate.yaml").read_text(encoding="utf-8")
        self.assertIn("dnsNames:\n    - sharewise-staging.hoeft.foo\n", certificate_staging)
        self.assertIn("commonName: sharewise-staging.hoeft.foo", certificate_staging)
        cloudflared_render = subprocess.run(
            [kubectl, "kustomize", str(ROOT / "deploy/cluster/overlays/cloudflared")],
            check=True, capture_output=True, text=True,
        ).stdout
        self.assertIn("kind: Deployment", cloudflared_render)
        self.assertIn("name: cloudflared", cloudflared_render)
        self.assertIn("key: TUNNEL_TOKEN", cloudflared_render)
        self.assertIn("TUNNEL_ORIGIN_CA_POOL", cloudflared_render)
        self.assertIn("--metrics", cloudflared_render)
        self.assertIn("0.0.0.0:2000", cloudflared_render)
        self.assertNotIn("credentials.json", cloudflared_render)
        self.assertNotIn("noTLSVerify", cloudflared_render)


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
        self.assertNotIn('"docker.io":', text)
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


def _lookup_run(present: set[tuple[str, str]], errors: dict[tuple[str, str], str] | None = None):
    errors = errors or {}

    def run(argv):
        if "get" not in argv:
            return SimpleNamespace(returncode=0, stdout="", stderr="")
        kind = argv[argv.index("get") + 1]
        name = argv[argv.index("get") + 2]
        key = (kind, name)
        if key in errors:
            return SimpleNamespace(returncode=1, stdout="", stderr=errors[key])
        if key in present:
            return SimpleNamespace(returncode=0, stdout=name, stderr="")
        return SimpleNamespace(returncode=1, stdout="", stderr=f'{kind} "{name}" not found')

    return run


class PersistenceGuardTests(unittest.TestCase):
    def test_not_found_is_missing_and_api_errors_refuse(self) -> None:
        document = launch.plan("up", checkout=ROOT)
        tools = {"kubectl": "kubectl"}
        self.assertFalse(
            cluster.inspect_namespaced(document, tools, _lookup_run(set()), "pvc", "postgres-data", "sharewise")
        )
        with self.assertRaises(cluster.ClusterError) as raised:
            cluster.inspect_namespaced(
                document, tools, _lookup_run(set(), {("pvc", "postgres-data"): "connection refused"}),
                "pvc", "postgres-data", "sharewise",
            )
        self.assertIn("Cannot inspect", str(raised.exception))

    def test_ready_without_pvc_is_established_and_incomplete(self) -> None:
        document = launch.plan("up", checkout=ROOT)
        tools = {"kubectl": "kubectl"}
        state = cluster.persistence_state(
            document, tools, _lookup_run({("configmap", "sharewise-ready")}), "sharewise",
        )
        self.assertTrue(state.established)
        self.assertTrue(state.ready)
        self.assertFalse(state.pvc)

    def test_postgres_only_secret_rebuilds_backend_through_ensure_secrets(self) -> None:
        import base64
        import json
        document = launch.plan("up", checkout=ROOT)
        payload = json.dumps({
            "data": {
                "sharewise.database.app-password": base64.b64encode(b"app-secret").decode("ascii"),
                "sharewise.database.migrator-password": base64.b64encode(b"mig-secret").decode("ascii"),
            }
        })
        created: list[str] = []

        def run(argv):
            created.append(" ".join(argv))
            if "get" in argv and "sharewise-db-postgres" in argv and "-o" in argv:
                return SimpleNamespace(returncode=0, stdout=payload, stderr="")
            if "get" in argv:
                kind = argv[argv.index("get") + 1]
                name = argv[argv.index("get") + 2]
                if (kind, name) == ("secret", "sharewise-db-postgres"):
                    return SimpleNamespace(returncode=0, stdout=name, stderr="")
                return SimpleNamespace(returncode=1, stdout="", stderr=f'{kind} "{name}" not found')
            return SimpleNamespace(returncode=0, stdout="", stderr="")

        with patch("appstate._prepare_application_tls"):
            with patch("appstate._apply_tls_secret"):
                cluster._ensure_local_secrets(document, {"kubectl": "kubectl"}, run)
        self.assertTrue(any("sharewise-db-backend" in item and "create" in item for item in created))
        self.assertFalse(any("refusing" in item for item in created))

    def test_orphaned_backend_secret_without_postgres_is_refused(self) -> None:
        document = launch.plan("up", checkout=ROOT)
        tools = {"kubectl": "kubectl"}
        run = _lookup_run({("secret", "sharewise-db-backend")})
        with patch("appstate._prepare_application_tls"):
            with patch("appstate._apply_tls_secret"):
                with self.assertRaises(cluster.ClusterError) as raised:
                    cluster._ensure_local_secrets(document, tools, run)
        self.assertIn("sharewise-db-backend", str(raised.exception))
        self.assertIn("destroy", str(raised.exception))

    def test_secrets_alone_are_not_an_established_deployment(self) -> None:
        document = launch.plan("up", checkout=ROOT)
        tools = {"kubectl": "kubectl"}
        state = cluster.persistence_state(
            document,
            tools,
            _lookup_run({("secret", "sharewise-db-postgres"), ("secret", "sharewise-db-backend")}),
            "sharewise",
        )
        self.assertFalse(state.established)
        self.assertTrue(state.postgres_secret)

    def test_ensure_secrets_refuses_lost_postgres_volume(self) -> None:
        document = launch.plan("up", checkout=ROOT)
        tools = {"kubectl": "kubectl"}
        run = _lookup_run({("configmap", "sharewise-ready"), ("secret", "sharewise-db-postgres")})
        with patch("appstate._prepare_application_tls"):
            with patch("appstate._apply_tls_secret"):
                with self.assertRaises(cluster.ClusterError) as raised:
                    cluster._ensure_local_secrets(document, tools, run)
        self.assertIn("postgres-data", str(raised.exception))

    def test_backend_secret_is_rebuilt_from_postgres_secret(self) -> None:
        import base64
        import json
        document = launch.plan("up", checkout=ROOT)
        payload = json.dumps({
            "data": {
                "sharewise.database.app-password": base64.b64encode(b"app-secret").decode("ascii"),
                "sharewise.database.migrator-password": base64.b64encode(b"mig-secret").decode("ascii"),
            }
        })
        calls: list[list[str]] = []

        def run(argv):
            calls.append(list(argv))
            joined = " ".join(argv)
            if "get" in argv and "sharewise-db-postgres" in argv and "-o" in argv:
                return SimpleNamespace(returncode=0, stdout=payload, stderr="")
            if "create" in argv and "sharewise-db-backend" in argv:
                self.assertTrue(any("sharewise.database.app-password" in part for part in argv))
                return SimpleNamespace(returncode=0, stdout="", stderr="")
            return SimpleNamespace(returncode=0, stdout="", stderr="")

        cluster._recreate_backend_secret_from_postgres(
            document, {"kubectl": "kubectl"}, run, "sharewise",
        )
        self.assertTrue(any("sharewise-db-backend" in " ".join(call) for call in calls))
        self.assertFalse(any("generate-assets" in " ".join(call) for call in calls))


class PortBindingTests(unittest.TestCase):
    def test_parse_published_ports_keeps_host_ip(self) -> None:
        rows = cluster.parse_published_ports(
            "80/tcp -> 127.0.0.1:18180\n443/tcp -> 0.0.0.0:28443\n"
        )
        self.assertIn(("127.0.0.1", "18180", "80"), rows)
        self.assertIn(("0.0.0.0", "28443", "443"), rows)

    def test_wildcard_https_binding_is_refused(self) -> None:
        document = launch.plan("up", checkout=ROOT)
        calls: list[list[str]] = []

        def run(argv):
            calls.append(list(argv))
            if argv[:2] == ["docker", "port"] or argv[0].endswith("docker") and "port" in argv:
                return SimpleNamespace(
                    returncode=0,
                    stdout=(
                        "80/tcp -> 127.0.0.1:18180\n"
                        "443/tcp -> 0.0.0.0:28443\n"
                        "9101/tcp -> 127.0.0.1:18181\n"
                        "9443/tcp -> 127.0.0.1:28445\n"
                    ),
                    stderr="",
                )
            return SimpleNamespace(returncode=0, stdout="", stderr="")

        with self.assertRaises(cluster.ClusterError) as raised:
            cluster._ensure_ingress_ports(document, {"docker": "docker", "k3d": "k3d"}, run)
        self.assertIn("0.0.0.0:28443", str(raised.exception))

    def test_extra_wildcard_publish_beside_loopback_is_refused(self) -> None:
        document = launch.plan("up", checkout=ROOT)

        def run(argv):
            if "port" in argv:
                return SimpleNamespace(
                    returncode=0,
                    stdout=(
                        "80/tcp -> 127.0.0.1:18180\n"
                        "443/tcp -> 127.0.0.1:28443\n"
                        "443/tcp -> 0.0.0.0:28443\n"
                        "9101/tcp -> 127.0.0.1:18181\n"
                        "9443/tcp -> 127.0.0.1:28445\n"
                    ),
                    stderr="",
                )
            return SimpleNamespace(returncode=0, stdout="", stderr="")

        with self.assertRaises(cluster.ClusterError) as raised:
            cluster._ensure_ingress_ports(document, {"docker": "docker", "k3d": "k3d"}, run)
        self.assertIn("also publishes", str(raised.exception))


class CredentialFileTests(unittest.TestCase):
    def test_private_files_are_mode_600(self) -> None:
        with tempfile.TemporaryDirectory() as temp:
            path = Path(temp) / "kubeconfig"
            path.write_text("stale", encoding="utf-8")
            os.chmod(path, 0o644)
            cluster._write_private_text(path, "apiVersion: v1\n")
            self.assertEqual(stat.S_IMODE(path.stat().st_mode), 0o600)

    def test_destroy_removes_database_credential_assets(self) -> None:
        with tempfile.TemporaryDirectory() as temp:
            state = Path(temp) / "state"
            secrets = state / "assets" / "secrets"
            tls = state / "assets" / "tls"
            secrets.mkdir(parents=True)
            tls.mkdir(parents=True)
            (secrets / "sharewise.database.app-password").write_text("x", encoding="utf-8")
            (tls / "fullchain.pem").write_text("cert", encoding="utf-8")
            document = launch.plan("destroy", checkout=ROOT, confirm=True)
            document["state_dir"] = str(state)
            document["kubeconfig"] = str(state / "kubeconfig")
            (state / "kubeconfig").write_text("cfg", encoding="utf-8")

            def run(argv):
                return SimpleNamespace(returncode=0, stdout="", stderr="")

            with patch.object(cluster, "require_docker_socket", return_value=Path("/dev/null")):
                with patch.object(cluster, "require_tool_versions", return_value={"k3d": "k3d", "kubectl": "kubectl", "docker": "docker"}):
                    cluster.run_plan(document, environ=os.environ, run=run)
            self.assertFalse(secrets.exists())
            self.assertTrue((tls / "fullchain.pem").is_file())

    def test_destroy_removes_recorded_unique_image_tags(self) -> None:
        with tempfile.TemporaryDirectory() as temp:
            state = Path(temp) / "state"
            state.mkdir()
            (state / "last-build-id").write_text("oldbuild\n", encoding="utf-8")
            (state / "runs" / "smoke-abc").mkdir(parents=True)
            document = launch.plan("destroy", checkout=ROOT, confirm=True)
            document["state_dir"] = str(state)
            document["kubeconfig"] = str(state / "kubeconfig")
            calls: list[list[str]] = []

            def run(argv):
                calls.append(list(argv))
                return SimpleNamespace(returncode=0, stdout="", stderr="")

            with patch.object(cluster, "require_docker_socket", return_value=Path("/dev/null")):
                with patch.object(
                    cluster,
                    "require_tool_versions",
                    return_value={"k3d": "k3d", "kubectl": "kubectl", "docker": "docker"},
                ):
                    cluster.run_plan(document, environ=os.environ, run=run)
            joined = [" ".join(call) for call in calls]
            self.assertTrue(any("docker rmi" in item and "dev.sharewise.local/backend:oldbuild" in item for item in joined))
            self.assertFalse(any("dev.sharewise.local/postgres:" in item for item in joined if "docker rmi" in item))
            self.assertTrue(any("docker rmi" in item and "dev.sharewise.local/backend:smoke-abc" in item for item in joined))
            self.assertFalse(any(item.endswith(":dev") or item.endswith(":dev-staged") for item in joined if "docker rmi" in item))
            self.assertFalse((state / "last-build-id").exists())


class BuildIdentityTests(unittest.TestCase):
    def test_explicit_build_id_env_is_not_the_rollout_tag(self) -> None:
        source = CLUSTER_MODULE.read_text(encoding="utf-8")
        self.assertIn("rollout tag", source)
        self.assertNotIn(
            'build_id = os.environ.get("SHAREWISE_K3D_BUILD_ID") or uuid.uuid4().hex',
            source,
        )
        document = launch.plan("up", checkout=ROOT)
        calls: list[list[str]] = []

        def run(argv):
            calls.append(list(argv))
            return SimpleNamespace(returncode=0, stdout="", stderr="")

        fake_uuid = SimpleNamespace(hex="generatedid")
        with patch.dict(os.environ, {"SHAREWISE_K3D_BUILD_ID": "repeated"}):
            with patch.object(cluster.uuid, "uuid4", return_value=fake_uuid):
                with patch.object(cluster, "invoke", side_effect=lambda run, argv, stream=False: run(argv)):
                    build_id = cluster._build_images(
                        document, {"docker": "docker", "k3d": "k3d"}, run,
                    )
        self.assertEqual(build_id, "generatedid")
        self.assertTrue(any(":generatedid" in " ".join(call) for call in calls if "tag" in call))
        self.assertFalse(any(":repeated" in " ".join(call) for call in calls))
        self.assertTrue(any("docker pull" in " ".join(call) and launch.POSTGRES_IMAGE in " ".join(call) for call in calls))
        self.assertFalse(any("k3d image import" in " ".join(call) for call in calls))
        self.assertFalse(any("docker save" in " ".join(call) for call in calls))


class RegistryLifecycleTests(unittest.TestCase):
    def test_missing_registry_inspect_is_none(self) -> None:
        document = launch.plan("up", checkout=ROOT)

        def run(argv):
            return SimpleNamespace(
                returncode=1, stdout="", stderr='Error: No such object: k3d-sharewise-local-registry\n',
            )

        self.assertIsNone(
            cluster._registry_is_running(document, {"docker": "docker"}, run)
        )

    def test_registry_inspect_daemon_error_is_refused(self) -> None:
        document = launch.plan("up", checkout=ROOT)

        def run(argv):
            return SimpleNamespace(
                returncode=1, stdout="", stderr="Cannot connect to the Docker daemon\n",
            )

        with self.assertRaises(cluster.ClusterError) as raised:
            cluster._registry_is_running(document, {"docker": "docker"}, run)
        self.assertIn("Cannot inspect registry", str(raised.exception))
        self.assertIn("Docker daemon", str(raised.exception))

    def test_down_does_not_skip_stop_after_inspect_failure(self) -> None:
        document = launch.plan("down", checkout=ROOT)

        def run(argv):
            if argv[:3] == ["docker", "inspect", "-f"]:
                return SimpleNamespace(
                    returncode=1, stdout="", stderr="Cannot connect to the Docker daemon\n",
                )
            return SimpleNamespace(returncode=0, stdout="", stderr="")

        with patch.object(cluster, "require_docker_socket", return_value=Path("/dev/null")):
            with patch.object(
                cluster,
                "require_tool_versions",
                return_value={"k3d": "k3d", "kubectl": "kubectl", "docker": "docker"},
            ):
                with self.assertRaises(cluster.ClusterError) as raised:
                    cluster.run_plan(document, environ=os.environ, run=run)
        self.assertIn("Cannot inspect registry", str(raised.exception))

    def test_exited_registry_is_started_not_recreated(self) -> None:
        document = launch.plan("up", checkout=ROOT)
        calls: list[list[str]] = []
        running = {"value": "false"}

        def run(argv):
            calls.append(list(argv))
            if argv[:3] == ["docker", "inspect", "-f"]:
                return SimpleNamespace(returncode=0, stdout=running["value"] + "\n", stderr="")
            if argv[:2] == ["docker", "start"]:
                running["value"] = "true"
                return SimpleNamespace(returncode=0, stdout="", stderr="")
            return SimpleNamespace(returncode=0, stdout="", stderr="")

        cluster._ensure_registry(document, {"docker": "docker", "k3d": "k3d"}, run, Path("/var/run/docker.sock"))
        joined = [" ".join(call) for call in calls]
        self.assertTrue(any("docker start k3d-sharewise-local-registry" in item for item in joined))
        self.assertFalse(any("registry create" in item for item in joined))

    def test_missing_registry_is_created(self) -> None:
        document = launch.plan("up", checkout=ROOT)
        calls: list[list[str]] = []

        def run(argv):
            calls.append(list(argv))
            if argv[:3] == ["docker", "inspect", "-f"]:
                return SimpleNamespace(returncode=1, stdout="", stderr="No such container")
            return SimpleNamespace(returncode=0, stdout="", stderr="")

        cluster._ensure_registry(document, {"docker": "docker", "k3d": "k3d"}, run, Path("/var/run/docker.sock"))
        self.assertTrue(any("registry create" in " ".join(call) for call in calls))
        self.assertFalse(any(call[:2] == ["docker", "start"] for call in calls))

    def test_running_registry_is_left_alone(self) -> None:
        document = launch.plan("up", checkout=ROOT)
        calls: list[list[str]] = []

        def run(argv):
            calls.append(list(argv))
            if argv[:3] == ["docker", "inspect", "-f"]:
                return SimpleNamespace(returncode=0, stdout="true\n", stderr="")
            return SimpleNamespace(returncode=0, stdout="", stderr="")

        cluster._ensure_registry(document, {"docker": "docker", "k3d": "k3d"}, run, Path("/var/run/docker.sock"))
        self.assertEqual(len(calls), 1)
        self.assertEqual(calls[0][:3], ["docker", "inspect", "-f"])

    def test_down_stops_the_registry(self) -> None:
        document = launch.plan("down", checkout=ROOT)
        calls: list[list[str]] = []

        def run(argv):
            calls.append(list(argv))
            if argv[:3] == ["docker", "inspect", "-f"]:
                return SimpleNamespace(returncode=0, stdout="true\n", stderr="")
            return SimpleNamespace(returncode=0, stdout="", stderr="")

        with patch.object(cluster, "require_docker_socket", return_value=Path("/dev/null")):
            with patch.object(
                cluster,
                "require_tool_versions",
                return_value={"k3d": "k3d", "kubectl": "kubectl", "docker": "docker"},
            ):
                cluster.run_plan(document, environ=os.environ, run=run)
        joined = [" ".join(call) for call in calls]
        self.assertTrue(any("k3d cluster stop" in item for item in joined))
        self.assertTrue(any("docker stop k3d-sharewise-local-registry" in item for item in joined))
        stop_cluster = next(i for i, item in enumerate(joined) if "k3d cluster stop" in item)
        stop_registry = next(i for i, item in enumerate(joined) if "docker stop k3d-sharewise-local-registry" in item)
        self.assertLess(stop_cluster, stop_registry)

    def test_existing_cluster_starts_before_the_registry(self) -> None:
        document = launch.plan("up", checkout=ROOT)
        calls: list[list[str]] = []
        running = {"value": "true"}

        def run(argv):
            calls.append(list(argv))
            if argv[1:3] == ["cluster", "list"]:
                return SimpleNamespace(
                    returncode=0, stdout="sharewise-local-k3d   1/1   0/0   true\n", stderr="",
                )
            if argv[1:3] == ["cluster", "start"]:
                return SimpleNamespace(returncode=0, stdout="", stderr="")
            if argv[:3] == ["docker", "inspect", "-f"]:
                return SimpleNamespace(returncode=0, stdout=running["value"] + "\n", stderr="")
            if argv[:2] == ["docker", "stop"]:
                running["value"] = "false"
                return SimpleNamespace(returncode=0, stdout="", stderr="")
            if argv[:2] == ["docker", "start"]:
                running["value"] = "true"
                return SimpleNamespace(returncode=0, stdout="", stderr="")
            return SimpleNamespace(returncode=0, stdout="", stderr="")

        cluster._bring_up_cluster(
            document, {"docker": "docker", "k3d": "k3d", "kubectl": "kubectl"},
            run, Path("/var/run/docker.sock"), Path("/tmp/k3d.yaml"),
        )
        joined = [" ".join(call) for call in calls]
        stop_at = next(i for i, item in enumerate(joined) if "docker stop k3d-sharewise-local-registry" in item)
        start_at = next(i for i, item in enumerate(joined) if "cluster start" in item)
        registry_at = next(i for i, item in enumerate(joined) if "docker start k3d-sharewise-local-registry" in item)
        self.assertLess(stop_at, start_at)
        self.assertLess(start_at, registry_at)
        self.assertFalse(any("cluster create" in item for item in joined))

    def test_new_cluster_creates_the_registry_before_cluster_create(self) -> None:
        document = launch.plan("up", checkout=ROOT)
        calls: list[list[str]] = []

        def run(argv):
            calls.append(list(argv))
            if argv[1:3] == ["cluster", "list"]:
                return SimpleNamespace(returncode=0, stdout="", stderr="")
            if argv[:3] == ["docker", "inspect", "-f"]:
                return SimpleNamespace(returncode=1, stdout="", stderr="No such container")
            return SimpleNamespace(returncode=0, stdout="", stderr="")

        cluster._bring_up_cluster(
            document, {"docker": "docker", "k3d": "k3d", "kubectl": "kubectl"},
            run, Path("/var/run/docker.sock"), Path("/tmp/k3d.yaml"),
        )
        joined = [" ".join(call) for call in calls]
        create_reg = next(i for i, item in enumerate(joined) if "registry create" in item)
        create_cluster = next(i for i, item in enumerate(joined) if "cluster create" in item)
        self.assertLess(create_reg, create_cluster)

    def test_cluster_start_dns_race_is_ok_when_nodes_are_ready(self) -> None:
        document = launch.plan("up", checkout=ROOT)
        with tempfile.TemporaryDirectory() as temp:
            kubeconfig = Path(temp) / "kubeconfig"
            kubeconfig.write_text("apiVersion: v1\n", encoding="utf-8")
            document["kubeconfig"] = str(kubeconfig)

            waited = {"value": False}

            def run(argv):
                if argv[1:3] == ["cluster", "start"]:
                    return SimpleNamespace(
                        returncode=1, stdout="", stderr="status=restarting cluster dns configmap",
                    )
                if "wait" in argv and "--for=condition=Ready" in argv and "nodes" in argv:
                    waited["value"] = True
                    return SimpleNamespace(returncode=0, stdout="node/k3d-sharewise-local-k3d-server-0 condition met\n", stderr="")
                return SimpleNamespace(returncode=0, stdout="", stderr="")

            cluster._start_existing_cluster(
                document, {"k3d": "k3d", "kubectl": "kubectl", "docker": "docker"}, run,
            )
            self.assertTrue(waited["value"])


class UniqueTagGcTests(unittest.TestCase):
    def test_unique_refs_never_include_dev_tag(self) -> None:
        document = launch.plan("up", checkout=ROOT)
        refs = cluster.unique_image_refs(document, "abc123")
        self.assertTrue(refs)
        self.assertIn("dev.sharewise.local/backend:abc123", refs)
        self.assertIn("dev.sharewise.local/backend:abc123-staged", refs)
        self.assertFalse(any(ref.endswith(":dev") or ref.endswith(":dev-staged") for ref in refs))
        self.assertEqual(cluster.unique_image_refs(document, "dev"), [])
        self.assertEqual(cluster.unique_image_refs(document, ""), [])

    def test_destroy_plan_without_images_still_names_workload_tags(self) -> None:
        document = launch.plan("destroy", checkout=ROOT, confirm=True)
        self.assertEqual(document["images"], [])
        refs = cluster.unique_image_refs(document, "oldbuild")
        self.assertIn("dev.sharewise.local/backend:oldbuild", refs)
        self.assertNotIn("dev.sharewise.local/postgres:oldbuild", refs)
        self.assertIn("dev.sharewise.local/backend:oldbuild-staged", refs)


class ModuleSplitTests(unittest.TestCase):
    def test_lifecycle_runtime_and_appstate_are_separate_modules(self) -> None:
        k3d = ROOT / "deploy" / "k3d"
        runtime_src = (k3d / "runtime.py").read_text(encoding="utf-8")
        appstate_src = (k3d / "appstate.py").read_text(encoding="utf-8")
        disposable_src = (k3d / "disposable.py").read_text(encoding="utf-8")
        self.assertNotIn("from cluster import", runtime_src)
        self.assertNotIn("from appstate import", runtime_src)
        self.assertNotIn("from cluster import", appstate_src)
        self.assertIn("from runtime import", appstate_src)
        self.assertIn("from runtime import", disposable_src)
        self.assertNotIn("from cluster import", disposable_src)


if __name__ == "__main__":
    unittest.main()

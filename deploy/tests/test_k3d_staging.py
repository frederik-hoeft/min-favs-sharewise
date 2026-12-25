"""Daemon-free isolated staging k3d launcher (P91CP-T02)."""

from __future__ import annotations

from pathlib import Path
import re
import sys
import tempfile
from types import SimpleNamespace
from unittest.mock import patch
import unittest

ROOT = Path(__file__).resolve().parents[2]
sys.path.insert(0, str(ROOT / "deploy" / "k3d"))
import launch  # noqa: E402
import staging  # noqa: E402
import staging_cluster  # noqa: E402


def write_versions(directory: Path) -> Path:
    path = directory / "versions.env"
    path.write_text(
        "K3D_VERSION=v5.9.0\n"
        "K3S_IMAGE=docker.io/rancher/k3s:v1.35.5-k3s1\n"
        "KUBECTL_VERSION=v1.35.5\n"
        "K3D_REGISTRY_DOCKERD_IMAGE=docker.io/ligfx/k3d-registry-dockerd:v0.12@sha256:"
        "a2b5bf157e7fe7a42f35c1ff55b2d2c82066f5ff015e30d12c1d4b98c886710a\n"
        "CLOUDFLARED_IMAGE=docker.io/cloudflare/cloudflared:2026.12.2@sha256:"
        "1984c699f48667554b8249e4f4953bf3d217ec20a9f6974a3770fb79712087e4\n",
        encoding="utf-8",
    )
    return path


class StagingClusterNameTests(unittest.TestCase):
    def test_staging_and_developer_launchers_admit_only_their_own_cluster(self) -> None:
        self.assertEqual(staging.resolve_cluster(None), "sharewise-staging-k3d")
        self.assertEqual(staging.resolve_cluster("sharewise-staging-k3d"), "sharewise-staging-k3d")
        with self.assertRaises(staging.LaunchError):
            staging.resolve_cluster("sharewise-local-k3d")
        with self.assertRaises(launch.LaunchError):
            launch.resolve_cluster("sharewise-staging-k3d")


class StagingHostPortTests(unittest.TestCase):
    def test_staging_ports_are_loopback_and_isolated_from_developer_k3d(self) -> None:
        bindings = staging.host_bindings()
        staging.validate_host_ports(bindings, reserved=staging.staging_reserved_ports())
        self.assertEqual(
            {label: binding.as_host_port() for label, binding in bindings.items()},
            {
                "api": "127.0.0.1:16444",
                "http": "127.0.0.1:18182",
                "https": "127.0.0.1:28447",
            },
        )
        developer = launch.host_bindings()
        launch.validate_host_ports(developer)
        staging_ports = {binding.port for binding in bindings.values()}
        developer_ports = {binding.port for binding in developer.values()}
        self.assertFalse(staging_ports & developer_ports)
        for port in staging_ports:
            self.assertIn(port, launch.RESERVED_HOST_PORTS)

    def test_staging_refuses_developer_https_port(self) -> None:
        with self.assertRaises(staging.LaunchError):
            staging.validate_host_ports(
                {"https": staging.HostBinding("127.0.0.1", 28443)},
                reserved=staging.staging_reserved_ports(),
            )


class StagingPlanTests(unittest.TestCase):
    def test_up_plan_is_isolated_from_the_developer_cluster(self) -> None:
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp) / "checkout"
            (root / "deploy" / "k3d").mkdir(parents=True)
            (root / "deploy" / "cluster" / "overlays" / "staging").mkdir(parents=True)
            write_versions(root / "deploy" / "k3d")
            document = staging.plan(
                "up",
                checkout=root,
                versions_file=root / "deploy" / "k3d" / "versions.env",
            )
            self.assertEqual(document["cluster"], "sharewise-staging-k3d")
            self.assertEqual(document["api_url"], "https://host.docker.internal:16444")
            self.assertEqual(document["application_host"], "sharewise-staging.hoeft.foo")
            self.assertEqual(document["staging_iam_issuer"], "https://sharewise-staging.hoeft.foo")
            self.assertEqual(
                document["kubeconfig"],
                str(root / "deploy" / ".k3d" / "staging" / "kubeconfig"),
            )
            self.assertEqual(
                document["developer_kubeconfig"],
                str(root / "deploy" / ".k3d" / "kubeconfig"),
            )
            self.assertNotEqual(document["kubeconfig"], document["developer_kubeconfig"])
            self.assertFalse(document["kubeconfig_update_default"])
            self.assertEqual(
                document["overlay"],
                str(root / "deploy" / "cluster" / "overlays" / "staging"),
            )
            self.assertEqual(document["reset_command"], "staging-k3d.sh destroy --yes")
            self.assertEqual(
                document["secrets"],
                str(root / "deploy" / "cluster" / "overlays" / "staging" / "secrets.enc.yaml"),
            )
            self.assertEqual(
                document["connector_overlay"],
                str(root / "deploy" / "cluster" / "overlays" / "cloudflared"),
            )
            self.assertEqual(
                document["age_key"],
                str(root / "deploy" / ".k3d" / "sops-age-staging.key"),
            )
            self.assertNotIn("images", document)
            self.assertNotIn("tunnel", document)
            self.assertNotIn("tokens_path", document)
            self.assertNotIn("registry_password", document)
            self.assertNotIn("connector_token", document)

    def test_apply_is_a_lifecycle_command(self) -> None:
        for command in ("apply", "encrypt", "secrets", "connector", "restart"):
            self.assertEqual(staging.resolve_command(command, confirm=False), command)
            self.assertIn(command, staging.COMMANDS)
        self.assertNotIn("smoke", staging.COMMANDS)

    def test_destroy_requires_yes(self) -> None:
        with self.assertRaises(staging.LaunchError):
            staging.resolve_command("destroy", confirm=False)
        self.assertEqual(staging.resolve_command("destroy", confirm=True), "destroy")
        with self.assertRaises(staging.LaunchError):
            staging.resolve_command("apply", confirm=True)


class StagingConfigTests(unittest.TestCase):
    def test_generated_config_has_no_registry_or_developer_ports(self) -> None:
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp) / "checkout"
            (root / "deploy" / "k3d").mkdir(parents=True)
            write_versions(root / "deploy" / "k3d")
            document = staging.plan(
                "up",
                checkout=root,
                versions_file=root / "deploy" / "k3d" / "versions.env",
            )
            text = staging_cluster.k3d_config_text(document)
            self.assertIn('hostPort: "16444"', text)
            self.assertIn("127.0.0.1:18182:80", text)
            self.assertIn("127.0.0.1:28447:443", text)
            self.assertNotIn("15000", text)
            self.assertNotIn("28443", text)
            self.assertNotIn("16443", text)
            self.assertNotIn("18180", text)
            self.assertNotIn("registries:", text)
            self.assertNotIn("dev.sharewise.local", text)
            self.assertIn("updateDefaultKubeconfig: false", text)


class StagingIsolationSourceTests(unittest.TestCase):
    def test_staging_overlay_declares_the_canonical_origin_and_digest_pins(self) -> None:
        overlay = (ROOT / "deploy/cluster/overlays/staging/kustomization.yaml").read_text(
            encoding="utf-8"
        )
        self.assertIn("https://sharewise-staging.hoeft.foo", overlay)
        self.assertIn("docker.gitlab.gwdg.de/min-favs/sharewise/backend", overlay)
        self.assertIn("docker.gitlab.gwdg.de/min-favs/sharewise/frontend", overlay)
        self.assertRegex(overlay, r"digest:\s+sha256:[0-9a-f]{64}")
        self.assertNotIn("localhost:28447", overlay)
        self.assertNotIn("cloudflared", overlay)
        self.assertNotIn("registry.example.invalid", overlay)
        self.assertFalse((ROOT / "deploy/cluster/overlays/staging-tunnel").exists())
        self.assertFalse((ROOT / "deploy/k3d/cloudflared.yaml").exists())
        self.assertTrue(
            (ROOT / "deploy/cluster/components/cloudflared/cloudflared.yaml").is_file()
        )
        component = (
            ROOT / "deploy/cluster/components/cloudflared/kustomization.yaml"
        ).read_text(encoding="utf-8")
        self.assertIn("kind: Component", component)
        selector = (ROOT / "deploy/cluster/overlays/cloudflared/kustomization.yaml").read_text(
            encoding="utf-8"
        )
        self.assertIn("kind: Kustomization", selector)
        self.assertIn("../../components/cloudflared", selector)
        self.assertNotIn("../../base", selector)

    def test_optional_cloudflared_uses_a_native_tunnel_token(self) -> None:
        manifest = (
            ROOT / "deploy/cluster/components/cloudflared/cloudflared.yaml"
        ).read_text(encoding="utf-8")
        self.assertIn("name: TUNNEL_TOKEN", manifest)
        self.assertIn("secretKeyRef:", manifest)
        self.assertIn("name: cloudflared-tunnel", manifest)
        self.assertIn("key: TUNNEL_TOKEN", manifest)
        self.assertIn("TUNNEL_ORIGIN_CA_POOL", manifest)
        self.assertIn("/run/origin-ca/ca.pem", manifest)
        self.assertIn("--metrics", manifest)
        self.assertIn("0.0.0.0:2000", manifest)
        self.assertIn("port: 2000", manifest)
        self.assertLess(manifest.find("--metrics"), manifest.find("path: /ready"))
        self.assertIn("name: transport-ca", manifest)
        versions = launch.load_versions(ROOT / "deploy" / "k3d" / "versions.env")
        self.assertIn(f"image: {versions['CLOUDFLARED_IMAGE']}", manifest)
        self.assertNotIn("credentials.json", manifest)
        self.assertNotIn("config.yml", manifest)
        self.assertNotIn("noTLSVerify: true", manifest)
        self.assertNotIn("caPool:", manifest)
        example = (ROOT / "deploy/cluster/overlays/staging/secrets.example.yaml").read_text(
            encoding="utf-8"
        )
        self.assertIn("name: cloudflared-tunnel", example)
        self.assertIn("TUNNEL_TOKEN:", example)
        self.assertIn("name: gitlab-registry", example)
        self.assertIn("name: sharewise-db-postgres", example)
        overlay = (ROOT / "deploy/cluster/overlays/staging/kustomization.yaml").read_text(
            encoding="utf-8"
        )
        self.assertNotIn("secrets.example.yaml", overlay)
        self.assertNotIn("secrets.enc.yaml", overlay)
        sops = (ROOT / "deploy/cluster/.sops.yaml").read_text(encoding="utf-8")
        self.assertIn("overlays/staging/secrets\\.enc\\.yaml$", sops)
        self.assertIn("overlays/production/secrets\\.enc\\.yaml$", sops)
        self.assertNotIn("overlays/(staging|production)/secrets", sops)
        runtime = (ROOT / "deploy/k3d/runtime.py").read_text(encoding="utf-8")
        self.assertIn("--cascade=foreground", runtime)
        self.assertIn("--wait=true", runtime)


class StagingSecretExampleTests(unittest.TestCase):
    def test_example_documents_secret_shape_without_usable_passwords(self) -> None:
        text = (ROOT / "deploy/cluster/overlays/staging/secrets.example.yaml").read_text(
            encoding="utf-8"
        )
        hex_secret = re.compile(r"^[0-9a-f]{64,128}$")
        documents: list[dict[str, str]] = []
        current: dict[str, str] = {}
        name = ""
        for line in text.splitlines():
            stripped = line.strip()
            if stripped == "---":
                if name:
                    documents.append({"name": name, **current})
                current = {}
                name = ""
                continue
            if stripped.startswith("name: "):
                name = stripped.split(": ", 1)[1]
            if stripped.startswith("sharewise.database.") or stripped.startswith("postgres_admin_password:"):
                key, value = stripped.split(":", 1)
                current[key] = value.strip()
        if name:
            documents.append({"name": name, **current})
        postgres = next(doc for doc in documents if doc["name"] == "sharewise-db-postgres")
        backend = next(doc for doc in documents if doc["name"] == "sharewise-db-backend")
        self.assertFalse(hex_secret.fullmatch(postgres["postgres_admin_password"]))
        self.assertFalse(hex_secret.fullmatch(postgres["sharewise.database.app-password"]))
        self.assertFalse(hex_secret.fullmatch(postgres["sharewise.database.migrator-password"]))
        self.assertNotEqual(
            postgres["sharewise.database.app-password"],
            postgres["sharewise.database.migrator-password"],
        )
        self.assertEqual(
            postgres["sharewise.database.app-password"],
            backend["sharewise.database.app-password"],
        )
        self.assertEqual(
            postgres["sharewise.database.migrator-password"],
            backend["sharewise.database.migrator-password"],
        )
        self.assertIn("openssl rand -hex 32", text)
        self.assertIn("staging-k3d.sh encrypt", text)
        self.assertIn("staging-k3d.sh secrets", text)
        self.assertIn("sharewise-db-postgres and sharewise-db-backend", text)
        readme = (ROOT / "deploy/README.md").read_text(encoding="utf-8")
        self.assertIn("staging-k3d.sh encrypt", readme)
        self.assertIn("staging-k3d.sh secrets", readme)
        self.assertIn("Certificate Authority Pool", readme)
        self.assertIn("/run/origin-ca/ca.pem", readme)
        self.assertNotIn('"auth":', text)
        self.assertIn("username and password", text)
        sops = (ROOT / "deploy/cluster/.sops.yaml").read_text(encoding="utf-8")
        self.assertIn("age-keygen -pq=false", sops)


class StagingRunnerGuardTests(unittest.TestCase):
    def test_wildcard_https_publish_is_refused(self) -> None:
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp) / "checkout"
            (root / "deploy" / "k3d").mkdir(parents=True)
            write_versions(root / "deploy" / "k3d")
            document = staging.plan(
                "status",
                checkout=root,
                versions_file=root / "deploy" / "k3d" / "versions.env",
            )

            def run(argv):
                if "port" in argv:
                    return SimpleNamespace(
                        returncode=0,
                        stdout=(
                            "80/tcp -> 127.0.0.1:18182\n"
                            "443/tcp -> 0.0.0.0:28447\n"
                        ),
                        stderr="",
                    )
                return SimpleNamespace(returncode=0, stdout="", stderr="")

            with self.assertRaises(staging_cluster.ClusterError) as raised:
                staging_cluster.ensure_loopback_load_balancer_ports(
                    document,
                    {"docker": "docker", "k3d": "k3d"},
                    run,
                    (
                        (str(document["host_bindings"]["http"]), "80"),
                        (str(document["host_bindings"]["https"]), "443"),
                    ),
                )
            self.assertIn("0.0.0.0:28447", str(raised.exception))

    def test_destroy_does_not_remove_the_developer_kubeconfig(self) -> None:
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp) / "checkout"
            (root / "deploy" / "k3d").mkdir(parents=True)
            write_versions(root / "deploy" / "k3d")
            document = staging.plan(
                "destroy",
                checkout=root,
                confirm=True,
                versions_file=root / "deploy" / "k3d" / "versions.env",
            )
            developer = Path(str(document["developer_kubeconfig"]))
            developer.parent.mkdir(parents=True, exist_ok=True)
            developer.write_text("developer-kubeconfig\n", encoding="utf-8")
            staging_kube = Path(str(document["kubeconfig"]))
            staging_kube.parent.mkdir(parents=True, exist_ok=True)
            staging_kube.write_text("staging-kubeconfig\n", encoding="utf-8")
            leftover = Path(str(document["state_dir"])) / "cluster"
            leftover.mkdir(parents=True, exist_ok=True)
            (leftover / "copied.yaml").write_text("rewrite\n", encoding="utf-8")

            def run(argv):
                return SimpleNamespace(returncode=0, stdout="", stderr="")

            with patch("staging_cluster.require_docker_socket"):
                with patch(
                    "staging_cluster.require_tool_versions",
                    return_value={"docker": "docker", "k3d": "k3d", "kubectl": "kubectl"},
                ):
                    staging_cluster.run_plan(document, environ={}, run=run)
            self.assertTrue(developer.is_file())
            self.assertEqual(developer.read_text(encoding="utf-8"), "developer-kubeconfig\n")
            self.assertFalse(staging_kube.exists())
            self.assertFalse(leftover.exists())

    def test_apply_uses_the_tracked_overlay_path(self) -> None:
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp) / "checkout"
            overlay = root / "deploy" / "cluster" / "overlays" / "staging"
            overlay.mkdir(parents=True)
            (overlay / "kustomization.yaml").write_text("kind: Kustomization\n", encoding="utf-8")
            (root / "deploy" / "cluster" / "base").mkdir(parents=True)
            (root / "deploy" / "cluster" / "base" / "namespace.yaml").write_text(
                "kind: Namespace\n", encoding="utf-8"
            )
            (root / "deploy" / "k3d").mkdir(parents=True)
            write_versions(root / "deploy" / "k3d")
            document = staging.plan(
                "apply",
                checkout=root,
                versions_file=root / "deploy" / "k3d" / "versions.env",
            )
            kubeconfig = Path(str(document["kubeconfig"]))
            kubeconfig.parent.mkdir(parents=True, exist_ok=True)
            kubeconfig.write_text("staging-kubeconfig\n", encoding="utf-8")
            calls: list[list[str]] = []

            def run(argv):
                calls.append(list(argv))
                return SimpleNamespace(returncode=0, stdout="", stderr="")

            with patch("staging_cluster.require_tool_versions", return_value={"kubectl": "kubectl"}):
                with patch("staging_cluster.persistence_state") as persistence:
                    persistence.return_value = SimpleNamespace(established=False, pvc=False)
                    with patch("staging_cluster.ensure_namespace_cas"):
                        with patch("staging_cluster.retire_postgres_deployment"):
                            with patch("staging_cluster._export_transport_ca"):
                                with patch(
                                    "staging_cluster.inspect_namespaced",
                                    return_value=False,
                                ):
                                    staging_cluster.run_plan(
                                        document, environ={}, run=run
                                    )
            joined = [" ".join(call) for call in calls]
            self.assertTrue(any(f"apply -k {overlay}" in item for item in joined))
            self.assertFalse(any("deploy/.k3d/staging/cluster" in item for item in joined))
            self.assertTrue(
                any("delete configmap sharewise-origin" in item for item in joined)
            )

    def test_apply_refuses_an_established_cluster_without_postgres_data(self) -> None:
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp) / "checkout"
            overlay = root / "deploy" / "cluster" / "overlays" / "staging"
            overlay.mkdir(parents=True)
            (overlay / "kustomization.yaml").write_text("kind: Kustomization\n", encoding="utf-8")
            (root / "deploy" / "cluster" / "base").mkdir(parents=True)
            (root / "deploy" / "cluster" / "base" / "namespace.yaml").write_text(
                "kind: Namespace\n", encoding="utf-8"
            )
            (root / "deploy" / "k3d").mkdir(parents=True)
            write_versions(root / "deploy" / "k3d")
            document = staging.plan(
                "apply",
                checkout=root,
                versions_file=root / "deploy" / "k3d" / "versions.env",
            )
            kubeconfig = Path(str(document["kubeconfig"]))
            kubeconfig.parent.mkdir(parents=True, exist_ok=True)
            kubeconfig.write_text("staging-kubeconfig\n", encoding="utf-8")

            def run(argv):
                return SimpleNamespace(returncode=0, stdout="", stderr="")

            with patch("staging_cluster.require_tool_versions", return_value={"kubectl": "kubectl"}):
                with patch("staging_cluster.persistence_state") as persistence:
                    persistence.return_value = SimpleNamespace(established=True, pvc=False)
                    with self.assertRaises(staging_cluster.ClusterError) as raised:
                        staging_cluster.run_plan(document, environ={}, run=run)
            self.assertIn("postgres-data", str(raised.exception))
            self.assertIn("staging-k3d.sh destroy --yes", str(raised.exception))

    def test_encrypt_uses_the_local_age_key_without_sops_yaml_recipients(self) -> None:
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp) / "checkout"
            secrets = root / "deploy" / "cluster" / "overlays" / "staging" / "secrets.enc.yaml"
            secrets.parent.mkdir(parents=True)
            secrets.write_text("apiVersion: v1\nkind: Secret\n", encoding="utf-8")
            key = root / "deploy" / ".k3d" / "sops-age-staging.key"
            key.parent.mkdir(parents=True)
            key.write_text("AGE-SECRET-KEY-1TEST\n", encoding="utf-8")
            (root / "deploy" / "k3d").mkdir(parents=True)
            write_versions(root / "deploy" / "k3d")
            document = staging.plan(
                "encrypt",
                checkout=root,
                versions_file=root / "deploy" / "k3d" / "versions.env",
            )
            calls: list[list[str]] = []

            def run(argv):
                calls.append(list(argv))
                if "age-keygen" in argv[0] or argv[0] == "age-keygen":
                    return SimpleNamespace(returncode=0, stdout="age1localrecipient\n", stderr="")
                return SimpleNamespace(returncode=0, stdout="", stderr="")

            with patch("staging_cluster.require_tool_versions", return_value={"kubectl": "kubectl"}):
                with patch("staging_cluster._require_binary", side_effect=lambda name: name):
                    staging_cluster.run_plan(document, environ={}, run=run)
            joined = [" ".join(call) for call in calls]
            self.assertTrue(any("age-keygen -y" in item for item in joined))
            self.assertTrue(any("--config" in item and "--age age1localrecipient" in item for item in joined))
            self.assertTrue(any("--encrypted-regex ^(data|stringData)$" in item for item in joined))
            self.assertTrue(any(f"-e -i {secrets}" in item for item in joined))
            self.assertFalse(any(".sops.yaml" in item for item in joined))

    def test_encrypt_refuses_a_post_quantum_age_recipient(self) -> None:
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp) / "checkout"
            secrets = root / "deploy" / "cluster" / "overlays" / "staging" / "secrets.enc.yaml"
            secrets.parent.mkdir(parents=True)
            secrets.write_text("apiVersion: v1\nkind: Secret\n", encoding="utf-8")
            key = root / "deploy" / ".k3d" / "sops-age-staging.key"
            key.parent.mkdir(parents=True)
            key.write_text("AGE-SECRET-KEY-1TEST\n", encoding="utf-8")
            (root / "deploy" / "k3d").mkdir(parents=True)
            write_versions(root / "deploy" / "k3d")
            document = staging.plan(
                "encrypt",
                checkout=root,
                versions_file=root / "deploy" / "k3d" / "versions.env",
            )

            def run(argv):
                if argv[:1] == ["age-keygen"] or (argv and argv[0].endswith("age-keygen")):
                    return SimpleNamespace(
                        returncode=0,
                        stdout="age1pq1notclassic\n",
                        stderr="",
                    )
                return SimpleNamespace(returncode=0, stdout="", stderr="")

            with patch("staging_cluster._require_binary", side_effect=lambda name: name):
                with self.assertRaises(staging_cluster.ClusterError) as raised:
                    staging_cluster.run_plan(document, environ={}, run=run)
            self.assertIn("age-keygen -pq=false", str(raised.exception))

    def test_secrets_applies_decrypted_yaml_server_side(self) -> None:
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp) / "checkout"
            secrets = root / "deploy" / "cluster" / "overlays" / "staging" / "secrets.enc.yaml"
            secrets.parent.mkdir(parents=True)
            secrets.write_text("sops:\n  version: 3.13.3\n", encoding="utf-8")
            key = root / "deploy" / ".k3d" / "sops-age-staging.key"
            key.parent.mkdir(parents=True)
            key.write_text("AGE-SECRET-KEY-1TEST\n", encoding="utf-8")
            (root / "deploy" / "k3d").mkdir(parents=True)
            write_versions(root / "deploy" / "k3d")
            document = staging.plan(
                "secrets",
                checkout=root,
                versions_file=root / "deploy" / "k3d" / "versions.env",
            )
            Path(str(document["kubeconfig"])).parent.mkdir(parents=True, exist_ok=True)
            Path(str(document["kubeconfig"])).write_text("staging-kubeconfig\n", encoding="utf-8")
            Path(str(document["state_dir"])).mkdir(parents=True, exist_ok=True)
            calls: list[list[str]] = []

            def run(argv):
                calls.append(list(argv))
                if argv[:1] == ["sops"] or (argv and argv[0].endswith("sops")):
                    return SimpleNamespace(
                        returncode=0,
                        stdout="apiVersion: v1\nkind: Secret\nmetadata:\n  name: gitlab-registry\n",
                        stderr="",
                    )
                return SimpleNamespace(returncode=0, stdout="", stderr="")

            with patch("staging_cluster.require_tool_versions", return_value={"kubectl": "kubectl"}):
                with patch("staging_cluster._require_binary", side_effect=lambda name: name):
                    staging_cluster.run_plan(document, environ={}, run=run)
            joined = [" ".join(call) for call in calls]
            self.assertTrue(any(f"sops -d {secrets}" in item for item in joined))
            self.assertTrue(any("apply --server-side -f" in item for item in joined))

    def test_connector_applies_the_cloudflared_overlay(self) -> None:
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp) / "checkout"
            overlay = root / "deploy" / "cluster" / "overlays" / "cloudflared"
            overlay.mkdir(parents=True)
            (overlay / "kustomization.yaml").write_text("kind: Kustomization\n", encoding="utf-8")
            (root / "deploy" / "k3d").mkdir(parents=True)
            write_versions(root / "deploy" / "k3d")
            document = staging.plan(
                "connector",
                checkout=root,
                versions_file=root / "deploy" / "k3d" / "versions.env",
            )
            Path(str(document["kubeconfig"])).parent.mkdir(parents=True, exist_ok=True)
            Path(str(document["kubeconfig"])).write_text("staging-kubeconfig\n", encoding="utf-8")
            calls: list[list[str]] = []

            def run(argv):
                calls.append(list(argv))
                return SimpleNamespace(returncode=0, stdout="", stderr="")

            with patch("staging_cluster.require_tool_versions", return_value={"kubectl": "kubectl"}):
                staging_cluster.run_plan(document, environ={}, run=run)
            joined = [" ".join(call) for call in calls]
            self.assertTrue(any(f"apply -k {overlay}" in item for item in joined))

    def test_restart_keeps_postgres_data(self) -> None:
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp) / "checkout"
            (root / "deploy" / "k3d").mkdir(parents=True)
            write_versions(root / "deploy" / "k3d")
            document = staging.plan(
                "restart",
                checkout=root,
                versions_file=root / "deploy" / "k3d" / "versions.env",
            )
            Path(str(document["kubeconfig"])).parent.mkdir(parents=True, exist_ok=True)
            Path(str(document["kubeconfig"])).write_text("staging-kubeconfig\n", encoding="utf-8")
            calls: list[list[str]] = []

            def run(argv):
                calls.append(list(argv))
                return SimpleNamespace(returncode=0, stdout="", stderr="")

            with patch("staging_cluster.require_tool_versions", return_value={"kubectl": "kubectl"}):
                with patch("staging_cluster.inspect_namespaced", return_value=False):
                    staging_cluster.run_plan(document, environ={}, run=run)
            joined = [" ".join(call) for call in calls]
            self.assertTrue(any("rollout restart deployment/backend" in item for item in joined))
            self.assertTrue(any("rollout restart statefulset/postgres" in item for item in joined))
            self.assertFalse(any("cluster delete" in item for item in joined))


if __name__ == "__main__":
    unittest.main()

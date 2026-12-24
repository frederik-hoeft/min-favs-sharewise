"""Daemon-free isolated staging k3d launcher (P91CP-T02)."""

from __future__ import annotations

import base64
import json
from pathlib import Path
import sys
import tempfile
from types import SimpleNamespace
from unittest.mock import patch
import unittest

ROOT = Path(__file__).resolve().parents[2]
sys.path.insert(0, str(ROOT / "deploy" / "k3d"))
import appstate  # noqa: E402
import launch  # noqa: E402
import staging  # noqa: E402
import staging_cluster  # noqa: E402

CLUSTER_MODULE = ROOT / "deploy" / "k3d" / "staging_cluster.py"


BACKEND_REF = (
    "docker.gitlab.gwdg.de/min-favs/sharewise/backend@"
    "sha256:de5eef91201a705d1de4ee10ca2f7c64c968bf1f31a5cf62fa89c1c10b384311"
)
FRONTEND_REF = (
    "docker.gitlab.gwdg.de/min-favs/sharewise/frontend@"
    "sha256:c1a1f6fa61d51d99df48cd6d0b5ee9144964ce0d9ccb09dcee6201e57af028b8"
)
COMMIT = "580972845b2e66fde8c9da0781f820756a7abd05"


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


def write_release(path: Path) -> Path:
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_text(
        json.dumps(
            {
                "version": "0.1.1023-p91c-prod2",
                "commit": COMMIT,
                "pipeline_id": "2834041",
                "pipeline_iid": "1023",
                "images": {
                    "backend": {"ref": BACKEND_REF, "target": "production"},
                    "frontend": {"ref": FRONTEND_REF, "target": "static"},
                },
            }
        ),
        encoding="utf-8",
    )
    return path


def write_tokens(
    path: Path,
    *,
    tunnel: str = "299f50ee-659b-4a86-ae6f-e7864ee30184",
    connector: str | None = None,
    user: str = "gitlab+deploy-token-1502",
    password: str = "gldt-test-password",
) -> Path:
    path.parent.mkdir(parents=True, exist_ok=True)
    body = "# cloudflare tunnel\n" f"{tunnel}\n"
    if connector:
        body += connector + "\n"
    body += "# gitlab registry pull\n" f"{user}\n" f"{password}\n"
    path.write_text(body, encoding="utf-8")
    path.chmod(0o644)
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


class StagingTokenTests(unittest.TestCase):
    def test_gitlab_credentials_are_read_and_uuid_is_not_a_connector_token(self) -> None:
        with tempfile.TemporaryDirectory() as temp:
            path = write_tokens(Path(temp) / "staging.tokens")
            tokens = staging.parse_tokens(path)
            self.assertEqual(tokens.registry_user, "gitlab+deploy-token-1502")
            self.assertEqual(tokens.registry_password, "gldt-test-password")
            self.assertEqual(tokens.tunnel_id, "299f50ee-659b-4a86-ae6f-e7864ee30184")
            self.assertIsNone(tokens.connector_token)
            self.assertEqual(path.stat().st_mode & 0o777, 0o600)

    def test_compact_token_is_classified_as_a_connector_token(self) -> None:
        with tempfile.TemporaryDirectory() as temp:
            payload = {
                "a": "accounttagaccounttagaccounttag12",
                "t": "299f50ee-659b-4a86-ae6f-e7864ee30184",
                "s": "dGVzdC1zZWNyZXQtdmFsdWUtZm9yLXRva2Vu",
            }
            compact = base64.urlsafe_b64encode(json.dumps(payload).encode("ascii")).decode("ascii").rstrip("=")
            path = write_tokens(Path(temp) / "staging.tokens", tunnel=compact)
            tokens = staging.parse_tokens(path)
            self.assertEqual(tokens.connector_token, compact)
            self.assertEqual(tokens.tunnel_id, payload["t"])
            creds = staging.connector_credentials(compact)
            self.assertEqual(creds["AccountTag"], payload["a"])
            self.assertEqual(creds["TunnelSecret"], payload["s"])

    def test_uuid_and_compact_token_may_share_the_tunnel_section(self) -> None:
        with tempfile.TemporaryDirectory() as temp:
            payload = {
                "a": "accounttagaccounttagaccounttag12",
                "t": "299f50ee-659b-4a86-ae6f-e7864ee30184",
                "s": "dGVzdC1zZWNyZXQtdmFsdWUtZm9yLXRva2Vu",
            }
            compact = base64.urlsafe_b64encode(json.dumps(payload).encode("ascii")).decode("ascii").rstrip("=")
            path = write_tokens(Path(temp) / "staging.tokens", connector=compact)
            tokens = staging.parse_tokens(path)
            self.assertEqual(tokens.tunnel_id, payload["t"])
            self.assertEqual(tokens.connector_token, compact)


class StagingReleaseTests(unittest.TestCase):
    def test_release_requires_production_and_static_digest_refs(self) -> None:
        with tempfile.TemporaryDirectory() as temp:
            path = write_release(Path(temp) / "release.json")
            document = staging.load_release(path)
            self.assertEqual(document["images"]["backend"]["target"], "production")
            self.assertEqual(document["images"]["frontend"]["target"], "static")
            self.assertTrue(str(document["images"]["backend"]["ref"]).endswith(
                "sha256:de5eef91201a705d1de4ee10ca2f7c64c968bf1f31a5cf62fa89c1c10b384311"
            ))

    def test_runtime_frontend_and_placeholder_refs_are_refused(self) -> None:
        with tempfile.TemporaryDirectory() as temp:
            path = Path(temp) / "release.json"
            write_release(path)
            data = json.loads(path.read_text(encoding="utf-8"))
            data["images"]["frontend"]["target"] = "runtime"
            path.write_text(json.dumps(data), encoding="utf-8")
            with self.assertRaises(staging.LaunchError):
                staging.load_release(path)
            data["images"]["frontend"]["target"] = "static"
            data["images"]["backend"]["ref"] = (
                "registry.example.invalid/sharewise-backend@"
                "sha256:bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb"
            )
            path.write_text(json.dumps(data), encoding="utf-8")
            with self.assertRaises(staging.LaunchError):
                staging.load_release(path)

    def test_incomplete_descriptor_is_refused(self) -> None:
        with tempfile.TemporaryDirectory() as temp:
            path = Path(temp) / "release.json"
            path.write_text(
                json.dumps(
                    {
                        "version": "0.1.1023-p91c-prod2",
                        "commit": COMMIT,
                        "images": {
                            "backend": {"ref": BACKEND_REF, "target": "production"},
                            "frontend": {"ref": FRONTEND_REF, "target": "static"},
                        },
                    }
                ),
                encoding="utf-8",
            )
            with self.assertRaises(staging.LaunchError) as raised:
                staging.load_release(path)
            self.assertIn("unexpected fields", str(raised.exception))


class StagingOverlayRewriteTests(unittest.TestCase):
    def test_rewritten_overlay_replaces_placeholders_and_keeps_the_tracked_file(self) -> None:
        tracked = ROOT / "deploy/cluster/overlays/staging/kustomization.yaml"
        original = tracked.read_text(encoding="utf-8")
        self.assertIn("registry.example.invalid/sharewise-backend", original)
        with tempfile.TemporaryDirectory() as temp:
            overlay = Path(temp) / "kustomization.yaml"
            overlay.write_text(original, encoding="utf-8")
            staging.rewrite_staging_images(overlay, BACKEND_REF, FRONTEND_REF)
            rewritten = overlay.read_text(encoding="utf-8")
            self.assertIn(
                "newName: docker.gitlab.gwdg.de/min-favs/sharewise/backend",
                rewritten,
            )
            self.assertIn(
                "digest: sha256:de5eef91201a705d1de4ee10ca2f7c64c968bf1f31a5cf62fa89c1c10b384311",
                rewritten,
            )
            self.assertIn(
                "digest: sha256:c1a1f6fa61d51d99df48cd6d0b5ee9144964ce0d9ccb09dcee6201e57af028b8",
                rewritten,
            )
            self.assertNotIn("registry.example.invalid", rewritten)
        self.assertEqual(tracked.read_text(encoding="utf-8"), original)


class StagingPlanTests(unittest.TestCase):
    def test_up_plan_is_isolated_from_the_developer_cluster(self) -> None:
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp) / "checkout"
            (root / "deploy" / "k3d").mkdir(parents=True)
            (root / "deploy" / "cluster" / "overlays" / "staging").mkdir(parents=True)
            write_versions(root / "deploy" / "k3d")
            release = write_release(root / "deploy" / ".k3d" / "staging" / "release.json")
            document = staging.plan(
                "up",
                checkout=root,
                versions_file=root / "deploy" / "k3d" / "versions.env",
                release_file=release,
            )
            self.assertEqual(document["cluster"], "sharewise-staging-k3d")
            self.assertEqual(document["api_url"], "https://host.docker.internal:16444")
            self.assertEqual(document["staging_iam_issuer"], "https://localhost:28447")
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
            self.assertFalse(document["tunnel"])
            self.assertEqual(document["images"]["backend"]["ref"], BACKEND_REF)
            self.assertEqual(document["reset_command"], "staging-k3d.sh destroy --yes")
            self.assertNotIn("registry_password", document)
            self.assertNotIn("connector_token", document)

    def test_tunnel_plan_requires_a_digest_pinned_cloudflared_image(self) -> None:
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp) / "checkout"
            (root / "deploy" / "k3d").mkdir(parents=True)
            write_versions(root / "deploy" / "k3d")
            release = write_release(root / "deploy" / ".k3d" / "staging" / "release.json")
            document = staging.plan(
                "up",
                checkout=root,
                tunnel=True,
                versions_file=root / "deploy" / "k3d" / "versions.env",
                release_file=release,
            )
            self.assertTrue(document["tunnel"])
            self.assertIn("@sha256:", str(document["cloudflared_image"]))
            self.assertEqual(
                staging.resolve_command("up", confirm=False, tunnel=True),
                "up",
            )
            with self.assertRaises(staging.LaunchError):
                staging.resolve_command("status", confirm=False, tunnel=True)

    def test_destroy_requires_yes(self) -> None:
        with self.assertRaises(staging.LaunchError):
            staging.resolve_command("destroy", confirm=False, tunnel=False)
        self.assertEqual(
            staging.resolve_command("destroy", confirm=True, tunnel=False),
            "destroy",
        )


class StagingConfigTests(unittest.TestCase):
    def test_generated_config_has_no_registry_or_developer_ports(self) -> None:
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp) / "checkout"
            (root / "deploy" / "k3d").mkdir(parents=True)
            write_versions(root / "deploy" / "k3d")
            release = write_release(root / "deploy" / ".k3d" / "staging" / "release.json")
            document = staging.plan(
                "up",
                checkout=root,
                versions_file=root / "deploy" / "k3d" / "versions.env",
                release_file=release,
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
    def test_staging_apply_does_not_install_generate_assets_tls(self) -> None:
        source = CLUSTER_MODULE.read_text(encoding="utf-8")
        self.assertNotIn("_apply_tls_secret", source)
        self.assertIn("wait_reissued_leaves", source)
        self.assertIn("STAGING_LEAF_CERTIFICATES", source)
        self.assertIn("ensure_database_secrets", source)
        self.assertIn("gitlab-registry", source)
        self.assertIn("developer_kubeconfig", source)
        self.assertNotIn("sharewise-local-registry", source)
        self.assertIn("ensure_pinned_postgres", source)
        self.assertNotIn("postgres-import.tar", source)
        self.assertIn("ensure_loopback_load_balancer_ports", source)
        self.assertIn("_retire_optional_cloudflared", source)
        up_fn = source.split("def _up(", 1)[1].split("\ndef ", 1)[0]
        self.assertLess(up_fn.find("_pull_release_images"), up_fn.find("_bring_up_cluster"))
        self.assertIn("tokens.connector_token", up_fn)
        self.assertIn("_apply_cloudflared", up_fn)

    def test_optional_cloudflared_is_not_part_of_the_localhost_overlay(self) -> None:
        overlay = (ROOT / "deploy/cluster/overlays/staging/kustomization.yaml").read_text(
            encoding="utf-8"
        )
        pull = (ROOT / "deploy/cluster/overlays/staging/pull-secret.yaml").read_text(
            encoding="utf-8"
        )
        self.assertNotIn("cloudflared", overlay)
        self.assertTrue((ROOT / "deploy/k3d/cloudflared.yaml").is_file())
        manifest = (ROOT / "deploy/k3d/cloudflared.yaml").read_text(encoding="utf-8")
        self.assertIn("/etc/cloudflared/config.yml", manifest)
        self.assertIn("secretName: cloudflared-credentials", manifest)
        self.assertIn("name: transport-ca", manifest)
        self.assertIn("mountPath: /tmp", manifest)
        self.assertNotIn("noTLSVerify: true", manifest)
        self.assertNotIn("TUNNEL_TOKEN", manifest)
        runner = CLUSTER_MODULE.read_text(encoding="utf-8")
        self.assertIn("originServerName: {STAGING_TUNNEL_HOST}", runner)
        self.assertIn("caPool: /run/origin-ca/ca.pem", runner)
        self.assertIn("https://traefik.kube-system.svc.cluster.local:443", runner)
        self.assertIn("hostname: {STAGING_TUNNEL_HOST}", runner)
        tunnel_overlay = (
            ROOT / "deploy/cluster/overlays/staging-tunnel/kustomization.yaml"
        ).read_text(encoding="utf-8")
        tunnel_ingress = (
            ROOT / "deploy/cluster/overlays/staging-tunnel/ingress.yaml"
        ).read_text(encoding="utf-8")
        self.assertIn("https://sharewise-staging.hoeft.foo", tunnel_overlay)
        self.assertIn("Host(`sharewise-staging.hoeft.foo`)", tunnel_ingress)
        self.assertIn('X-Forwarded-Port: "443"', tunnel_ingress)
        self.assertNotIn("localhost:28447", tunnel_overlay)
        self.assertNotIn("Host(`localhost`)", tunnel_ingress)
        self.assertIn("pull-secret.yaml", overlay)
        self.assertIn("name: gitlab-registry", pull)
        self.assertNotIn("dockerconfigjson", pull)
        self.assertNotIn("TUNNEL_TOKEN:", overlay)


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

    def test_partial_state_names_the_staging_destroy_command(self) -> None:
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
                if "get" in argv:
                    kind = argv[argv.index("get") + 1]
                    name = argv[argv.index("get") + 2]
                    if (kind, name) in {
                        ("configmap", "sharewise-ready"),
                        ("secret", "sharewise-db-postgres"),
                    }:
                        return SimpleNamespace(returncode=0, stdout=name, stderr="")
                    return SimpleNamespace(
                        returncode=1, stdout="", stderr=f'{kind} "{name}" not found',
                    )
                return SimpleNamespace(returncode=0, stdout="", stderr="")

            with self.assertRaises(appstate.ClusterError) as raised:
                appstate.ensure_database_secrets(
                    document, {"kubectl": "kubectl"}, run, "sharewise", Path(temp),
                )
            message = str(raised.exception)
            self.assertIn("staging-k3d.sh destroy --yes", message)
            self.assertNotRegex(message, r"(?<!staging-)k3d\.sh destroy")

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
            docker_config = Path(str(document["state_dir"])) / "docker-config"
            docker_config.mkdir(parents=True, exist_ok=True)
            (docker_config / "config.json").write_text("{}\n", encoding="utf-8")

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
            self.assertFalse(docker_config.exists())

    def test_release_pull_removes_the_temporary_docker_config(self) -> None:
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp) / "checkout"
            (root / "deploy" / "k3d").mkdir(parents=True)
            write_versions(root / "deploy" / "k3d")
            release = write_release(root / "deploy" / ".k3d" / "staging" / "release.json")
            document = staging.plan(
                "up",
                checkout=root,
                versions_file=root / "deploy" / "k3d" / "versions.env",
                release_file=release,
            )
            config_dir = Path(str(document["state_dir"])) / "docker-config"

            def run(argv):
                if argv[:1] == ["docker"] or (argv and str(argv[0]).endswith("docker")):
                    if "login" in argv:
                        config_dir.mkdir(parents=True, exist_ok=True)
                        (config_dir / "config.json").write_text("{}\n", encoding="utf-8")
                    return SimpleNamespace(returncode=0, stdout="", stderr="")
                return SimpleNamespace(returncode=0, stdout="", stderr="")

            staging_cluster._pull_release_images(
                document, {"docker": "docker"}, run, "gitlab+deploy-token-1502", "secret",
            )
            self.assertFalse(config_dir.exists())

    def test_headerless_token_file_is_refused(self) -> None:
        with tempfile.TemporaryDirectory() as temp:
            path = Path(temp) / "staging.tokens"
            path.write_text("gitlab+deploy-token-1502\ngldt-test-password\n", encoding="utf-8")
            with self.assertRaises(staging.LaunchError) as raised:
                staging.parse_tokens(path)
            self.assertIn("known section", str(raised.exception))


class StagingCommandTests(unittest.TestCase):
    def test_status_plan_does_not_require_a_release(self) -> None:
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp) / "checkout"
            (root / "deploy" / "k3d").mkdir(parents=True)
            write_versions(root / "deploy" / "k3d")
            document = staging.plan(
                "status",
                checkout=root,
                versions_file=root / "deploy" / "k3d" / "versions.env",
            )
            self.assertEqual(document["images"], {})
            self.assertEqual(document["cluster"], "sharewise-staging-k3d")


if __name__ == "__main__":
    unittest.main()

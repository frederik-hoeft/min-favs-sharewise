"""Daemon-free isolated staging k3d launcher (P91CP-T02)."""

from __future__ import annotations

from pathlib import Path
import io
import json
import shutil
import sys
import tempfile
from types import SimpleNamespace
from unittest.mock import patch
import unittest

ROOT = Path(__file__).resolve().parents[2]
sys.path.insert(0, str(ROOT / "deploy" / "k3d"))
import flux  # noqa: E402
import infra  # noqa: E402
import launch  # noqa: E402
import runtime  # noqa: E402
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
        "1984c699f48667554b8249e4f4953bf3d217ec20a9f6974a3770fb79712087e4\n"
        "FLUX_VERSION=v2.10.2\n"
        "FLUX_INSTALL_URL=https://github.com/fluxcd/flux2/releases/download/v2.10.2/install.yaml\n"
        "FLUX_INSTALL_SHA256=428a968ef6b2bcb3c2b9b99ec03add8cf2384374c2df3fedb2e8c32e3c8fc374\n",
        encoding="utf-8",
    )
    return path


def write_infra(root: Path) -> Path:
    infra_root = (root / "deploy" / ".infra" / "infrastructure").resolve()
    base = infra_root / "cluster" / "base"
    base.mkdir(parents=True, exist_ok=True)
    (base / "kustomization.yaml").write_text("kind: Kustomization\n", encoding="utf-8")
    namespace = infra_root / "cluster" / "namespace"
    namespace.mkdir(parents=True, exist_ok=True)
    (namespace / "kustomization.yaml").write_text(
        "apiVersion: kustomize.config.k8s.io/v1beta1\n"
        "kind: Kustomization\n"
        "resources:\n"
        "  - namespace.yaml\n",
        encoding="utf-8",
    )
    (namespace / "namespace.yaml").write_text("kind: Namespace\n", encoding="utf-8")
    for name in ("staging", "cloudflared", "local"):
        overlay = infra_root / "cluster" / "overlays" / name
        overlay.mkdir(parents=True, exist_ok=True)
        (overlay / "kustomization.yaml").write_text("kind: Kustomization\n", encoding="utf-8")
    staging_secrets = infra_root / "cluster" / "overlays" / "staging" / "secrets"
    staging_secrets.mkdir(parents=True, exist_ok=True)
    (staging_secrets / "kustomization.yaml").write_text(
        "kind: Kustomization\n", encoding="utf-8"
    )
    flux = infra_root / "cluster" / "flux" / "staging"
    flux.mkdir(parents=True, exist_ok=True)
    (flux / "kustomization.yaml").write_text("kind: Kustomization\n", encoding="utf-8")
    bootstrap = infra_root / "cluster" / "bootstrap"
    bootstrap.mkdir(parents=True, exist_ok=True)
    (bootstrap / "postgres-data.yaml").write_text(
        "kind: PersistentVolumeClaim\nmetadata:\n  name: postgres-data\n",
        encoding="utf-8",
    )
    metrics = infra_root / "cluster" / "components" / "traefik-metrics"
    metrics.mkdir(parents=True, exist_ok=True)
    (metrics / "values.yaml").write_text(
        "metrics:\n"
        "  prometheus:\n"
        "    enabled: true\n"
        "ports:\n"
        "  metrics:\n"
        "    port: 9100\n"
        "    expose:\n"
        "      default: false\n"
        "    protocol: TCP\n",
        encoding="utf-8",
    )
    return infra_root


def plan_staging(command: str, root: Path, **kwargs: object) -> dict[str, object]:
    checkout = write_infra(root)
    return staging.plan(
        command,
        checkout=root,
        environ={infra.INFRA_ENV: str(checkout)},
        **kwargs,
    )


def run_environ(root: Path) -> dict[str, str]:
    return {infra.INFRA_ENV: str(write_infra(root))}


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
            write_versions(root / "deploy" / "k3d")
            write_infra(root)
            document = plan_staging(
                "up",
                root,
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
            infra_root = write_infra(root)
            self.assertEqual(
                document["overlay"],
                str(infra_root / "cluster" / "overlays" / "staging"),
            )
            self.assertEqual(document["reset_command"], "staging-k3d.sh destroy --yes")
            self.assertEqual(
                document["secrets"],
                str(infra_root / "cluster" / "overlays" / "staging" / "secrets" / "secrets.enc.yaml"),
            )
            self.assertEqual(
                document["connector_overlay"],
                str(infra_root / "cluster" / "overlays" / "cloudflared"),
            )
            self.assertEqual(
                document["flux_overlay"],
                str(infra_root / "cluster" / "flux" / "staging"),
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
        for command in (
            "apply",
            "encrypt",
            "secrets",
            "connector",
            "restart",
            "flux",
            "bootstrap",
        ):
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
            write_infra(root)
            document = plan_staging(
                "up",
                root,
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
            self.assertNotIn("18183", text)
            self.assertNotIn("registries:", text)
            self.assertNotIn("dev.sharewise.local", text)
            self.assertIn("updateDefaultKubeconfig: false", text)


class StagingIsolationSourceTests(unittest.TestCase):
    def test_application_tree_does_not_keep_cluster_manifests(self) -> None:
        self.assertFalse((ROOT / "deploy" / "cluster").exists())
        self.assertFalse((ROOT / "deploy" / "k3d" / "cloudflared.yaml").exists())
        runtime = (ROOT / "deploy" / "k3d" / "runtime.py").read_text(encoding="utf-8")
        self.assertIn("--cascade=foreground", runtime)
        self.assertIn("--wait=true", runtime)

    def test_cloudflared_image_is_digest_pinned_in_versions(self) -> None:
        versions = launch.load_versions(ROOT / "deploy" / "k3d" / "versions.env")
        self.assertRegex(
            versions["CLOUDFLARED_IMAGE"],
            r"^docker\.io/cloudflare/cloudflared:[^@]+@sha256:[0-9a-f]{64}$",
        )

    def test_readme_documents_sops_and_origin_ca(self) -> None:
        readme = (ROOT / "deploy" / "README.md").read_text(encoding="utf-8")
        self.assertIn("staging-k3d.sh encrypt", readme)
        self.assertIn(
            'sops "$SHAREWISE_INFRA_CHECKOUT/cluster/overlays/staging/secrets/secrets.enc.yaml"',
            readme,
        )
        self.assertIn('SOPS_AGE_KEY_FILE="$PWD/deploy/.k3d/sops-age-staging.key"', readme)
        self.assertNotIn("export SOPS_AGE_KEY_FILE=", readme)
        self.assertIn("Never copy `secrets.example.yaml` over a file that already exists", readme)
        self.assertIn('git -C "$SHAREWISE_INFRA_CHECKOUT"', readme)
        self.assertIn("docs/gitops-bootstrap.md", readme)
        self.assertIn("sops.sha256", readme)
        self.assertNotIn("test ! -e cluster/overlays/production/secrets.enc.yaml", readme)
        self.assertIn("staging-k3d.sh bootstrap", readme)
        self.assertIn("Certificate Authority Pool", readme)
        self.assertIn("/run/origin-ca/ca.pem", readme)
        self.assertIn("SHAREWISE_INFRA_CHECKOUT", readme)
        self.assertIn("/workspace/deploy/.infra/infrastructure", readme)
        self.assertIn("docs/development/browser-access.md", readme)
        self.assertIn("deploy/.k3d/staging/tls/ca.pem", readme)

    def test_browser_access_guide_covers_local_and_staging(self) -> None:
        guide = (ROOT / "docs" / "development" / "browser-access.md").read_text(
            encoding="utf-8"
        )
        self.assertIn("--host-resolver-rules=", guide)
        self.assertIn(
            "MAP sharewise-staging.hoeft.foo 127.0.0.1,MAP sharewise-staging-grafana.hoeft.foo 127.0.0.1",
            guide,
        )
        self.assertIn("127.0.0.1:28447", guide)
        self.assertIn("Trusted Root", guide)
        self.assertIn("--user-data-dir=", guide)
        self.assertIn("brave-browser", guide)
        self.assertIn("firefox -no-remote -profile", guide)
        self.assertIn("chrome://settings/certificates", guide)
        self.assertIn("deploy/.k3d/staging/tls/ca.pem", guide)
        self.assertIn("deploy/.k3d/assets/tls/fullchain.pem", guide)
        self.assertIn("TCP-LISTEN:443", guide)
        self.assertIn("netsh interface portproxy add v4tov4", guide)
        self.assertIn("excludedportrange", guide)
        self.assertIn("machine-wide", guide)
        self.assertIn("http://127.0.0.1:18183/", guide)
        self.assertIn("https://localhost:28443/", guide)
        self.assertIn("https://sharewise-staging-grafana.hoeft.foo/login", guide)
        self.assertIn("network.dns.ipv4OnlyDomains", guide)


class StagingRunnerGuardTests(unittest.TestCase):
    def test_status_reports_monitoring_independently_of_application(self) -> None:
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp) / "checkout"
            (root / "deploy" / "k3d").mkdir(parents=True)
            write_versions(root / "deploy" / "k3d")
            write_infra(root)
            document = plan_staging(
                "status",
                root,
                versions_file=root / "deploy" / "k3d" / "versions.env",
            )

            def run(argv: list[str]) -> SimpleNamespace:
                if "kustomization" in argv:
                    name = argv[argv.index("kustomization") + 1]
                    if name == "sharewise-staging":
                        return SimpleNamespace(
                            returncode=0, stdout="sha:app", stderr=""
                        )
                    return SimpleNamespace(returncode=1, stdout="", stderr="NotFound")
                if "gitrepository" in argv:
                    return SimpleNamespace(returncode=0, stdout="main", stderr="")
                if "port" in argv:
                    return SimpleNamespace(
                        returncode=0,
                        stdout="80/tcp -> 127.0.0.1:18182\n",
                        stderr="",
                    )
                if "namespace" in argv:
                    return SimpleNamespace(returncode=1, stdout="", stderr="NotFound")
                return SimpleNamespace(returncode=0, stdout="", stderr="")

            stdout = io.StringIO()
            with (
                patch(
                    "staging_cluster.describe_monitoring",
                    return_value="Monitoring    not installed\n",
                ),
                patch("staging_cluster._kubectl", return_value="Ready\n"),
                patch("sys.stdout", stdout),
            ):
                staging_cluster._status(
                    document,
                    {"docker": "docker", "k3d": "k3d", "kubectl": "kubectl"},
                    run,
                )
            text = stdout.getvalue()
            self.assertIn("sharewise-staging", text)
            self.assertIn("sharewise-prereqs", text)
            self.assertIn("sharewise-staging-secrets", text)
            self.assertIn("sharewise-grafana-edge", text)
            self.assertIn("sharewise-monitoring-policies", text)
            self.assertIn("sharewise-monitoring-stack", text)
            self.assertIn("sharewise-monitoring-config", text)
            self.assertIn("sharewise-traefik-metrics", text)
            self.assertIn("sharewise-grafana-annotations", text)
            self.assertIn("sharewise-postgres-monitor-role", text)
            self.assertIn("Monitoring    not installed", text)
            self.assertIn("sharewise: none", text)

    def test_wildcard_https_publish_is_refused(self) -> None:
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp) / "checkout"
            (root / "deploy" / "k3d").mkdir(parents=True)
            write_versions(root / "deploy" / "k3d")
            write_infra(root)
            document = plan_staging(
                "status",
                root,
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
            write_infra(root)
            document = plan_staging(
                "destroy",
                root,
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
                    staging_cluster.run_plan(document, environ=run_environ(root), run=run)
            self.assertTrue(developer.is_file())
            self.assertEqual(developer.read_text(encoding="utf-8"), "developer-kubeconfig\n")
            self.assertFalse(staging_kube.exists())
            self.assertFalse(leftover.exists())

    def test_apply_is_retired_in_favor_of_flux(self) -> None:
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp) / "checkout"
            (root / "deploy" / "k3d").mkdir(parents=True)
            write_versions(root / "deploy" / "k3d")
            write_infra(root)
            document = plan_staging(
                "apply",
                root,
                versions_file=root / "deploy" / "k3d" / "versions.env",
            )
            kubeconfig = Path(str(document["kubeconfig"]))
            kubeconfig.parent.mkdir(parents=True, exist_ok=True)
            kubeconfig.write_text("staging-kubeconfig\n", encoding="utf-8")

            def run(argv):
                return SimpleNamespace(returncode=0, stdout="", stderr="")

            with patch("staging_cluster.require_tool_versions", return_value={"kubectl": "kubectl"}):
                with self.assertRaises(staging_cluster.ClusterError) as raised:
                    staging_cluster.run_plan(document, environ=run_environ(root), run=run)
            self.assertIn("retired", str(raised.exception))
            self.assertIn("staging-k3d.sh bootstrap", str(raised.exception))

    def test_bootstrap_plan_points_at_the_flux_overlay(self) -> None:
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp) / "checkout"
            (root / "deploy" / "k3d").mkdir(parents=True)
            write_versions(root / "deploy" / "k3d")
            write_infra(root)
            document = plan_staging(
                "bootstrap",
                root,
                versions_file=root / "deploy" / "k3d" / "versions.env",
            )
        self.assertTrue(str(document["flux_overlay"]).endswith("cluster/flux/staging"))
        self.assertTrue(str(document["flux_git"]).endswith("deploy/.k3d/flux-git"))

    def test_encrypt_uses_the_local_age_key_without_sops_yaml_recipients(self) -> None:
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp) / "checkout"
            write_infra(root)
            secrets = (
                write_infra(root)
                / "cluster"
                / "overlays"
                / "staging"
                / "secrets"
                / "secrets.enc.yaml"
            )
            secrets.write_text("apiVersion: v1\nkind: Secret\n", encoding="utf-8")
            key = root / "deploy" / ".k3d" / "sops-age-staging.key"
            key.parent.mkdir(parents=True)
            key.write_text("AGE-SECRET-KEY-1TEST\n", encoding="utf-8")
            (root / "deploy" / "k3d").mkdir(parents=True)
            write_versions(root / "deploy" / "k3d")
            document = plan_staging(
                "encrypt",
                root,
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
                    staging_cluster.run_plan(document, environ=run_environ(root), run=run)
            joined = [" ".join(call) for call in calls]
            self.assertTrue(any("age-keygen -y" in item for item in joined))
            self.assertTrue(any("--config" in item and "--age age1localrecipient" in item for item in joined))
            self.assertTrue(any("--encrypted-regex ^(data|stringData)$" in item for item in joined))
            self.assertTrue(any(f"-e -i {secrets}" in item for item in joined))
            self.assertFalse(any(".sops.yaml" in item for item in joined))
            digest_file = (
                secrets.parent.parent / "postgres-monitor-role" / "sops.sha256"
            )
            self.assertTrue(digest_file.is_file())
            self.assertEqual(
                digest_file.read_text(encoding="utf-8").strip(),
                __import__("hashlib").sha256(secrets.read_bytes()).hexdigest(),
            )

    def test_encrypt_refuses_already_encrypted_ciphertext(self) -> None:
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp) / "checkout"
            write_infra(root)
            secrets = (
                write_infra(root)
                / "cluster"
                / "overlays"
                / "staging"
                / "secrets"
                / "secrets.enc.yaml"
            )
            secrets.write_text("apiVersion: v1\nsops:\n  age: []\n", encoding="utf-8")
            (root / "deploy" / "k3d").mkdir(parents=True)
            write_versions(root / "deploy" / "k3d")
            document = plan_staging(
                "encrypt",
                root,
                versions_file=root / "deploy" / "k3d" / "versions.env",
            )
            with self.assertRaises(runtime.ClusterError) as raised:
                staging_cluster.run_plan(document, environ=run_environ(root), run=lambda argv: None)
            self.assertIn("already encrypted", str(raised.exception))
            self.assertIn("sops ", str(raised.exception))
            self.assertNotIn("secrets.example.yaml before encrypt", str(raised.exception))

    def test_encrypt_refuses_a_post_quantum_age_recipient(self) -> None:
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp) / "checkout"
            write_infra(root)
            secrets = (
                write_infra(root)
                / "cluster"
                / "overlays"
                / "staging"
                / "secrets"
                / "secrets.enc.yaml"
            )
            secrets.write_text("apiVersion: v1\nkind: Secret\n", encoding="utf-8")
            key = root / "deploy" / ".k3d" / "sops-age-staging.key"
            key.parent.mkdir(parents=True)
            key.write_text("AGE-SECRET-KEY-1TEST\n", encoding="utf-8")
            (root / "deploy" / "k3d").mkdir(parents=True)
            write_versions(root / "deploy" / "k3d")
            document = plan_staging(
                "encrypt",
                root,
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
                    staging_cluster.run_plan(document, environ=run_environ(root), run=run)
            self.assertIn("age-keygen -pq=false", str(raised.exception))

    def test_secrets_connector_and_restart_are_retired(self) -> None:
        for command in ("secrets", "connector", "restart"):
            with self.subTest(command=command):
                with tempfile.TemporaryDirectory() as temp:
                    root = Path(temp) / "checkout"
                    (root / "deploy" / "k3d").mkdir(parents=True)
                    write_versions(root / "deploy" / "k3d")
                    write_infra(root)
                    document = plan_staging(
                        command,
                        root,
                        versions_file=root / "deploy" / "k3d" / "versions.env",
                    )
                    Path(str(document["kubeconfig"])).parent.mkdir(parents=True, exist_ok=True)
                    Path(str(document["kubeconfig"])).write_text("staging-kubeconfig\n")

                    def run(argv):
                        return SimpleNamespace(returncode=0, stdout="", stderr="")

                    with patch(
                        "staging_cluster.require_tool_versions",
                        return_value={"kubectl": "kubectl"},
                    ):
                        with self.assertRaises(staging_cluster.ClusterError) as raised:
                            staging_cluster.run_plan(document, environ=run_environ(root), run=run)
                    self.assertIn("retired", str(raised.exception))

    def test_bootstrap_refuses_an_established_cluster_without_postgres_data(self) -> None:
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp) / "checkout"
            (root / "deploy" / "k3d").mkdir(parents=True)
            write_versions(root / "deploy" / "k3d")
            write_infra(root)
            document = plan_staging(
                "bootstrap",
                root,
                versions_file=root / "deploy" / "k3d" / "versions.env",
            )
            kubeconfig = Path(str(document["kubeconfig"]))
            kubeconfig.parent.mkdir(parents=True, exist_ok=True)
            kubeconfig.write_text("staging-kubeconfig\n", encoding="utf-8")

            def run(argv):
                return SimpleNamespace(returncode=0, stdout="", stderr="")

            with patch("staging_cluster.require_tool_versions", return_value={"kubectl": "kubectl"}):
                with patch("staging_cluster.persistence_state") as persistence:
                    persistence.return_value = SimpleNamespace(
                        established=True,
                        pvc=False,
                        keys=True,
                        ready=False,
                        postgres_secret=False,
                        backend_secret=False,
                    )
                    with self.assertRaises(staging_cluster.ClusterError) as raised:
                        staging_cluster.run_plan(document, environ=run_environ(root), run=run)
            self.assertIn("postgres-data", str(raised.exception))
            self.assertIn("staging-k3d.sh destroy --yes", str(raised.exception))

    def test_up_does_not_admit_application_state(self) -> None:
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp) / "checkout"
            (root / "deploy" / "k3d").mkdir(parents=True)
            write_versions(root / "deploy" / "k3d")
            write_infra(root)
            document = plan_staging(
                "up",
                root,
                versions_file=root / "deploy" / "k3d" / "versions.env",
            )
            kubeconfig = Path(str(document["kubeconfig"]))
            kubeconfig.parent.mkdir(parents=True, exist_ok=True)
            kubeconfig.write_text("staging-kubeconfig\n", encoding="utf-8")
            calls: list[list[str]] = []

            def run(argv):
                calls.append(list(argv))
                return SimpleNamespace(returncode=0, stdout="", stderr="")

            with patch("staging_cluster.require_docker_socket"):
                with patch(
                    "staging_cluster.require_tool_versions",
                    return_value={"docker": "docker", "k3d": "k3d", "kubectl": "kubectl"},
                ):
                    with patch("staging_cluster._bring_up_cluster"):
                        with patch("staging_cluster._write_kubeconfig"):
                            with patch("staging_cluster.ensure_loopback_load_balancer_ports"):
                                with patch("staging_cluster.ensure_cert_manager"):
                                    with patch("staging_cluster.ensure_flux"):
                                        with patch("staging_cluster.ensure_namespace_cas") as cas:
                                            with patch("staging_cluster.persistence_state") as persistence:
                                                staging_cluster.run_plan(
                                                    document, environ=run_environ(root), run=run,
                                                )
            persistence.assert_not_called()
            cas.assert_not_called()
            joined = [" ".join(call) for call in calls]
            self.assertFalse(any("cluster/namespace" in item for item in joined))
            self.assertFalse(any("postgres-data.yaml" in item for item in joined))
            self.assertFalse(any("HelmChartConfig" in item for item in joined))
            self.assertFalse(any("traefik-metrics" in item for item in joined))

    def test_up_then_bootstrap_from_empty_state_applies_the_claim_and_cas(self) -> None:
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp) / "checkout"
            (root / "deploy" / "k3d").mkdir(parents=True)
            write_versions(root / "deploy" / "k3d")
            write_infra(root)
            versions = root / "deploy" / "k3d" / "versions.env"
            up = plan_staging("up", root, versions_file=versions)
            bootstrap = plan_staging("bootstrap", root, versions_file=versions)
            kubeconfig = Path(str(up["kubeconfig"]))
            kubeconfig.parent.mkdir(parents=True, exist_ok=True)
            kubeconfig.write_text("staging-kubeconfig\n", encoding="utf-8")
            empty = SimpleNamespace(
                established=False,
                pvc=False,
                keys=False,
                ready=False,
                postgres_secret=False,
                backend_secret=False,
            )
            calls: list[list[str]] = []

            def run(argv):
                calls.append(list(argv))
                return SimpleNamespace(returncode=0, stdout="", stderr="")

            with patch("staging_cluster.require_docker_socket"):
                with patch(
                    "staging_cluster.require_tool_versions",
                    return_value={"docker": "docker", "k3d": "k3d", "kubectl": "kubectl"},
                ):
                    with patch("staging_cluster._bring_up_cluster"):
                        with patch("staging_cluster._write_kubeconfig"):
                            with patch("staging_cluster.ensure_loopback_load_balancer_ports"):
                                with patch("staging_cluster.ensure_cert_manager"):
                                    with patch("staging_cluster.ensure_flux"):
                                        with patch("staging_cluster.ensure_namespace_cas") as cas:
                                            with patch("staging_cluster._export_transport_ca"):
                                                with patch("staging_cluster.bootstrap_flux") as flux:
                                                    with patch(
                                                        "staging_cluster.persistence_state",
                                                        return_value=empty,
                                                    ):
                                                        staging_cluster.run_plan(
                                                            up, environ=run_environ(root), run=run,
                                                        )
                                                        staging_cluster.run_plan(
                                                            bootstrap, environ=run_environ(root), run=run,
                                                        )
            joined = [" ".join(call) for call in calls]
            self.assertTrue(any("cluster/namespace" in item and "apply -k" in item for item in joined))
            self.assertTrue(any("postgres-data.yaml" in item for item in joined))
            cas.assert_called_once()
            self.assertFalse(cas.call_args.kwargs["established"])
            flux.assert_called_once()

    def test_bootstrap_mints_cas_when_the_claim_exists_without_keys(self) -> None:
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp) / "checkout"
            (root / "deploy" / "k3d").mkdir(parents=True)
            write_versions(root / "deploy" / "k3d")
            write_infra(root)
            document = plan_staging(
                "bootstrap",
                root,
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
                with patch("staging_cluster.ensure_namespace_cas") as cas:
                    with patch("staging_cluster._export_transport_ca"):
                        with patch("staging_cluster.bootstrap_flux"):
                            with patch("staging_cluster.persistence_state") as persistence:
                                persistence.return_value = SimpleNamespace(
                                    established=True,
                                    pvc=True,
                                    keys=False,
                                    ready=False,
                                    postgres_secret=False,
                                    backend_secret=False,
                                )
                                staging_cluster.run_plan(document, environ=run_environ(root), run=run)
            joined = [" ".join(call) for call in calls]
            self.assertTrue(any("cluster/namespace" in item and "apply -k" in item for item in joined))
            self.assertFalse(any("postgres-data.yaml" in item for item in joined))
            cas.assert_called_once()
            self.assertFalse(cas.call_args.kwargs["established"])

    def test_bootstrap_refuses_to_replace_cas_when_database_secrets_remain(self) -> None:
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp) / "checkout"
            (root / "deploy" / "k3d").mkdir(parents=True)
            write_versions(root / "deploy" / "k3d")
            write_infra(root)
            document = plan_staging(
                "bootstrap",
                root,
                versions_file=root / "deploy" / "k3d" / "versions.env",
            )
            kubeconfig = Path(str(document["kubeconfig"]))
            kubeconfig.parent.mkdir(parents=True, exist_ok=True)
            kubeconfig.write_text("staging-kubeconfig\n", encoding="utf-8")
            calls: list[list[str]] = []
            missing = (
                "credential-signing-ca",
                "transport-ca",
                "iam-signing-private",
                "iam-verification-public",
                "groups-signing-private",
                "groups-verification-public",
            )

            def run(argv):
                calls.append(list(argv))
                if "get" in argv and any(name in argv for name in missing):
                    return SimpleNamespace(
                        returncode=1, stdout="", stderr="Error from server (NotFound): not found",
                    )
                return SimpleNamespace(returncode=0, stdout="", stderr="")

            with patch("staging_cluster.require_tool_versions", return_value={"kubectl": "kubectl"}):
                with patch("staging_cluster.bootstrap_flux") as flux:
                    with patch("staging_cluster.persistence_state") as persistence:
                        persistence.return_value = SimpleNamespace(
                            established=True,
                            pvc=True,
                            keys=False,
                            ready=False,
                            postgres_secret=True,
                            backend_secret=True,
                        )
                        with self.assertRaises(staging_cluster.ClusterError) as raised:
                            staging_cluster.run_plan(document, environ=run_environ(root), run=run)
            self.assertIn("refusing to generate replacement roots", str(raised.exception))
            self.assertIn("staging-k3d.sh destroy --yes", str(raised.exception))
            flux.assert_not_called()
            joined = [" ".join(call) for call in calls]
            self.assertFalse(any("postgres-data.yaml" in item for item in joined))


GITREPO_RENDER = (
    "apiVersion: kustomize.toolkit.fluxcd.io/v1\n"
    "kind: Kustomization\n"
    "metadata:\n"
    "  name: sharewise-staging\n"
    "  namespace: flux-system\n"
    "spec:\n"
    "  path: ./cluster/overlays/staging\n"
    "  sourceRef:\n"
    "    kind: GitRepository\n"
    "    name: sharewise-infra\n"
    "---\n"
    "apiVersion: source.toolkit.fluxcd.io/v1\n"
    "kind: GitRepository\n"
    "metadata:\n"
    "  name: sharewise-infra\n"
    "  namespace: flux-system\n"
    "spec:\n"
    "  interval: 1m\n"
    "  url: https://gitlab.gwdg.de/min-favs/infrastructure.git\n"
    "  ref:\n"
    "    branch: main\n"
    "  secretRef:\n"
    "    name: flux-git\n"
)


class InfraBranchTests(unittest.TestCase):
    def test_default_plan_has_no_branch_override(self) -> None:
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp) / "checkout"
            (root / "deploy" / "k3d").mkdir(parents=True)
            write_versions(root / "deploy" / "k3d")
            write_infra(root)
            document = plan_staging(
                "bootstrap",
                root,
                versions_file=root / "deploy" / "k3d" / "versions.env",
            )
        self.assertEqual(document["infra_branch"], "")

    def test_bootstrap_admits_an_explicit_branch(self) -> None:
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp) / "checkout"
            (root / "deploy" / "k3d").mkdir(parents=True)
            write_versions(root / "deploy" / "k3d")
            write_infra(root)
            document = plan_staging(
                "bootstrap",
                root,
                versions_file=root / "deploy" / "k3d" / "versions.env",
                infra_branch="task/p9.1c-prod-k3s",
            )
        self.assertEqual(document["infra_branch"], "task/p9.1c-prod-k3s")

    def test_non_bootstrap_commands_refuse_the_branch_flag(self) -> None:
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp) / "checkout"
            (root / "deploy" / "k3d").mkdir(parents=True)
            write_versions(root / "deploy" / "k3d")
            write_infra(root)
            versions = root / "deploy" / "k3d" / "versions.env"
            for command in ("up", "status", "destroy"):
                with self.subTest(command=command):
                    with self.assertRaises(staging.LaunchError) as raised:
                        plan_staging(
                            command,
                            root,
                            confirm=command == "destroy",
                            versions_file=versions,
                            infra_branch="task/example",
                        )
                    self.assertIn("does not accept --infra-branch", str(raised.exception))

    def test_invalid_branch_names_are_refused(self) -> None:
        for name in (
            "",
            " main",
            "foo bar",
            "../etc",
            "foo..bar",
            "foo@{bar",
            "foo:bar",
            "feature/.hidden",
            "foo.lock/bar",
        ):
            with self.subTest(name=name):
                with self.assertRaises(staging.LaunchError):
                    staging.admit_infra_branch(name)

    def test_git_valid_branch_names_are_admitted(self) -> None:
        for name in ("main", "task/p9.1c-prod-k3s", "feature+test"):
            with self.subTest(name=name):
                self.assertEqual(staging.admit_infra_branch(name), name)

    def test_invalid_branch_never_reaches_bootstrap_plan(self) -> None:
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp) / "checkout"
            (root / "deploy" / "k3d").mkdir(parents=True)
            write_versions(root / "deploy" / "k3d")
            write_infra(root)
            with self.assertRaises(staging.LaunchError) as raised:
                plan_staging(
                    "bootstrap",
                    root,
                    versions_file=root / "deploy" / "k3d" / "versions.env",
                    infra_branch="foo bar",
                )
        self.assertIn("Invalid infrastructure branch", str(raised.exception))

    def test_flux_branch_wrapper_uses_a_json6902_patch(self) -> None:
        text = flux.flux_branch_kustomization("task/example")
        self.assertIn("kind: GitRepository", text)
        self.assertIn("name: sharewise-infra", text)
        self.assertIn("group: source.toolkit.fluxcd.io", text)
        patch = json.loads(text.split("patch: |-\n", 1)[1].strip())
        self.assertEqual(
            patch,
            [{"op": "replace", "path": "/spec/ref/branch", "value": "task/example"}],
        )
        self.assertIn("resources:\n  - staging\n", text)

    def test_kustomize_patch_sets_branch_on_first_render(self) -> None:
        kubectl = shutil.which("kubectl")
        if kubectl is None:
            self.skipTest("kubectl is not available")
        with tempfile.TemporaryDirectory() as temp:
            overlay = Path(temp) / "overlay"
            overlay.mkdir()
            (overlay / "gitrepository.yaml").write_text(
                "apiVersion: source.toolkit.fluxcd.io/v1\n"
                "kind: GitRepository\n"
                "metadata:\n"
                "  name: sharewise-infra\n"
                "spec:\n"
                "  ref:\n"
                "    branch: main\n",
                encoding="utf-8",
            )
            (overlay / "kustomization.yaml").write_text(
                "apiVersion: kustomize.config.k8s.io/v1beta1\n"
                "kind: Kustomization\n"
                "resources:\n"
                "  - gitrepository.yaml\n",
                encoding="utf-8",
            )
            rendered = flux.render_flux_staging(
                overlay,
                "feature+test",
                {"kubectl": kubectl},
                runtime.execute,
            )
        self.assertIn("kind: GitRepository", rendered)
        self.assertRegex(rendered, r"branch:\s+['\"]?feature\+test['\"]?")
        self.assertNotRegex(rendered, r"branch:\s+main\b")

    def _bootstrap_payloads(self, document, *, live: str | None, requested: str | None):
        Path(str(document["state_dir"])).mkdir(parents=True, exist_ok=True)
        if requested is not None:
            document = {**document, "infra_branch": requested}
        payloads: list[str] = []
        wrappers: list[str] = []
        calls: list[list[str]] = []

        def run(argv):
            calls.append(list(argv))
            if "kustomize" in argv:
                kdir = Path(argv[-1])
                wrappers.append((kdir / "kustomization.yaml").read_text(encoding="utf-8"))
                patch = json.loads(wrappers[-1].split("patch: |-\n", 1)[1].strip())
                branch = patch[0]["value"]
                stdout = GITREPO_RENDER.replace("branch: main", f"branch: {branch}")
                return SimpleNamespace(returncode=0, stdout=stdout, stderr="")
            if "apply" in argv and "-f" in argv:
                path = Path(argv[argv.index("-f") + 1])
                payloads.append(path.read_text(encoding="utf-8"))
                return SimpleNamespace(returncode=0, stdout="", stderr="")
            if "get" in argv and "gitrepository" in argv:
                if live is None:
                    return SimpleNamespace(
                        returncode=1,
                        stdout="",
                        stderr="Error from server (NotFound): gitrepositories.source.toolkit.fluxcd.io \"sharewise-infra\" not found",
                    )
                return SimpleNamespace(returncode=0, stdout=live, stderr="")
            return SimpleNamespace(returncode=0, stdout="", stderr="")

        with patch("flux.ensure_flux"):
            with patch("flux._apply_git_secret"):
                with patch("flux._apply_age_secret"):
                    flux.bootstrap_flux(
                        document,
                        {"kubectl": "kubectl"},
                        run,
                        {},
                    )
        return payloads, calls, wrappers

    def test_fresh_bootstrap_applies_main(self) -> None:
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp) / "checkout"
            (root / "deploy" / "k3d").mkdir(parents=True)
            write_versions(root / "deploy" / "k3d")
            write_infra(root)
            document = plan_staging(
                "bootstrap",
                root,
                versions_file=root / "deploy" / "k3d" / "versions.env",
            )
            payloads, calls, wrappers = self._bootstrap_payloads(
                document, live=None, requested="",
            )
        self.assertEqual(len(payloads), 1)
        self.assertIn("branch: main", payloads[0])
        self.assertIn("kind: GitRepository", payloads[0])
        self.assertIn('"value": "main"', wrappers[0])
        self.assertFalse(any(call and call[0] == "git" for call in calls))
        self.assertFalse(any("apply" in call and "-k" in call for call in calls))

    def test_first_bootstrap_applies_the_requested_branch_without_main(self) -> None:
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp) / "checkout"
            (root / "deploy" / "k3d").mkdir(parents=True)
            write_versions(root / "deploy" / "k3d")
            write_infra(root)
            document = plan_staging(
                "bootstrap",
                root,
                versions_file=root / "deploy" / "k3d" / "versions.env",
                infra_branch="task/example",
            )
            payloads, calls, wrappers = self._bootstrap_payloads(
                document, live=None, requested="task/example",
            )
        self.assertEqual(len(payloads), 1)
        self.assertIn("branch: task/example", payloads[0])
        self.assertNotIn("branch: main", payloads[0])
        self.assertIn('"value": "task/example"', wrappers[0])
        self.assertFalse(any(call and call[0] == "git" for call in calls))

    def test_rebootstrap_without_override_keeps_the_live_branch(self) -> None:
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp) / "checkout"
            (root / "deploy" / "k3d").mkdir(parents=True)
            write_versions(root / "deploy" / "k3d")
            write_infra(root)
            document = plan_staging(
                "bootstrap",
                root,
                versions_file=root / "deploy" / "k3d" / "versions.env",
            )
            payloads, _calls, wrappers = self._bootstrap_payloads(
                document, live="task/example", requested="",
            )
        self.assertEqual(len(payloads), 1)
        self.assertIn("branch: task/example", payloads[0])
        self.assertNotIn("branch: main", payloads[0])
        self.assertIn('"value": "task/example"', wrappers[0])

    def test_explicit_main_returns_to_the_default(self) -> None:
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp) / "checkout"
            (root / "deploy" / "k3d").mkdir(parents=True)
            write_versions(root / "deploy" / "k3d")
            write_infra(root)
            document = plan_staging(
                "bootstrap",
                root,
                versions_file=root / "deploy" / "k3d" / "versions.env",
                infra_branch="main",
            )
            payloads, _calls, wrappers = self._bootstrap_payloads(
                document, live="task/example", requested="main",
            )
        self.assertEqual(len(payloads), 1)
        self.assertIn("branch: main", payloads[0])
        self.assertNotIn("task/example", payloads[0])
        self.assertIn('"value": "main"', wrappers[0])

    def test_empty_live_branch_fails_closed(self) -> None:
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp) / "checkout"
            (root / "deploy" / "k3d").mkdir(parents=True)
            write_versions(root / "deploy" / "k3d")
            write_infra(root)
            document = plan_staging(
                "bootstrap",
                root,
                versions_file=root / "deploy" / "k3d" / "versions.env",
            )
            with self.assertRaises(flux.ClusterError) as raised:
                self._bootstrap_payloads(document, live="", requested="")
        self.assertIn("without spec.ref.branch", str(raised.exception))


if __name__ == "__main__":
    unittest.main()

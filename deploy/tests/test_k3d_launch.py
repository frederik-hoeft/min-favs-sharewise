"""Daemon-free k3d launch decisions (P91C-T10)."""

from __future__ import annotations

import importlib.util
import io
from pathlib import Path
import sys
import tempfile
from unittest.mock import patch
import unittest

MODULE = Path(__file__).resolve().parents[1] / "k3d" / "launch.py"
SPEC = importlib.util.spec_from_file_location("k3d_launch", MODULE)
launch = importlib.util.module_from_spec(SPEC)
assert SPEC.loader is not None
sys.modules["k3d_launch"] = launch
SPEC.loader.exec_module(launch)

ROOT = Path(__file__).resolve().parents[2]


def write_versions(directory: Path) -> Path:
    path = directory / "versions.env"
    path.write_text(
        "K3D_VERSION=v5.9.0\n"
        "K3S_IMAGE=docker.io/rancher/k3s:v1.35.5-k3s1\n"
        "KUBECTL_VERSION=v1.35.5\n"
        "K3D_REGISTRY_DOCKERD_IMAGE=docker.io/ligfx/k3d-registry-dockerd:v0.12@sha256:"
        "a2b5bf157e7fe7a42f35c1ff55b2d2c82066f5ff015e30d12c1d4b98c886710a\n",
        encoding="utf-8",
    )
    return path


def write_images(directory: Path, body: str) -> Path:
    path = directory / "images.txt"
    path.write_text(body, encoding="utf-8")
    return path


VALID_IMAGES = (
    "probe-server  deploy/k3d/probes/server/Dockerfile  deploy/k3d/probes/server\n"
    "probe-client  deploy/k3d/probes/client/Dockerfile  deploy/k3d/probes/client\n"
)


class ClusterNameTests(unittest.TestCase):
    def test_default_cluster_is_the_local_development_name(self) -> None:
        self.assertEqual(launch.resolve_cluster(None), "sharewise-local-k3d")
        self.assertEqual(launch.resolve_cluster(""), "sharewise-local-k3d")
        self.assertEqual(launch.resolve_cluster("sharewise-local-k3d"), "sharewise-local-k3d")

    def test_foreign_cluster_names_are_refused_before_any_cli(self) -> None:
        for name in (
            "sharewise-p91c0",
            "k3s-default",
            "sharewise-local",
            "sharewise-local-k3d-other",
            "sharewise-local-k3d;rm",
            "sharewise-staging-k3d",
        ):
            with self.subTest(name=name):
                with self.assertRaises(launch.LaunchError):
                    launch.resolve_cluster(name)


class CommandTests(unittest.TestCase):
    def test_admitted_commands(self) -> None:
        for command in ("up", "down", "status", "logs", "grafana"):
            with self.subTest(command=command):
                self.assertEqual(launch.resolve_command(command, confirm=False), command)

    def test_destroy_requires_confirmation(self) -> None:
        with self.assertRaises(launch.LaunchError) as raised:
            launch.resolve_command("destroy", confirm=False)
        self.assertIn("--yes", str(raised.exception))
        self.assertEqual(launch.resolve_command("destroy", confirm=True), "destroy")

    def test_non_destructive_commands_reject_yes(self) -> None:
        with self.assertRaises(launch.LaunchError):
            launch.resolve_command("up", confirm=True)

    def test_unknown_command_is_refused(self) -> None:
        with self.assertRaises(launch.LaunchError):
            launch.resolve_command("apply", confirm=False)


class ImageListTests(unittest.TestCase):
    def test_parses_probe_entries_and_developer_references(self) -> None:
        with tempfile.TemporaryDirectory() as temp:
            path = write_images(Path(temp), VALID_IMAGES)
            images = launch.parse_images(path)
        self.assertEqual(
            [image.name for image in launch.parse_images(ROOT / "deploy/k3d/images.txt")[:2]],
            ["probe-server", "probe-client"],
        )
        listed = launch.parse_images(ROOT / "deploy/k3d/images.txt")
        self.assertEqual(
            [image.name for image in listed],
            ["probe-server", "probe-client", "backend", "frontend"],
        )
        backend = [image for image in listed if image.name == "backend"][0]
        self.assertEqual(backend.target, "production")
        self.assertEqual(backend.context, "src/backend/sharewise")
        self.assertFalse(any(image.name == "postgres" for image in listed))
        self.assertEqual(
            [image.name for image in images],
            ["probe-server", "probe-client"],
        )
        self.assertEqual(
            images[0].reference("dev"),
            "dev.sharewise.local/probe-server:dev",
        )

    def test_comments_and_blank_lines_are_ignored(self) -> None:
        with tempfile.TemporaryDirectory() as temp:
            path = write_images(
                Path(temp),
                "# header\n\nprobe-server  deploy/k3d/probes/server/Dockerfile  deploy/k3d/probes/server\n",
            )
            images = launch.parse_images(path)
        self.assertEqual([image.name for image in images], ["probe-server"])

    def test_invalid_entries_are_refused(self) -> None:
        cases = (
            "",
            "only-one-field\n",
            "name docker/file extra field leftover\n",
            "Probe  deploy/k3d/probes/server/Dockerfile  deploy/k3d/probes/server\n",
            "probe  /abs/Dockerfile  deploy/k3d/probes/server\n",
            "probe  ../Dockerfile  deploy/k3d/probes/server\n",
            "probe  ./Dockerfile  deploy/k3d/probes/server\n",
            "probe  deploy/k3d/./server  deploy/k3d/probes/server\n",
            "probe  deploy/k3d/../secret  deploy/k3d/probes/server\n",
            "probe-server  deploy/k3d/probes/server/Dockerfile  deploy/k3d/probes/server\n"
            "probe-server  deploy/k3d/probes/client/Dockerfile  deploy/k3d/probes/client\n",
        )
        for body in cases:
            with self.subTest(body=body):
                with tempfile.TemporaryDirectory() as temp:
                    path = write_images(Path(temp), body)
                    with self.assertRaises(launch.LaunchError):
                        launch.parse_images(path)


class HostPortTests(unittest.TestCase):
    def test_default_profile_does_not_use_reserved_ports(self) -> None:
        bindings = launch.host_bindings()
        launch.validate_host_ports(bindings)
        self.assertEqual(
            launch.RESERVED_HOST_PORTS,
            frozenset({
                3000, 8080, 15432, 18080, 8443, 18443, 18444, 28080, 28081,
                16444, 18182, 28447,
            }),
        )
        self.assertEqual(
            {label: binding.as_host_port() for label, binding in bindings.items()},
            {
                "api": "127.0.0.1:16443",
                "developer_http": "127.0.0.1:18180",
                "developer_https": "127.0.0.1:28443",
                "grafana_http": "127.0.0.1:18183",
                "disposable_http": "127.0.0.1:18181",
                "disposable_https": "127.0.0.1:28445",
                "registry": "127.0.0.1:15000",
            },
        )

    def test_reserved_and_duplicate_ports_are_refused(self) -> None:
        reserved = {
            "api": launch.HostBinding("127.0.0.1", 8443),
            "developer_http": launch.HostBinding("127.0.0.1", 18180),
        }
        with self.assertRaises(launch.LaunchError):
            launch.validate_host_ports(reserved)
        duplicate = {
            "developer_http": launch.HostBinding("127.0.0.1", 18180),
            "disposable_http": launch.HostBinding("127.0.0.1", 18180),
        }
        with self.assertRaises(launch.LaunchError):
            launch.validate_host_ports(duplicate)
        public_bind = {
            "api": launch.HostBinding("0.0.0.0", 16443),
        }
        with self.assertRaises(launch.LaunchError):
            launch.validate_host_ports(public_bind)


class PlanTests(unittest.TestCase):
    def test_up_plan_uses_the_checked_in_profile(self) -> None:
        document = launch.plan("up", checkout=ROOT)
        self.assertEqual(document["command"], "up")
        self.assertEqual(document["checkout"], str(ROOT))
        self.assertEqual(document["cluster"], "sharewise-local-k3d")
        self.assertEqual(document["servers"], 1)
        self.assertEqual(document["agents"], 0)
        self.assertEqual(document["api_url"], "https://host.docker.internal:16443")
        self.assertEqual(document["developer_iam_issuer"], "https://localhost:28443")
        self.assertEqual(document["grafana_origin"], "http://127.0.0.1:18183")
        self.assertEqual(document["grafana_entrypoint_http"], 18183)
        self.assertEqual(document["application_host"], "localhost")
        self.assertEqual(document["application_connect_host"], "host.docker.internal")
        self.assertEqual(launch.connect_to(28443), "localhost:28443:host.docker.internal:28443")
        self.assertEqual(
            launch.connect_to(18183, host="127.0.0.1"),
            "127.0.0.1:18183:host.docker.internal:18183",
        )
        self.assertEqual(document["probe_namespace"], "sharewise-probes")
        self.assertEqual(document["developer_namespace"], "sharewise")
        self.assertEqual(document["disposable_namespace"], "sharewise-smoke")
        self.assertEqual(document["disposable_client_namespace"], "sharewise-smoke-client")
        self.assertEqual(document["disposable_iam_issuer"], "https://localhost:28445")
        self.assertEqual(document["k3s_image"], "docker.io/rancher/k3s:v1.35.5-k3s1")
        self.assertFalse(document["kubeconfig_update_default"])
        self.assertEqual(document["k3s_args"], ["--tls-san=host.docker.internal@server:0"])
        self.assertFalse(document["destructive"])
        self.assertEqual(
            document["kubeconfig"],
            str(ROOT / "deploy" / ".k3d" / "kubeconfig"),
        )
        self.assertEqual(
            document["host_bindings"],
            {
                "api": "127.0.0.1:16443",
                "developer_http": "127.0.0.1:18180",
                "developer_https": "127.0.0.1:28443",
                "grafana_http": "127.0.0.1:18183",
                "disposable_http": "127.0.0.1:18181",
                "disposable_https": "127.0.0.1:28445",
                "registry": "127.0.0.1:15000",
            },
        )
        names = [image["name"] for image in document["images"]]
        self.assertEqual(
            names,
            ["probe-server", "probe-client", "backend", "frontend"],
        )
        self.assertEqual(
            document["images"][0]["reference"],
            "dev.sharewise.local/probe-server:dev",
        )
        self.assertEqual(
            document["images"][0]["dockerfile_path"],
            str(ROOT / "deploy/k3d/probes/server/Dockerfile"),
        )

    def test_destroy_does_not_require_an_image_list(self) -> None:
        with tempfile.TemporaryDirectory() as temp:
            directory = Path(temp)
            versions = write_versions(directory)
            document = launch.plan(
                "destroy",
                checkout=ROOT,
                confirm=True,
                images_file=directory / "missing-images.txt",
                versions_file=versions,
            )
        self.assertEqual(document["command"], "destroy")
        self.assertEqual(document["images"], [])
        self.assertTrue(document["destructive"])

    def test_destroy_without_yes_prints_nothing(self) -> None:
        stdout = io.StringIO()
        stderr = io.StringIO()
        with patch("sys.stdout", stdout), patch("sys.stderr", stderr):
            status = launch.main(["destroy"])
        self.assertEqual(status, 2)
        self.assertEqual(stdout.getvalue(), "")
        self.assertIn("--yes", stderr.getvalue())

    def test_foreign_cluster_prints_nothing(self) -> None:
        stdout = io.StringIO()
        stderr = io.StringIO()
        with patch("sys.stdout", stdout), patch("sys.stderr", stderr):
            status = launch.main(["up", "--cluster", "sharewise-p91c0"])
        self.assertEqual(status, 2)
        self.assertEqual(stdout.getvalue(), "")
        self.assertIn("sharewise-p91c0", stderr.getvalue())

    def test_invalid_image_list_prints_nothing(self) -> None:
        with tempfile.TemporaryDirectory() as temp:
            directory = Path(temp)
            images = write_images(directory, "bad\n")
            versions = write_versions(directory)
            stdout = io.StringIO()
            stderr = io.StringIO()
            with patch("sys.stdout", stdout), patch("sys.stderr", stderr):
                status = launch.main([
                    "up",
                    "--checkout",
                    str(ROOT),
                    "--images",
                    str(images),
                    "--versions",
                    str(versions),
                ])
            self.assertEqual(status, 2)
            self.assertEqual(stdout.getvalue(), "")
            self.assertIn("name dockerfile context", stderr.getvalue())

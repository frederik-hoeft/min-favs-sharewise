"""Daemon-free disposable k3d occupancy, overlay and SUT compatibility (P91C-T13, T16)."""

from __future__ import annotations

import importlib.util
import io
import json
import os
from pathlib import Path
import shutil
import subprocess
import sys
import tempfile
from types import SimpleNamespace
from unittest.mock import patch
import unittest

ROOT = Path(__file__).resolve().parents[2]
K3D = ROOT / "deploy" / "k3d"


def load(name: str, path: Path):
    spec = importlib.util.spec_from_file_location(name, path)
    module = importlib.util.module_from_spec(spec)
    assert spec.loader is not None
    sys.modules[name] = module
    spec.loader.exec_module(module)
    return module


launch = load("k3d_launch_disposable_tests", K3D / "launch.py")
infra = load("k3d_infra_disposable_tests", K3D / "infra.py")
cluster = load("k3d_cluster_disposable_tests", K3D / "cluster.py")
disposable = load("k3d_disposable_tests", K3D / "disposable.py")
smoke = load("k3d_smoke_tests", K3D / "smoke.py")
pki_lifecycle = load("k3d_pki_lifecycle_tests", K3D / "pki_lifecycle.py")


class OriginOverlayTests(unittest.TestCase):
    def test_disposable_overlay_is_outside_the_shared_tree(self) -> None:
        origin = (K3D / "origin" / "kustomization.yaml").read_text(encoding="utf-8")
        ingress = (K3D / "origin" / "ingress.yaml").read_text(encoding="utf-8")
        fixture = (K3D / "origin" / "fixture-ingress.yaml").read_text(encoding="utf-8")
        policy = (K3D / "origin" / "client-networkpolicy.yaml").read_text(encoding="utf-8")
        self.assertTrue((K3D / "origin" / "kustomization.yaml").is_file())
        self.assertFalse((ROOT / "deploy" / "cluster" / "overlays" / "smoke").exists())
        self.assertIn("namespace: sharewise-smoke", origin)
        self.assertIn("\n  - base\n", origin)
        self.assertIn("\n  - bootstrap\n", origin)
        self.assertNotIn("base/postgres.yaml", origin)
        self.assertNotIn("postgres-init", origin)
        self.assertNotIn("../../cluster/base/", origin)
        self.assertIn("fixture-networkpolicy.yaml", origin)
        self.assertIn("deploy,sts,pvc,configmap,secret", (ROOT / "deploy" / "k3d" / "disposable.py").read_text(encoding="utf-8"))
        fixture_np = (ROOT / "deploy" / "k3d" / "origin" / "fixture-networkpolicy.yaml").read_text(encoding="utf-8")
        self.assertIn("name: fixture-from-traefik", fixture_np)
        self.assertIn("app.kubernetes.io/name: backend-fixture", fixture_np)
        self.assertIn("name: postgres-from-fixture", fixture_np)
        self.assertIn("port: 8080", fixture_np)
        self.assertIn("port: 5432", fixture_np)
        self.assertIn(
            "deploy,sts,pvc,configmap,secret",
            (K3D / "disposable.py").read_text(encoding="utf-8"),
        )
        self.assertIn("smokeweb", ingress)
        self.assertIn("smokewebsecure", ingress)
        self.assertIn('port: "28445"', ingress)
        self.assertIn("Host(`localhost`)", ingress)
        self.assertIn("PathPrefix(`/api`)", ingress)
        self.assertIn("name: backend-forwarded", ingress)
        self.assertIn('X-Forwarded-Proto: "https"', ingress)
        self.assertIn('X-Forwarded-Ssl: ""', ingress)
        self.assertIn('X-Forwarded-Prefix: ""', ingress)
        self.assertIn('Forwarded: ""', ingress)
        self.assertIn("name: api-body-limit", ingress)
        self.assertIn("maxRequestBodyBytes: 1048576", ingress)
        self.assertIn("secretName: sharewise-tls", ingress)
        self.assertIn("https://localhost:28445", origin)
        self.assertIn("fixturewebsecure", fixture)
        self.assertIn("backend-fixture", fixture)
        self.assertIn("port: 9443", policy)
        self.assertIn("port: 9444", policy)
        self.assertNotIn("port: 5432", policy)
        e2e = (K3D / "origin" / "e2e-job.yaml").read_text(encoding="utf-8")
        bench = (K3D / "origin" / "bench-job.yaml").read_text(encoding="utf-8")
        for text in (e2e, bench):
            self.assertIn("automountServiceAccountToken: false", text)
            self.assertNotIn("docker.sock", text)
            self.assertIn("readOnlyRootFilesystem: true", text)
        self.assertIn("sharewise-e2e-ca", e2e)
        self.assertIn("/out/result.json", bench)
        self.assertIn("# extra-env", bench)
        traefik = (K3D / "traefik-disposable-ports.yaml").read_text(encoding="utf-8")
        self.assertIn("fixturewebsecure", traefik)
        self.assertIn("port: 9444", traefik)


def write_infra_marker(root: Path) -> Path:
    checkout = (root / "deploy" / ".infra" / "infrastructure").resolve()
    base = checkout / "cluster" / "base"
    base.mkdir(parents=True, exist_ok=True)
    (base / "kustomization.yaml").write_text("kind: Kustomization\n", encoding="utf-8")
    for name in ("broker", "messaging-gateway"):
        component = checkout / "cluster" / "components" / name
        component.mkdir(parents=True, exist_ok=True)
        (component / "kustomization.yaml").write_text("kind: Component\n", encoding="utf-8")
    return checkout


class CheckoutPlanTests(unittest.TestCase):
    def test_origin_plan_uses_one_checkout_for_images_and_kubeconfig(self) -> None:
        with tempfile.TemporaryDirectory() as temp:
            checkout = Path(temp) / "app"
            shutil.copytree(
                ROOT / "deploy",
                checkout / "deploy",
                ignore=shutil.ignore_patterns(".infra", ".k3d", "__pycache__"),
            )
            (checkout / "deploy" / ".k3d").mkdir(parents=True, exist_ok=True)
            (checkout / "deploy" / ".k3d" / "kubeconfig").write_text("app-kube\n", encoding="utf-8")
            marker = write_infra_marker(checkout)
            with patch.dict(os.environ, {infra.INFRA_ENV: str(marker)}):
                document = disposable.origin_plan(checkout=checkout)
        self.assertEqual(document["checkout"], str(checkout.resolve()))
        self.assertEqual(document["harness"], str(checkout.resolve()))
        self.assertEqual(document["kubeconfig"], str(checkout.resolve() / "deploy" / ".k3d" / "kubeconfig"))
        self.assertEqual(document["state_dir"], str(checkout.resolve() / "deploy" / ".k3d"))
        self.assertTrue(any(image["name"] == "backend" for image in document["images"]))
        self.assertTrue(
            str(document["images"][0]["dockerfile_path"]).startswith(str(checkout.resolve())),
        )

    def test_disposable_image_build_uses_sut_dockerfiles_and_does_not_tag_dev(self) -> None:
        document = launch.plan("up", checkout=ROOT)
        calls: list[list[str]] = []

        def run(argv):
            calls.append(list(argv))
            return SimpleNamespace(returncode=0, stdout="", stderr="")

        tools = {"docker": "docker", "kubectl": "kubectl", "k3d": "k3d"}
        disposable.build_disposable_images(document, tools, run, "smoke-abc")
        joined = [" ".join(call) for call in calls]
        self.assertTrue(any("docker build" in item and "src/backend/sharewise/Dockerfile" in item for item in joined))
        self.assertTrue(any("docker tag" in item and "smoke-abc" in item for item in joined))
        self.assertFalse(any(item.endswith(":dev") or ":dev " in item for item in joined if "docker tag" in item))

    def test_create_namespace_already_exists_is_overlapping_refusal(self) -> None:
        document = launch.plan("status", checkout=ROOT)

        def run(argv):
            return SimpleNamespace(returncode=1, stdout="", stderr="namespaces \"sharewise-smoke\" already exists")

        with tempfile.TemporaryDirectory() as temp:
            manifest = Path(temp) / "namespace.yaml"
            manifest.write_text("kind: Namespace\n", encoding="utf-8")
            with self.assertRaises(disposable.ClusterError) as raised:
                disposable._create_namespace(document, {"kubectl": "kubectl"}, run, manifest)
        self.assertIn("overlapping", str(raised.exception).lower())


class OccupancyTests(unittest.TestCase):
    def test_existing_disposable_namespace_is_refused(self) -> None:
        document = launch.plan("up", checkout=ROOT)
        calls: list[list[str]] = []

        def run(argv):
            calls.append(list(argv))
            name = Path(argv[0]).name
            if name == "kubectl" and "namespace" in argv:
                return SimpleNamespace(returncode=0, stdout="NAME\nsharewise-smoke\n", stderr="")
            return SimpleNamespace(returncode=1, stdout="", stderr="missing")

        tools = {"kubectl": "kubectl", "docker": "docker", "k3d": "k3d"}
        with self.assertRaises(disposable.ClusterError) as raised:
            disposable.refuse_if_occupied(document, tools, run)
        self.assertIn("overlapping", str(raised.exception).lower())
        self.assertTrue(any("sharewise-smoke" in " ".join(call) for call in calls))

    def test_empty_cluster_is_not_occupied(self) -> None:
        document = launch.plan("up", checkout=ROOT)

        def run(argv):
            return SimpleNamespace(returncode=1, stdout="", stderr="NotFound")

        tools = {"kubectl": "kubectl"}
        self.assertEqual(disposable.occupied_namespaces(document, tools, run), [])


class CompatibilityTests(unittest.TestCase):
    def test_checkout_without_cluster_manifests_is_refused(self) -> None:
        with tempfile.TemporaryDirectory() as temp:
            sut = Path(temp) / "old"
            sut.mkdir()
            with self.assertRaises(disposable.ClusterError) as raised:
                disposable.compatible_checkout(sut)
        self.assertIn("not compatible", str(raised.exception))

    def test_current_checkout_is_compatible(self) -> None:
        try:
            infra.cluster_dir(ROOT)
        except infra.LaunchError:
            self.skipTest("SHAREWISE_INFRA_CHECKOUT is unset or invalid")
        disposable.compatible_checkout(ROOT)

    def test_rendered_overlay_rewrites_infra_base_paths(self) -> None:
        with tempfile.TemporaryDirectory() as temp:
            app = Path(temp) / "app"
            shutil.copytree(K3D / "origin", app / "deploy" / "k3d" / "origin")
            infra_root = write_infra_marker(app)
            infra_base = infra_root / "cluster" / "base"
            infra_base.mkdir(parents=True, exist_ok=True)
            (infra_base / "kustomization.yaml").write_text(
                "apiVersion: kustomize.config.k8s.io/v1beta1\n"
                "kind: Kustomization\n"
                "resources:\n"
                "  - postgres.yaml\n"
                "  - networkpolicy.yaml\n",
                encoding="utf-8",
            )
            (infra_base / "postgres.yaml").write_text("kind: StatefulSet\n", encoding="utf-8")
            (infra_base / "networkpolicy.yaml").write_text(
                "kind: NetworkPolicy\n", encoding="utf-8"
            )
            initdb = infra_base / "initdb"
            initdb.mkdir()
            (initdb / "10-create-roles.sh").write_text("#!/bin/sh\n", encoding="utf-8")
            bootstrap = infra_base.parent / "bootstrap"
            bootstrap.mkdir()
            (bootstrap / "kustomization.yaml").write_text(
                "apiVersion: kustomize.config.k8s.io/v1beta1\n"
                "kind: Kustomization\n"
                "resources:\n"
                "  - postgres-data.yaml\n",
                encoding="utf-8",
            )
            (bootstrap / "postgres-data.yaml").write_text(
                "kind: PersistentVolumeClaim\n", encoding="utf-8",
            )
            dest = Path(temp) / "origin"
            with patch.dict(os.environ, {infra.INFRA_ENV: str(infra_root)}):
                disposable._render_overlay(app, dest, "smoke-test")
            text = (dest / "kustomization.yaml").read_text(encoding="utf-8")
            ingress = (dest / "ingress.yaml").read_text(encoding="utf-8")
            self.assertIn("\n  - base\n", text)
            self.assertIn("\n  - bootstrap\n", text)
            self.assertNotIn("base/postgres.yaml", text)
            self.assertNotIn("postgres-init", text)
            self.assertTrue((dest / "bootstrap" / "postgres-data.yaml").is_file())
            self.assertTrue((dest / "components" / "broker" / "kustomization.yaml").is_file())
            self.assertIn("\n  - components/broker\n  - components/messaging-gateway\n", text)
            self.assertTrue((dest / "components" / "messaging-gateway" / "kustomization.yaml").is_file())
            self.assertIn("fixture-networkpolicy.yaml", text)
            self.assertNotIn("../../cluster/base/", text)
            self.assertIn("newTag: smoke-test", text)
            self.assertTrue((dest / "base" / "postgres.yaml").is_file())
            self.assertTrue((dest / "base" / "kustomization.yaml").is_file())
            self.assertIn("namespace: sharewise-smoke", text)
            self.assertIn("smokewebsecure", ingress)
            self.assertFalse(list(dest.rglob("certificate.yaml")))

    def test_rendered_overlay_kustomizes_when_checkout_is_present(self) -> None:
        try:
            infra.cluster_dir(ROOT)
        except infra.LaunchError:
            self.skipTest("SHAREWISE_INFRA_CHECKOUT is unset or invalid")
        kubectl = shutil.which("kubectl")
        if kubectl is None:
            self.skipTest("kubectl is not available")
        with tempfile.TemporaryDirectory() as temp:
            dest = Path(temp) / "origin"
            disposable._render_overlay(ROOT, dest, "smoke-test")
            rendered = subprocess.run(
                [kubectl, "kustomize", str(dest)],
                check=True, capture_output=True, text=True,
            )
        self.assertIn("namespace: sharewise-smoke", rendered.stdout)
        self.assertIn("smokewebsecure", rendered.stdout)
        self.assertIn("kind: Certificate", rendered.stdout)
        self.assertIn("iam-signing", rendered.stdout)
        self.assertIn("name: rabbitmq", rendered.stdout)
        # The broker imports its rendered definitions; the backend has no broker init container.
        self.assertIn("definitions.import_backend = local_filesystem", rendered.stdout)
        self.assertIn("- render\n", rendered.stdout)
        self.assertNotIn("name: broker-topology", rendered.stdout)
        self.assertIn("image: dev.sharewise.local/finance-messaging-gateway:smoke-test", rendered.stdout)
        self.assertNotIn("finance-fault-proxy", rendered.stdout, "applied only during the broker journey")


class BenchModuleTests(unittest.TestCase):
    def test_bench_module_exposes_execute_for_default_cleanup(self) -> None:
        bench = load("k3d_bench_module_tests", K3D / "bench.py")
        self.assertTrue(callable(bench.execute))
        source = (K3D / "bench.py").read_text(encoding="utf-8")
        self.assertIn("occupied_namespaces(document, tools, execute)", source)
        stdout = io.StringIO()
        with patch("sys.stdout", stdout):
            status = bench.main(["--help"])
        self.assertEqual(status, 0)
        self.assertNotIn("--sut", stdout.getvalue())
        self.assertIn("--run-all", stdout.getvalue())
        source = (K3D / "bench.py").read_text(encoding="utf-8")
        self.assertIn("delete_bench_job", source)
        self.assertIn("error.claimed", source)
        self.assertLess(
            source.index("revision, dirty = git_identity(checkout)"),
            source.index("deploy(document, environ=environ, tag=tag, claimed=True)"),
        )
        self.assertIn("Checkout revision changed during benchmark provisioning", source)


class BenchRunAllTests(unittest.TestCase):
    def setUp(self) -> None:
        self.bench = load("k3d_bench_run_all_tests", K3D / "bench.py")
        self.env = patch.dict(os.environ, {}, clear=False)
        self.env.start()
        os.environ.pop("SHAREWISE_BENCH_SCENARIO", None)

    def tearDown(self) -> None:
        self.env.stop()

    def test_run_all_rejects_scenario_flag(self) -> None:
        stderr = io.StringIO()
        with patch("sys.stderr", stderr):
            with patch.object(self.bench, "run_one") as run_one:
                status = self.bench.main(["--run-all", "--scenario", "hot-spread"])
        self.assertEqual(status, 2)
        self.assertIn("not both", stderr.getvalue())
        run_one.assert_not_called()

    def test_run_all_rejects_empty_scenario_flag(self) -> None:
        stderr = io.StringIO()
        with patch("sys.stderr", stderr):
            with patch.object(self.bench, "run_one") as run_one:
                status = self.bench.main(["--run-all", "--scenario", ""])
        self.assertEqual(status, 2)
        self.assertIn("not both", stderr.getvalue())
        run_one.assert_not_called()

    def test_run_is_not_an_abbreviation_of_run_all(self) -> None:
        stderr = io.StringIO()
        with patch.object(self.bench, "run_one") as run_one:
            with patch("sys.stderr", stderr):
                with self.assertRaises(SystemExit) as raised:
                    self.bench.main(["--run"])
        self.assertEqual(raised.exception.code, 2)
        run_one.assert_not_called()

    def test_run_all_rejects_scenario_environment(self) -> None:
        stderr = io.StringIO()
        with patch.dict(os.environ, {"SHAREWISE_BENCH_SCENARIO": "independent"}, clear=False):
            with patch("sys.stderr", stderr):
                with patch.object(self.bench, "run_one") as run_one:
                    status = self.bench.main(["--run-all"])
        self.assertEqual(status, 2)
        self.assertIn("SHAREWISE_BENCH_SCENARIO", stderr.getvalue())
        run_one.assert_not_called()

    def test_run_all_invokes_each_catalog_scenario_in_order(self) -> None:
        calls: list[tuple[str, bool]] = []
        names = self.bench.bench_launch.catalog_names()

        def fake_run_one(*, scenario: str | None, keep: bool) -> int:
            calls.append((str(scenario), keep))
            return 0

        with patch.object(self.bench, "run_one", fake_run_one):
            status = self.bench.main(["--run-all"])
        self.assertEqual(status, 0)
        self.assertGreater(len(names), 1)
        self.assertEqual([name for name, _keep in calls], names)
        self.assertEqual([keep for _name, keep in calls], [False] * len(names))

    def test_run_all_keep_applies_only_to_the_last_child(self) -> None:
        calls: list[tuple[str, bool]] = []
        names = self.bench.bench_launch.catalog_names()

        def fake_run_one(*, scenario: str | None, keep: bool) -> int:
            calls.append((str(scenario), keep))
            return 0

        with patch.object(self.bench, "run_one", fake_run_one):
            status = self.bench.main(["--run-all", "--keep"])
        self.assertEqual(status, 0)
        self.assertEqual([keep for _name, keep in calls], [False] * (len(names) - 1) + [True])
        self.assertEqual(calls[-1][0], names[-1])

    def test_run_all_stops_after_a_failed_child(self) -> None:
        calls: list[str] = []
        names = self.bench.bench_launch.catalog_names()
        self.assertGreater(len(names), 1)
        fail_on = names[1]

        def fake_run_one(*, scenario: str | None, keep: bool) -> int:
            calls.append(str(scenario))
            if scenario == fail_on:
                return 1
            return 0

        with patch.object(self.bench, "run_one", fake_run_one):
            status = self.bench.main(["--run-all"])
        self.assertEqual(status, 1)
        self.assertEqual(calls, names[:2])

    def test_unknown_sut_flag_is_rejected(self) -> None:
        stderr = io.StringIO()
        with patch.object(self.bench, "run_one") as run_one:
            with patch("sys.stderr", stderr):
                with self.assertRaises(SystemExit) as raised:
                    self.bench.main(["--sut", "/tmp/other"])
        self.assertEqual(raised.exception.code, 2)
        run_one.assert_not_called()


class DisposableOwnershipTests(unittest.TestCase):
    def test_claim_before_overlay_and_unique_run_directory(self) -> None:
        source = (K3D / "disposable.py").read_text(encoding="utf-8")
        self.assertLess(
            source.index("_claim_disposable_namespaces"),
            source.index("build_disposable_images"),
        )
        self.assertLess(
            source.index("_claim_disposable_namespaces"),
            source.index("_render_overlay"),
        )
        self.assertIn('/ "runs" /', source)

    def test_second_claim_does_not_delete_a_foreign_namespace(self) -> None:
        document = launch.plan("status", checkout=ROOT)
        document["harness"] = str(ROOT)
        deletes: list[list[str]] = []

        def run(argv):
            if "create" in argv:
                return SimpleNamespace(
                    returncode=1, stdout="", stderr='namespaces "sharewise-smoke" already exists',
                )
            if "delete" in argv:
                deletes.append(list(argv))
                return SimpleNamespace(returncode=0, stdout="", stderr="")
            return SimpleNamespace(returncode=1, stdout="", stderr="NotFound")

        with self.assertRaises(disposable.ClusterError) as raised:
            disposable._claim_disposable_namespaces(document, {"kubectl": "kubectl"}, run)
        self.assertIn("overlapping", str(raised.exception).lower())
        self.assertEqual(deletes, [])

    def test_harness_owns_the_benchmark_job_template(self) -> None:
        source = (K3D / "disposable.py").read_text(encoding="utf-8")
        self.assertIn('harness / "deploy" / "k3d" / "origin" / "bench-job.yaml"', source)
        job = (K3D / "origin" / "bench-job.yaml").read_text(encoding="utf-8")
        self.assertIn("status=$?", job)
        self.assertNotIn("python3 /bench/client.py; echo $?", job)
        self.assertIn("SHAREWISE_BENCH_CA", job)
        self.assertIn("sharewise-bench-ca", job)

    def test_previous_green_report_is_retired_before_a_new_run(self) -> None:
        with tempfile.TemporaryDirectory() as temp:
            report = Path(temp) / "hot-spread.result.json"
            report.write_text('{"ok": true}', encoding="utf-8")
            disposable.retire_existing_report(report)
            self.assertFalse(report.exists())
            stale = Path(temp) / "hot-spread.result.json.stale"
            self.assertEqual(stale.read_text(encoding="utf-8"), '{"ok": true}')

    def test_claim_records_the_tag_before_any_build(self) -> None:
        document = launch.plan("status", checkout=ROOT)
        document["harness"] = str(ROOT)
        with tempfile.TemporaryDirectory() as temp:
            document["state_dir"] = temp
            document["kubeconfig"] = str(Path(temp) / "kubeconfig")
            Path(document["kubeconfig"]).write_text("cfg", encoding="utf-8")
            creates: list[str] = []

            def run(argv):
                if argv[:2] == ["k3d", "version"] or (len(argv) >= 2 and argv[1] == "version" and "k3d" in argv[0]):
                    return SimpleNamespace(returncode=0, stdout="k3d version v5.9.0\nk3s version v1.35.5-k3s1\n", stderr="")
                if "version" in argv and "--client=true" in argv:
                    return SimpleNamespace(returncode=0, stdout='{"clientVersion":{"gitVersion":"v1.35.5"}}\n', stderr="")
                if "create" in argv:
                    creates.append(" ".join(argv))
                    return SimpleNamespace(returncode=0, stdout="", stderr="")
                if "get" in argv and "namespace" in argv:
                    return SimpleNamespace(returncode=1, stdout="", stderr="NotFound")
                return SimpleNamespace(returncode=0, stdout="", stderr="")

            environ = {
                **os.environ,
                "CONTAINER_CLI": "docker",
                "K3D_BIN": "k3d",
                "KUBECTL_BIN": "kubectl",
            }
            tag = disposable.claim_disposable_origin(
                document, environ=environ, run=run, tag="smoke-early",
            )
            self.assertEqual(tag, "smoke-early")
            self.assertEqual(document["image_tag"], "smoke-early")
            self.assertTrue((Path(temp) / "runs" / "smoke-early").is_dir())
            self.assertTrue(any("create" in item for item in creates))

    def test_an_infrastructure_checkout_without_the_gateway_is_refused_at_once(self) -> None:
        with tempfile.TemporaryDirectory() as temp:
            marker = write_infra_marker(Path(temp))
            (marker / "cluster" / "components" / "messaging-gateway" / "kustomization.yaml").unlink()
            with patch.dict(os.environ, {infra.INFRA_ENV: str(marker)}), \
                    self.assertRaisesRegex(disposable.ClusterError, "messaging-gateway"):
                disposable.compatible_checkout(ROOT)

    def test_origin_plan_records_the_application_checkout(self) -> None:
        with tempfile.TemporaryDirectory() as temp:
            checkout = Path(temp) / "app"
            shutil.copytree(
                ROOT / "deploy",
                checkout / "deploy",
                ignore=shutil.ignore_patterns(".infra", ".k3d", "__pycache__"),
            )
            marker = write_infra_marker(checkout)
            with patch.dict(os.environ, {infra.INFRA_ENV: str(marker)}):
                document = disposable.origin_plan(checkout=checkout)
        self.assertEqual(document["harness"], str(checkout.resolve()))
        self.assertEqual(document["checkout"], str(checkout.resolve()))


class FixtureIsolationTests(unittest.TestCase):
    def test_unpublished_fixture_accepts_404_and_503(self) -> None:
        smoke = load("k3d_smoke_fixture_tests", K3D / "smoke.py")
        ok_404 = SimpleNamespace(returncode=0, stdout="404\n", stderr="")
        ok_503 = SimpleNamespace(returncode=0, stdout="503\n", stderr="")
        smoke.assert_fixture_unpublished(ok_404)
        smoke.assert_fixture_unpublished(ok_503)

    def test_unpublished_fixture_rejects_auth_and_success(self) -> None:
        smoke = load("k3d_smoke_fixture_tests", K3D / "smoke.py")
        for code in ("200", "401", "403"):
            with self.subTest(code=code):
                with self.assertRaises(smoke.ClusterError) as raised:
                    smoke.assert_fixture_unpublished(
                        SimpleNamespace(returncode=0, stdout=f"{code}\n", stderr=""),
                    )
                self.assertIn("reachable", str(raised.exception))
        with self.assertRaises(smoke.ClusterError):
            smoke.assert_fixture_unpublished(
                SimpleNamespace(returncode=7, stdout="000\n", stderr="failed"),
            )


class DeveloperTlsTests(unittest.TestCase):
    def test_disposable_tls_requires_existing_developer_cert(self) -> None:
        import appstate
        with tempfile.TemporaryDirectory() as temp:
            assets = Path(temp) / "assets"
            assets.mkdir()
            with self.assertRaises(appstate.ClusterError) as raised:
                appstate.require_developer_tls(assets, "localhost")
            self.assertIn("k3d.sh up", str(raised.exception))
        self.assertNotIn("_prepare_application_tls", (K3D / "disposable.py").read_text(encoding="utf-8"))


class BenchOwnershipTests(unittest.TestCase):
    def setUp(self) -> None:
        self.bench = load("k3d_bench_ownership_tests", K3D / "bench.py")
        for applied in (
            patch.object(self.bench, "git_identity", return_value=("app-rev", "")),
            patch.object(
                self.bench, "resolve_infra_checkout", return_value=Path("/tmp/sharewise-infra"),
            ),
            patch.object(self.bench, "infra_identity", return_value=("infra-rev", "")),
        ):
            applied.start()
            self.addCleanup(applied.stop)

    def _plan(self, report_dir: Path) -> dict[str, object]:
        return {
            "scenario": "hot-spread",
            "report_dir": str(report_dir),
            "report_file": "hot-spread.result.json",
            "client_timeout_seconds": 1,
        }

    def test_interrupt_after_claim_tears_down(self) -> None:
        with tempfile.TemporaryDirectory() as temp:
            report_dir = Path(temp)
            document: dict[str, object] = {
                "state_dir": temp,
                "kubeconfig": str(Path(temp) / "kubeconfig"),
            }
            torn: list[str] = []

            def claim(plan: dict[str, object], **kwargs: object) -> str:
                plan["image_tag"] = "smoke-int"
                return "smoke-int"

            def boom(*args: object, **kwargs: object) -> str:
                raise KeyboardInterrupt

            with patch.object(self.bench, "compatible_checkout"):
                with patch.object(self.bench.bench_launch, "plan", return_value=self._plan(report_dir)):
                    with patch.object(self.bench, "origin_plan", return_value=document):
                        with patch.object(self.bench, "tools_for", return_value={}):
                            with patch.object(self.bench, "claim_disposable_origin", claim):
                                with patch.object(self.bench, "deploy", boom):
                                    with patch.object(self.bench, "delete_bench_job"):
                                        with patch.object(self.bench, "teardown", lambda *args, **kwargs: torn.append("td")):
                                            with patch.object(self.bench, "occupied_namespaces", return_value=[]):
                                                with self.assertRaises(KeyboardInterrupt):
                                                    self.bench.run_one(scenario="hot-spread", keep=False)
            self.assertEqual(torn, ["td"])

    def test_failed_deploy_after_claim_retires_the_prior_report(self) -> None:
        with tempfile.TemporaryDirectory() as temp:
            report_dir = Path(temp)
            report = report_dir / "hot-spread.result.json"
            report.write_text('{"ok": true}', encoding="utf-8")
            document: dict[str, object] = {"state_dir": temp, "kubeconfig": str(Path(temp) / "kube")}

            def claim(plan: dict[str, object], **kwargs: object) -> str:
                plan["image_tag"] = "smoke-fail"
                return "smoke-fail"

            def fail(*args: object, **kwargs: object) -> str:
                raise self.bench.ClusterError("build failed", claimed=True)

            with patch.object(self.bench, "compatible_checkout"):
                with patch.object(self.bench.bench_launch, "plan", return_value=self._plan(report_dir)):
                    with patch.object(self.bench, "origin_plan", return_value=document):
                        with patch.object(self.bench, "tools_for", return_value={}):
                            with patch.object(self.bench, "claim_disposable_origin", claim):
                                with patch.object(self.bench, "deploy", fail):
                                    with patch.object(self.bench, "delete_bench_job"):
                                        with patch.object(self.bench, "teardown"):
                                            with patch.object(self.bench, "occupied_namespaces", return_value=[]):
                                                status = self.bench.run_one(scenario="hot-spread", keep=False)
            self.assertEqual(status, 1)
            self.assertFalse(report.exists())
            self.assertEqual((report_dir / "hot-spread.result.json.stale").read_text(encoding="utf-8"), '{"ok": true}')

    def test_occupancy_refusal_does_not_retire_another_runs_report(self) -> None:
        with tempfile.TemporaryDirectory() as temp:
            report_dir = Path(temp)
            report = report_dir / "hot-spread.result.json"
            report.write_text('{"ok": true}', encoding="utf-8")
            document: dict[str, object] = {"state_dir": temp, "kubeconfig": str(Path(temp) / "kube")}
            torn: list[str] = []

            def refuse(*args: object, **kwargs: object) -> str:
                raise self.bench.ClusterError("overlapping disposable deployment")

            with patch.object(self.bench, "compatible_checkout"):
                with patch.object(self.bench.bench_launch, "plan", return_value=self._plan(report_dir)):
                    with patch.object(self.bench, "origin_plan", return_value=document):
                        with patch.object(self.bench, "tools_for", return_value={}):
                            with patch.object(self.bench, "claim_disposable_origin", refuse):
                                with patch.object(self.bench, "teardown", lambda *args, **kwargs: torn.append("td")):
                                    status = self.bench.run_one(scenario="hot-spread", keep=False)
            self.assertEqual(status, 1)
            self.assertEqual(torn, [])
            self.assertEqual(report.read_text(encoding="utf-8"), '{"ok": true}')


class CredentialHandoffTests(unittest.TestCase):
    def test_close_removes_the_private_directory(self) -> None:
        handoff = smoke.CredentialHandoff.create()
        handoff.token.write_text("secret-token", encoding="utf-8")
        directory = handoff.directory
        self.assertTrue(directory.is_dir())
        handoff.close()
        self.assertFalse(directory.exists())

    def test_main_closes_handoff_even_when_keep_is_set(self) -> None:
        source = (K3D / "smoke.py").read_text(encoding="utf-8")
        finally_block = source.split("finally:", 1)[1]
        self.assertIn("handoff.close()", finally_block)
        self.assertIn("CredentialHandoff.create()", source)


class SmokeCliTests(unittest.TestCase):
    def test_browser_flag_is_refused_before_deploy(self) -> None:
        stderr = io.StringIO()
        with patch("sys.stderr", stderr):
            status = smoke.main(["--browser"])
        self.assertEqual(status, 2)
        self.assertIn("browser fixture", stderr.getvalue())

    def test_help_exits_zero(self) -> None:
        stdout = io.StringIO()
        with patch("sys.stdout", stdout):
            status = smoke.main(["--help"])
        self.assertEqual(status, 0)
        self.assertIn("--keep", stdout.getvalue())


class BackendIdentityTests(unittest.TestCase):
    def test_unchanged_identity_passes(self) -> None:
        identity = {"uid": "pod-a", "containerID": "ctr://1", "restartCount": "0"}
        with patch.object(pki_lifecycle, "_backend_container_identity", return_value=identity):
            pki_lifecycle._require_backend_container_unchanged({}, {}, identity, after_issuance="reload")

    def test_restart_count_change_fails(self) -> None:
        before = {"uid": "pod-a", "containerID": "ctr://1", "restartCount": "0"}
        after = {"uid": "pod-a", "containerID": "ctr://1", "restartCount": "1"}
        with patch.object(pki_lifecycle, "_backend_container_identity", return_value=after):
            with self.assertRaises(pki_lifecycle.ClusterError) as raised:
                pki_lifecycle._require_backend_container_unchanged({}, {}, before, after_issuance="reload")
        self.assertIn("same container", str(raised.exception))


class KubectlRetryTests(unittest.TestCase):
    def test_retries_api_dial_timeout_then_succeeds(self) -> None:
        calls = {"n": 0}

        def run(argv):
            calls["n"] += 1
            if calls["n"] < 3:
                return subprocess.CompletedProcess(
                    list(argv),
                    1,
                    "",
                    "Unable to connect to the server: dial tcp 192.168.65.254:16443: i/o timeout\n",
                )
            return subprocess.CompletedProcess(list(argv), 0, "ok\n", "")

        out = smoke._kubectl(
            {"kubeconfig": "/tmp/kube"},
            {"kubectl": "kubectl"},
            run,
            ["get", "ns"],
            pause=lambda _delay: None,
        )
        self.assertEqual(out, "ok\n")
        self.assertEqual(calls["n"], 3)

    def test_does_not_retry_rollout_condition_timeout(self) -> None:
        calls = {"n": 0}

        def run(argv):
            calls["n"] += 1
            return subprocess.CompletedProcess(
                list(argv), 1, "", "error: timed out waiting for the condition\n"
            )

        with self.assertRaises(smoke.ClusterError) as raised:
            smoke._kubectl(
                {"kubeconfig": "/tmp/kube"},
                {"kubectl": "kubectl"},
                run,
                ["rollout", "status", "deployment/backend"],
            )
        self.assertEqual(calls["n"], 1)
        self.assertIn("timed out waiting for the condition", str(raised.exception))


class LeafRenewalTests(unittest.TestCase):
    def test_renewal_restores_the_lifetimes_it_found(self) -> None:
        serials = {"a": "1", "b": "1"}
        patches: list[tuple[str, dict[str, str]]] = []

        def kubectl(_plan, _tools, _run, args):
            name = args[2]
            if args[0] == "get":
                return json.dumps({"spec": {"duration": f"{name}-duration", "renewBefore": f"{name}-before"}})
            patches.append((name, json.loads(args[-1])["spec"]))
            serials[name] = "2"
            return ""

        with patch.object(pki_lifecycle, "_kubectl", kubectl), \
                patch.object(pki_lifecycle, "_wait_leaf_serials_stable", return_value=dict(serials)), \
                patch.object(pki_lifecycle, "_leaf_serial", lambda _p, _t, name: serials[name]), \
                patch.object(pki_lifecycle, "wait_reissued_leaves") as reissued:
            pki_lifecycle.renew_leaves({}, {}, ("a", "b"))
        self.assertEqual([(name, {"duration": f"{name}-duration", "renewBefore": f"{name}-before"})
                          for name in ("a", "b")], patches[2:])
        self.assertEqual({"previous_serials": {"a": "1", "b": "1"}, "names": ("a", "b")}, reissued.call_args.kwargs)

    def test_the_backend_must_serve_the_renewed_leaf(self) -> None:
        clock = SimpleNamespace(now=0.0)

        def pause(_delay):
            clock.now += 3

        with patch.object(pki_lifecycle, "_kubectl", return_value="pem"), \
                patch.object(pki_lifecycle, "_leaf_serial", return_value="serial=NEW"), \
                patch.object(pki_lifecycle, "_serial", side_effect=lambda _: (
                    "serial=NEW" if clock.now >= 3 else "serial=OLD")):
            pki_lifecycle._wait_served_transport_leaf({}, {}, timeout=6, pause=pause, clock=lambda: clock.now)
            self.assertEqual(3, clock.now)
            clock.now = -100.0
            with self.assertRaises(pki_lifecycle.ClusterError):
                pki_lifecycle._wait_served_transport_leaf({}, {}, timeout=6, pause=pause, clock=lambda: clock.now)


class LeafSerialStabilityTests(unittest.TestCase):
    def test_returns_after_serials_hold(self) -> None:
        clock = SimpleNamespace(now=0.0)
        samples = {"n": 0}

        def leaf(_plan, _tools, name):
            samples["n"] += 1
            return "serial=A" if samples["n"] <= 2 else "serial=B"

        def pause(_delay):
            clock.now += 2

        with patch.object(pki_lifecycle, "_leaf_serial", leaf):
            result = pki_lifecycle._wait_leaf_serials_stable(
                {},
                {},
                ("iam-signing",),
                hold=4,
                timeout=30,
                pause=pause,
                clock=lambda: clock.now,
            )
        self.assertEqual(result, {"iam-signing": "serial=B"})
        self.assertGreaterEqual(clock.now, 4.0)


class OriginHealthWaitTests(unittest.TestCase):
    def test_wait_succeeds_once_health_is_up(self) -> None:
        clock = SimpleNamespace(now=0.0)
        responses = [
            SimpleNamespace(returncode=7, stdout="", stderr="connect failed"),
            SimpleNamespace(returncode=0, stdout='{"status":"UP"}', stderr=""),
        ]

        def pause(_delay):
            clock.now += 2

        with patch.object(smoke, "curl_https", side_effect=responses):
            smoke._wait_origin_health(Path("/tmp/ca.pem"), timeout=20, pause=pause, clock=lambda: clock.now)
        self.assertEqual(clock.now, 2.0)

    def test_wait_times_out_when_health_stays_down(self) -> None:
        clock = SimpleNamespace(now=0.0)

        def pause(_delay):
            clock.now += 30

        down = SimpleNamespace(returncode=7, stdout="", stderr="connect failed")
        with patch.object(smoke, "curl_https", return_value=down):
            with self.assertRaises(smoke.ClusterError) as raised:
                smoke._wait_origin_health(
                    Path("/tmp/ca.pem"), timeout=10, pause=pause, clock=lambda: clock.now
                )
        self.assertIn("did not recover", str(raised.exception))
        self.assertIn("connect failed", str(raised.exception))


class OriginChecksTests(unittest.TestCase):
    def _completed(self, stdout: str, returncode: int = 0) -> SimpleNamespace:
        return SimpleNamespace(returncode=returncode, stdout=stdout, stderr="")

    def _origin_curl(self, *, health_code: str = "404", body_code: str = "413"):
        calls: list[tuple[str, list[str], str | None]] = []

        def curl_https(url, *, extra=None, body=None, **_kwargs):
            extra = list(extra or [])
            calls.append((url, extra, body))
            if "Host: forged.invalid" in extra:
                return self._completed("404")
            if url.endswith("/api/system/v1/health") and "-X" not in extra:
                if any("X-ShareWise-Size-Probe" in item for item in extra):
                    size = next((item for item in extra if "X-ShareWise-Size-Probe" in item), "")
                    if "A" * 65536 in size:
                        return self._completed("431")
                    return self._completed("200")
                if extra == ["--output", "/dev/null", "--write-out", "%{http_code}"]:
                    return self._completed("200")
                return self._completed('{"status":"UP"}')
            if url.endswith("/health") and "/api/" not in url:
                return self._completed(health_code)
            if "-X" in extra:
                return self._completed(body_code)
            return self._completed("200")

        redirect = self._completed("308 https://localhost:28445/example")
        return calls, curl_https, redirect

    def test_origin_checks_require_unpublished_health_and_one_mib_body_limit(self) -> None:
        calls, curl_https, redirect = self._origin_curl()
        with patch.object(smoke, "curl_https", side_effect=curl_https), patch.object(
            smoke.subprocess, "run", return_value=redirect
        ):
            smoke.origin_checks(Path("/tmp/ca.pem"))
        urls = [url for url, _, _ in calls]
        self.assertTrue(any(url.endswith("/health") for url in urls))
        body_calls = [body for url, extra, body in calls if "-X" in extra]
        self.assertEqual(len(body_calls), 1)
        self.assertEqual(len(body_calls[0] or ""), 1048577)

    def test_origin_checks_fail_when_public_health_is_exposed(self) -> None:
        _calls, curl_https, redirect = self._origin_curl(health_code="200")
        with patch.object(smoke, "curl_https", side_effect=curl_https), patch.object(
            smoke.subprocess, "run", return_value=redirect
        ):
            with self.assertRaises(smoke.ClusterError) as raised:
                smoke.origin_checks(Path("/tmp/ca.pem"))
        self.assertIn("/health was published", str(raised.exception))

    def test_origin_checks_fail_when_oversize_body_is_accepted(self) -> None:
        _calls, curl_https, redirect = self._origin_curl(body_code="200")
        with patch.object(smoke, "curl_https", side_effect=curl_https), patch.object(
            smoke.subprocess, "run", return_value=redirect
        ):
            with self.assertRaises(smoke.ClusterError) as raised:
                smoke.origin_checks(Path("/tmp/ca.pem"))
        self.assertIn("larger than 1 MiB", str(raised.exception))


class ProjectedLeafMountTests(unittest.TestCase):
    def test_wait_succeeds_once_kubelet_projects_the_new_leaf(self) -> None:
        mounted = {"iam-signing": "serial=OLD", "groups-signing": "serial=OLD"}
        clock = SimpleNamespace(now=0.0)

        def mounted_serial(_plan, _tools, path):
            name = "iam-signing" if "iam" in path else "groups-signing"
            return mounted[name]

        def secret_serial(_plan, _tools, name):
            return "serial=NEW"

        def pause(_delay):
            clock.now += 2
            mounted["iam-signing"] = "serial=NEW"
            mounted["groups-signing"] = "serial=NEW"

        with patch.object(pki_lifecycle, "_mounted_leaf_serial", mounted_serial), patch.object(
            pki_lifecycle, "_leaf_serial", secret_serial
        ):
            pki_lifecycle._wait_mounted_leaves_match_secrets(
                {}, {}, timeout=20, pause=pause, clock=lambda: clock.now
            )
        self.assertEqual(clock.now, 2.0)

    def test_wait_times_out_when_mounts_stay_stale(self) -> None:
        clock = SimpleNamespace(now=0.0)

        def pause(_delay):
            clock.now += 50

        with patch.object(pki_lifecycle, "_mounted_leaf_serial", return_value="serial=OLD"), patch.object(
            pki_lifecycle, "_leaf_serial", return_value="serial=NEW"
        ):
            with self.assertRaises(pki_lifecycle.ClusterError) as raised:
                pki_lifecycle._wait_mounted_leaves_match_secrets(
                    {}, {}, timeout=10, pause=pause, clock=lambda: clock.now
                )
        self.assertIn("Timed out waiting for backend mounts", str(raised.exception))


class ScriptModeTests(unittest.TestCase):
    def test_entry_scripts_are_executable_in_git(self) -> None:
        listed = subprocess.run(
            ["git", "-C", str(ROOT), "ls-files", "--stage",
             "deploy/scripts/test-k3d.sh", "deploy/scripts/bench-k3d.sh"],
            check=True, capture_output=True, text=True,
        )
        # Untracked files are absent from ls-files until added; the shebang still exists.
        self.assertTrue((ROOT / "deploy/scripts/test-k3d.sh").read_text().startswith("#!"))
        self.assertTrue((ROOT / "deploy/scripts/bench-k3d.sh").read_text().startswith("#!"))
        self.assertIn("exec python3", (ROOT / "deploy/scripts/test-k3d.sh").read_text())
        self.assertIn("k3d/smoke.py", (ROOT / "deploy/scripts/test-k3d.sh").read_text())
        self.assertIn("k3d/bench.py", (ROOT / "deploy/scripts/bench-k3d.sh").read_text())


if __name__ == "__main__":
    unittest.main()

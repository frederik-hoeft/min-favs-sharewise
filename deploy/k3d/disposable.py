#!/usr/bin/env python3
"""Deploy and tear down a disposable ShareWise namespace on the local k3d cluster.

Smoke and benchmark share this origin. Occupancy is the disposable namespaces:
a retained or concurrent run is refused rather than overwritten. Workload
manifests live under deploy/k3d/origin, outside the shared D7 tree.
"""

from __future__ import annotations

import re
import shutil
import subprocess
import sys
import time
import uuid
from collections.abc import Mapping, Sequence
from pathlib import Path

_K3D = Path(__file__).resolve().parent
if str(_K3D) not in sys.path:
    sys.path.insert(0, str(_K3D))

from appstate import require_developer_tls  # noqa: E402
from runtime import (  # noqa: E402
    ClusterError,
    Execute,
    _kubectl,
    _require_ok,
    execute,
    inspect_namespaced,
    invoke,
    progress,
    remove_image_tags,
    require_docker_socket,
    require_tool_versions,
    unique_image_refs,
)
from launch import (  # noqa: E402
    DISPOSABLE_CLIENT_NAMESPACE,
    DISPOSABLE_NAMESPACE,
    IMAGE_REGISTRY,
    plan as launch_plan,
)


def compatible_sut(checkout: Path) -> None:
    """Refuse a checkout that cannot supply the k3d disposable workload tree."""
    required = (
        checkout / "deploy" / "cluster" / "base" / "kustomization.yaml",
        checkout / "deploy" / "k3d" / "origin" / "kustomization.yaml",
        checkout / "deploy" / "k3d" / "cluster.py",
        checkout / "deploy" / "k3d" / "traefik-disposable-ports.yaml",
        checkout / "deploy" / "scripts" / "generate-assets.sh",
    )
    missing = [str(path) for path in required if not path.is_file()]
    if missing:
        raise ClusterError(
            "System-under-test checkout is not compatible with the k3d origin; "
            "missing " + ", ".join(missing)
        )


def occupied_namespaces(
    plan: Mapping[str, object],
    tools: Mapping[str, str],
    run: Execute,
) -> list[str]:
    found: list[str] = []
    for namespace in (DISPOSABLE_NAMESPACE, DISPOSABLE_CLIENT_NAMESPACE):
        if inspect_namespaced(plan, tools, run, "namespace", namespace, None):
            found.append(namespace)
    return found


def _claim_disposable_namespaces(
    plan: Mapping[str, object],
    tools: Mapping[str, str],
    run: Execute,
) -> None:
    """Create disposable namespaces before touching shared run files."""
    harness = Path(str(plan.get("harness") or plan["checkout"]))
    origin = harness / "deploy" / "k3d" / "origin"
    created: list[str] = []
    try:
        for name, manifest in (
            (DISPOSABLE_NAMESPACE, origin / "namespace.yaml"),
            (DISPOSABLE_CLIENT_NAMESPACE, origin / "client-namespace.yaml"),
        ):
            _create_namespace(plan, tools, run, manifest)
            created.append(name)
    except BaseException:
        for name in created:
            run([
                tools["kubectl"],
                "--kubeconfig",
                str(plan["kubeconfig"]),
                "delete",
                "namespace",
                name,
                "--ignore-not-found=true",
                "--wait=true",
            ])
        raise


def record_run_identity(plan: Mapping[str, object], tag: str) -> Path:
    """Remember the unique tag before any image build so teardown can reclaim it."""
    dest = Path(str(plan["state_dir"])) / "runs" / tag
    dest.mkdir(parents=True, exist_ok=True)
    if isinstance(plan, dict):
        plan["image_tag"] = tag
        plan["disposable_overlay"] = str(dest)
    return dest


def claim_disposable_origin(
    plan: Mapping[str, object],
    *,
    environ: Mapping[str, str],
    run: Execute = execute,
    tag: str | None = None,
) -> str:
    """Acquire disposable namespaces and record the run tag before provisioning."""
    tools = require_tool_versions(plan, environ, run)
    refuse_if_occupied(plan, tools, run)
    applied_tag = tag or f"smoke-{uuid.uuid4().hex[:12]}"
    _claim_disposable_namespaces(plan, tools, run)
    try:
        record_run_identity(plan, applied_tag)
        return applied_tag
    except ClusterError:
        raise
    except BaseException as error:
        raise ClusterError(
            str(error) or "interrupted after claiming disposable namespaces",
            claimed=True,
        ) from error


def overlay_dir(plan: Mapping[str, object], tag: str) -> Path:
    stored = plan.get("disposable_overlay")
    if stored:
        return Path(str(stored))
    return Path(str(plan["state_dir"])) / "runs" / tag


def _create_namespace(
    plan: Mapping[str, object],
    tools: Mapping[str, str],
    run: Execute,
    manifest: Path,
) -> None:
    result = run([
        tools["kubectl"],
        "--kubeconfig",
        str(plan["kubeconfig"]),
        "create",
        "-f",
        str(manifest),
    ])
    if result.returncode == 0:
        return
    detail = (result.stderr or result.stdout).strip()
    if "already exists" in detail.lower():
        raise ClusterError(
            "Refusing overlapping disposable deployment: namespace already occupies "
            "the k3d smoke origin. Tear it down or wait for the owning run to finish."
        )
    raise ClusterError(f"create namespace failed: {detail}")


def _wait_pods_gone(
    plan: Mapping[str, object],
    tools: Mapping[str, str],
    run: Execute,
    namespace: str,
    label: str,
    timeout_seconds: int,
) -> None:
    deadline = time.monotonic() + timeout_seconds
    while time.monotonic() < deadline:
        listed = run([
            tools["kubectl"],
            "--kubeconfig",
            str(plan["kubeconfig"]),
            "get",
            "pods",
            "-n",
            namespace,
            "-l",
            label,
            "-o",
            "name",
        ])
        if listed.returncode == 0 and not (listed.stdout or "").strip():
            return
        time.sleep(2)
    raise ClusterError(f"Timed out waiting for {label} pods to leave {namespace}")


def refuse_if_occupied(
    plan: Mapping[str, object],
    tools: Mapping[str, str],
    run: Execute,
) -> None:
    present = occupied_namespaces(plan, tools, run)
    if present:
        joined = ", ".join(present)
        raise ClusterError(
            f"Refusing overlapping disposable deployment: namespace {joined} "
            "already occupies the k3d smoke origin. Tear it down or wait for "
            "the owning run to finish."
        )


def developer_fingerprint(
    plan: Mapping[str, object],
    tools: Mapping[str, str],
    run: Execute,
) -> str:
    ns = str(plan["developer_namespace"])
    names = _kubectl(plan, tools, run, ["get", "deploy,pvc,configmap,secret", "-n", ns, "-o", "name"])
    image = _kubectl(
        plan,
        tools,
        run,
        ["get", "deploy", "backend", "-n", ns, "-o", "jsonpath={.spec.template.spec.containers[0].image}"],
    )
    return names + "\n" + image


def origin_plan(*, harness: Path, sut: Path) -> dict[str, object]:
    """Workload and images come from the SUT; kubeconfig stays on the running cluster."""
    compatible_sut(sut)
    document = launch_plan("up", checkout=sut)
    harness_state = launch_plan("status", checkout=harness)
    document["kubeconfig"] = harness_state["kubeconfig"]
    document["state_dir"] = harness_state["state_dir"]
    document["cluster"] = harness_state["cluster"]
    document["harness"] = str(harness.resolve())
    return document


def build_disposable_images(
    plan: Mapping[str, object],
    tools: Mapping[str, str],
    run: Execute,
    tag: str,
) -> None:
    images = plan["images"]
    if not isinstance(images, list):
        raise ClusterError("Launch plan is missing images")
    for image in images:
        if not isinstance(image, Mapping):
            raise ClusterError("Launch plan image entry is invalid")
        name = str(image["name"])
        if name.startswith("probe-"):
            continue
        unique = f"{IMAGE_REGISTRY}/{name}:{tag}"
        staged = f"{unique}-staged"
        build_cmd = [
            tools["docker"],
            "build",
            "--pull=false",
            "-f",
            str(image["dockerfile_path"]),
            "-t",
            staged,
        ]
        target = image.get("target")
        if target:
            build_cmd.extend(["--target", str(target)])
        build_cmd.append(str(image["context_path"]))
        progress(f"Building {name}")
        result = invoke(run, build_cmd, stream=True)
        if result.returncode != 0:
            detail = (result.stderr or result.stdout).strip() or "docker build failed"
            raise ClusterError(f"Refusing to deploy {name}: build failed ({detail})")
        _require_ok(run([tools["docker"], "tag", staged, unique]), f"docker tag {unique}")


def _render_overlay(checkout: Path, dest: Path, tag: str) -> Path:
    if dest.exists():
        shutil.rmtree(dest)
    shutil.copytree(checkout / "deploy" / "k3d" / "origin", dest)
    shutil.copytree(checkout / "deploy" / "cluster" / "base", dest / "base")
    kustomization = dest / "kustomization.yaml"
    text = kustomization.read_text(encoding="utf-8")
    text = text.replace("../../cluster/base/", "base/")
    text = text.replace("newTag: dev", f"newTag: {tag}")
    kustomization.write_text(text, encoding="utf-8")
    return dest


def _ensure_disposable_secrets(
    plan: Mapping[str, object],
    tools: Mapping[str, str],
    run: Execute,
    namespace: str,
) -> Path:
    checkout = Path(str(plan["checkout"]))
    state = Path(str(plan["state_dir"]))
    developer_assets = state / "assets"
    generate = checkout / "deploy" / "scripts" / "generate-assets.sh"
    require_developer_tls(developer_assets, str(plan["application_host"]))
    smoke_assets = state / "smoke-assets"
    if smoke_assets.exists():
        shutil.rmtree(smoke_assets)
    smoke_assets.mkdir(parents=True, exist_ok=True)
    _require_ok(
        run(["bash", str(generate), str(smoke_assets), str(plan["application_host"])]),
        "generate-assets disposable database",
    )
    kube = ["--kubeconfig", str(plan["kubeconfig"])]
    _require_ok(
        run([
            tools["kubectl"], *kube, "create", "secret", "generic", "sharewise-db-postgres",
            "-n", namespace,
            "--from-file", str(smoke_assets / "secrets" / "postgres_admin_password"),
            "--from-file", str(smoke_assets / "secrets" / "sharewise.database.app-password"),
            "--from-file", str(smoke_assets / "secrets" / "sharewise.database.migrator-password"),
        ]),
        "create disposable sharewise-db-postgres",
    )
    _require_ok(
        run([
            tools["kubectl"], *kube, "create", "secret", "generic", "sharewise-db-backend",
            "-n", namespace,
            "--from-file", str(smoke_assets / "secrets" / "sharewise.database.app-password"),
            "--from-file", str(smoke_assets / "secrets" / "sharewise.database.migrator-password"),
        ]),
        "create disposable sharewise-db-backend",
    )
    _require_ok(
        run([
            tools["kubectl"], *kube, "create", "secret", "tls", "sharewise-tls",
            "-n", namespace,
            "--cert", str(developer_assets / "tls" / "fullchain.pem"),
            "--key", str(developer_assets / "tls" / "privkey.pem"),
        ]),
        "create disposable sharewise-tls",
    )
    return developer_assets / "tls" / "fullchain.pem"


def deploy(
    plan: Mapping[str, object],
    *,
    environ: Mapping[str, str],
    run: Execute = execute,
    tag: str | None = None,
    claimed: bool = False,
) -> str:
    """Create a fresh disposable stack. Returns the image tag applied."""
    compatible_sut(Path(str(plan["checkout"])))
    require_docker_socket(environ)
    tools = require_tool_versions(plan, environ, run)
    kubeconfig = Path(str(plan["kubeconfig"]))
    if not kubeconfig.is_file():
        raise ClusterError(
            f"Missing kubeconfig {kubeconfig}. Create the development cluster with k3d.sh up first."
        )
    owned = claimed
    if claimed:
        applied_tag = str(plan.get("image_tag") or tag or "")
        if not applied_tag:
            raise ClusterError("claimed deploy requires a recorded image_tag")
    else:
        applied_tag = claim_disposable_origin(plan, environ=environ, run=run, tag=tag)
        owned = True
    progress(f"Deploying disposable namespace {DISPOSABLE_NAMESPACE} ({applied_tag})")
    try:
        require_developer_tls(
            Path(str(plan["state_dir"])) / "assets",
            str(plan["application_host"]),
        )
        build_disposable_images(plan, tools, run, applied_tag)
        overlay = _render_overlay(
            Path(str(plan["checkout"])),
            overlay_dir(plan, applied_tag),
            applied_tag,
        )
        if isinstance(plan, dict):
            plan["disposable_overlay"] = str(overlay)
        _kubectl(plan, tools, run, ["apply", "-f", str(overlay / "client-networkpolicy.yaml")])
        _ensure_disposable_secrets(plan, tools, run, DISPOSABLE_NAMESPACE)
        progress("Applying disposable workloads")
        _kubectl(plan, tools, run, ["apply", "-k", str(overlay)])
        for job in ("iam-key-init", "groups-key-init"):
            _kubectl(
                plan,
                tools,
                run,
                ["wait", "--for=condition=complete", f"job/{job}", "-n", DISPOSABLE_NAMESPACE, "--timeout=180s"],
            )
        for name in ("postgres", "backend", "frontend"):
            _kubectl(
                plan,
                tools,
                run,
                ["rollout", "status", f"deployment/{name}", "-n", DISPOSABLE_NAMESPACE, "--timeout=300s"],
            )
        _require_ok(
            run([
                tools["kubectl"],
                "--kubeconfig",
                str(plan["kubeconfig"]),
                "create",
                "configmap",
                "sharewise-ready",
                "-n",
                DISPOSABLE_NAMESPACE,
                "--from-literal=initialized=true",
            ]),
            "create disposable sharewise-ready",
        )
        _require_ok(
            run([
                tools["kubectl"],
                "--kubeconfig",
                str(plan["kubeconfig"]),
                "patch",
                "configmap",
                "sharewise-init",
                "-n",
                DISPOSABLE_NAMESPACE,
                "-p",
                '{"data":{"key-mode":"require-existing"}}',
            ]),
            "patch disposable sharewise-init",
        )
        return applied_tag
    except ClusterError as error:
        if owned and not error.claimed:
            raise ClusterError(str(error), claimed=True) from error
        raise
    except Exception as error:
        if owned:
            raise ClusterError(str(error), claimed=True) from error
        raise


def delete_bench_job(
    plan: Mapping[str, object],
    *,
    environ: Mapping[str, str],
    run: Execute = execute,
) -> None:
    tools = require_tool_versions(plan, environ, run)
    result = run([
        tools["kubectl"],
        "--kubeconfig",
        str(plan["kubeconfig"]),
        "delete",
        "job",
        "bench-client",
        "-n",
        DISPOSABLE_CLIENT_NAMESPACE,
        "--ignore-not-found=true",
        "--wait=true",
    ])
    if result.returncode != 0:
        raise ClusterError(
            "Failed to remove the benchmark client Job: "
            f"{(result.stderr or result.stdout).strip()}"
        )


def teardown(
    plan: Mapping[str, object],
    *,
    environ: Mapping[str, str],
    run: Execute = execute,
) -> None:
    tools = require_tool_versions(plan, environ, run)
    for namespace in (DISPOSABLE_CLIENT_NAMESPACE, DISPOSABLE_NAMESPACE):
        result = run([
            tools["kubectl"],
            "--kubeconfig",
            str(plan["kubeconfig"]),
            "delete",
            "namespace",
            namespace,
            "--ignore-not-found=true",
            "--wait=true",
            "--timeout=180s",
        ])
        if result.returncode != 0:
            raise ClusterError(
                f"Failed to remove disposable namespace {namespace}: "
                f"{(result.stderr or result.stdout).strip()}"
            )
    tag = str(plan.get("image_tag") or "")
    if tag:
        registry = IMAGE_REGISTRY
        extra = (
            f"{registry}/backend:{tag}-fixture",
            f"{registry}/frontend-e2e:{tag}",
            f"{registry}/bench-client:{tag}",
        )
        remove_image_tags(tools, run, unique_image_refs(plan, tag, extra=extra))


def kubectl_exec(
    plan: Mapping[str, object],
    tools: Mapping[str, str],
    run: Execute,
    namespace: str,
    target: str,
    args: Sequence[str],
    *,
    input_body: str | None = None,
) -> str:
    command = [
        tools["kubectl"],
        "--kubeconfig",
        str(plan["kubeconfig"]),
        "exec",
        *(["-i"] if input_body is not None else []),
        target,
        "-n",
        namespace,
        "--",
        *args,
    ]
    if input_body is None:
        return _require_ok(run(command), "kubectl exec")
    completed = subprocess.run(
        list(command), input=input_body, text=True, capture_output=True, check=False,
    )
    return _require_ok(completed, "kubectl exec")


def export_iam_public_key(
    plan: Mapping[str, object],
    tools: Mapping[str, str],
    run: Execute,
) -> str:
    pem = _kubectl(
        plan,
        tools,
        run,
        [
            "exec",
            "deploy/backend",
            "-n",
            DISPOSABLE_NAMESPACE,
            "--",
            "cat",
            "/run/iam/public/ca.pem",
        ],
    )
    if "-----BEGIN CERTIFICATE-----" not in pem:
        raise ClusterError("IAM trust-anchor export returned no PEM certificate")
    return pem


def apply_fixture(
    plan: Mapping[str, object],
    *,
    environ: Mapping[str, str],
    tag: str,
    run: Execute = execute,
) -> None:
    checkout = Path(str(plan["checkout"]))
    tools = require_tool_versions(plan, environ, run)
    progress("Replacing disposable backend with the private fixture")
    _kubectl(
        plan,
        tools,
        run,
        ["scale", "deployment/backend", "-n", DISPOSABLE_NAMESPACE, "--replicas=0"],
    )
    _wait_pods_gone(
        plan, tools, run, DISPOSABLE_NAMESPACE, "app.kubernetes.io/name=backend", 120,
    )
    backend_dockerfile = checkout / "src" / "backend" / "sharewise" / "Dockerfile"
    fixture_image = f"{IMAGE_REGISTRY}/backend:{tag}-fixture"
    build = run([
        tools["docker"],
        "build",
        "--pull=false",
        "-f",
        str(backend_dockerfile),
        "--target",
        "authorization-smoke",
        "-t",
        fixture_image,
        str(checkout / "src" / "backend" / "sharewise"),
    ])
    if build.returncode != 0:
        detail = (build.stderr or build.stdout).strip() or "docker build failed"
        raise ClusterError(f"Refusing fixture deploy: authorization-smoke build failed ({detail})")
    overlay = overlay_dir(plan, tag)
    fixture = (overlay / "fixture-backend.yaml").read_text(encoding="utf-8")
    fixture = fixture.replace("dev.sharewise.local/backend:dev", fixture_image)
    fixture = fixture.replace("dev.sharewise.local/iam-key-init:dev", f"{IMAGE_REGISTRY}/iam-key-init:{tag}")
    rendered = overlay / "fixture-backend.rendered.yaml"
    rendered.write_text(fixture, encoding="utf-8")
    _kubectl(plan, tools, run, ["apply", "-f", str(rendered)])
    _kubectl(plan, tools, run, ["apply", "-f", str(overlay / "fixture-ingress.yaml")])
    _kubectl(
        plan,
        tools,
        run,
        ["rollout", "status", "deployment/backend-fixture", "-n", DISPOSABLE_NAMESPACE, "--timeout=300s"],
    )


def run_e2e_job(
    plan: Mapping[str, object],
    *,
    environ: Mapping[str, str],
    tag: str,
    ca_file: Path,
    run: Execute = execute,
) -> None:
    checkout = Path(str(plan["checkout"]))
    tools = require_tool_versions(plan, environ, run)
    progress("Building and running the in-cluster frontend e2e job")
    e2e_image = f"{IMAGE_REGISTRY}/frontend-e2e:{tag}"
    build = run([
        tools["docker"],
        "build",
        "--pull=false",
        "-f",
        str(checkout / "src" / "frontend" / "Dockerfile.e2e"),
        "--target",
        "e2e-runner",
        "-t",
        e2e_image,
        str(checkout / "src" / "frontend"),
    ])
    if build.returncode != 0:
        detail = (build.stderr or build.stdout).strip() or "docker build failed"
        raise ClusterError(f"Refusing fixture e2e: frontend-e2e build failed ({detail})")
    if re.search(r"-----BEGIN .*PRIVATE KEY-----", ca_file.read_text(encoding="utf-8")):
        raise ClusterError("Refusing to send private key material to the frontend E2E runner")
    kube = ["--kubeconfig", str(plan["kubeconfig"])]
    run([
        tools["kubectl"], *kube, "delete", "secret", "sharewise-e2e-ca",
        "-n", DISPOSABLE_CLIENT_NAMESPACE, "--ignore-not-found=true",
    ])
    _require_ok(
        run([
            tools["kubectl"], *kube, "create", "secret", "generic", "sharewise-e2e-ca",
            "-n", DISPOSABLE_CLIENT_NAMESPACE,
            "--from-file", f"ca.pem={ca_file}",
        ]),
        "create e2e CA secret",
    )
    overlay = overlay_dir(plan, tag)
    job_text = (overlay / "e2e-job.yaml").read_text(encoding="utf-8")
    job_text = job_text.replace("dev.sharewise.local/frontend-e2e:dev", e2e_image)
    rendered = overlay / "e2e-job.rendered.yaml"
    rendered.write_text(job_text, encoding="utf-8")
    run([
        tools["kubectl"], *kube, "delete", "job", "frontend-e2e",
        "-n", DISPOSABLE_CLIENT_NAMESPACE, "--ignore-not-found=true", "--wait=true",
    ])
    _kubectl(plan, tools, run, ["apply", "-f", str(rendered)])
    _wait_job(plan, tools, run, "frontend-e2e", DISPOSABLE_CLIENT_NAMESPACE, 300)


def run_bench_job(
    plan: Mapping[str, object],
    *,
    environ: Mapping[str, str],
    tag: str,
    extra_env: Mapping[str, str],
    report_file: Path,
    timeout_seconds: int,
    client_dir: Path,
    run: Execute = execute,
) -> None:
    tools = require_tool_versions(plan, environ, run)
    progress("Building the benchmark client")
    image = f"{IMAGE_REGISTRY}/bench-client:{tag}"
    build = run([
        tools["docker"],
        "build",
        "--pull=false",
        "-f",
        str(client_dir / "Dockerfile"),
        "-t",
        image,
        str(client_dir),
    ])
    if build.returncode != 0:
        detail = (build.stderr or build.stdout).strip() or "docker build failed"
        raise ClusterError(f"Refusing benchmark client build: {detail}")
    harness = Path(str(plan.get("harness") or plan["checkout"]))
    template = harness / "deploy" / "k3d" / "origin" / "bench-job.yaml"
    if not template.is_file():
        raise ClusterError(f"Harness benchmark job template is missing: {template}")
    job_text = template.read_text(encoding="utf-8")
    job_text = job_text.replace("dev.sharewise.local/bench-client:dev", image)
    job_text = job_text.replace("activeDeadlineSeconds: 3600", f"activeDeadlineSeconds: {timeout_seconds}")
    env_lines = ["            # extra-env"]
    for key, value in extra_env.items():
        env_lines.append(f"            - name: {key}\n              value: {json_escape(value)}")
    if "# extra-env" not in job_text:
        raise ClusterError("Benchmark job template is missing the extra-env marker")
    job_text = job_text.replace("            # extra-env", "\n".join(env_lines), 1)
    overlay = overlay_dir(plan, tag)
    overlay.mkdir(parents=True, exist_ok=True)
    rendered = overlay / "bench-job.rendered.yaml"
    rendered.write_text(job_text, encoding="utf-8")
    kube = ["--kubeconfig", str(plan["kubeconfig"])]
    ca_file = Path(str(plan["state_dir"])) / "assets" / "tls" / "fullchain.pem"
    if not ca_file.is_file():
        raise ClusterError(f"Missing TLS certificate for the benchmark client: {ca_file}")
    if re.search(r"-----BEGIN .*PRIVATE KEY-----", ca_file.read_text(encoding="utf-8")):
        raise ClusterError("Refusing to send private key material to the benchmark client")
    run([
        tools["kubectl"], *kube, "delete", "secret", "sharewise-bench-ca",
        "-n", DISPOSABLE_CLIENT_NAMESPACE, "--ignore-not-found=true",
    ])
    _require_ok(
        run([
            tools["kubectl"], *kube, "create", "secret", "generic", "sharewise-bench-ca",
            "-n", DISPOSABLE_CLIENT_NAMESPACE,
            "--from-file", f"ca.pem={ca_file}",
        ]),
        "create benchmark CA secret",
    )
    run([
        tools["kubectl"], *kube, "delete", "job", "bench-client",
        "-n", DISPOSABLE_CLIENT_NAMESPACE, "--ignore-not-found=true", "--wait=true",
    ])
    progress("Waiting for the benchmark client to finish")
    _kubectl(plan, tools, run, ["apply", "-f", str(rendered)])
    pod = _wait_file_in_pod(
        plan,
        tools,
        run,
        namespace=DISPOSABLE_CLIENT_NAMESPACE,
        label="job-name=bench-client",
        path="/out/exit-code",
        timeout_seconds=timeout_seconds,
    )
    report_file.parent.mkdir(parents=True, exist_ok=True)
    copied = run([
        tools["kubectl"], *kube, "cp",
        f"{DISPOSABLE_CLIENT_NAMESPACE}/{pod}:/out/result.json",
        str(report_file),
    ])
    exit_code = run([
        tools["kubectl"], *kube, "exec", pod, "-n", DISPOSABLE_CLIENT_NAMESPACE,
        "--", "cat", "/out/exit-code",
    ])
    status = (exit_code.stdout or "").strip()
    if status != "0":
        if copied.returncode != 0:
            raise ClusterError(
                f"Benchmark client exited {status or 'without a status'} "
                f"and the diagnostic report could not be copied"
            )
        raise ClusterError(
            f"Benchmark client exited {status or 'without a status'}"
        )
    _require_ok(copied, "copy benchmark report")


def retire_existing_report(report_file: Path) -> None:
    """Move a previous result aside so a failed run cannot keep a green report."""
    if report_file.exists():
        report_file.replace(report_file.with_name(report_file.name + ".stale"))


def json_escape(value: str) -> str:
    return '"' + value.replace("\\", "\\\\").replace('"', '\\"') + '"'


def _wait_job(
    plan: Mapping[str, object],
    tools: Mapping[str, str],
    run: Execute,
    name: str,
    namespace: str,
    timeout_seconds: int,
) -> None:
    deadline = time.monotonic() + timeout_seconds
    while time.monotonic() < deadline:
        succeeded = run([
            tools["kubectl"],
            "--kubeconfig",
            str(plan["kubeconfig"]),
            "get",
            "job",
            name,
            "-n",
            namespace,
            "-o",
            "jsonpath={.status.succeeded}",
        ])
        failed = run([
            tools["kubectl"],
            "--kubeconfig",
            str(plan["kubeconfig"]),
            "get",
            "job",
            name,
            "-n",
            namespace,
            "-o",
            "jsonpath={.status.failed}",
        ])
        if (succeeded.stdout or "").strip() not in {"", "0"}:
            return
        if (failed.stdout or "").strip() not in {"", "0"}:
            logs = run([
                tools["kubectl"],
                "--kubeconfig",
                str(plan["kubeconfig"]),
                "logs",
                "-n",
                namespace,
                "-l",
                f"job-name={name}",
                "--tail=80",
            ])
            detail = (logs.stdout or logs.stderr or "").strip()
            raise ClusterError(f"Job {name} failed" + (f": {detail[-2000:]}" if detail else ""))
        time.sleep(2)
    raise ClusterError(f"Timed out waiting for job {name}")


def _wait_file_in_pod(
    plan: Mapping[str, object],
    tools: Mapping[str, str],
    run: Execute,
    *,
    namespace: str,
    label: str,
    path: str,
    timeout_seconds: int,
) -> str:
    deadline = time.monotonic() + timeout_seconds
    pod = ""
    while time.monotonic() < deadline:
        listed = run([
            tools["kubectl"],
            "--kubeconfig",
            str(plan["kubeconfig"]),
            "get",
            "pods",
            "-n",
            namespace,
            "-l",
            label,
            "-o",
            "jsonpath={.items[0].metadata.name}",
        ])
        pod = (listed.stdout or "").strip()
        if pod:
            phase = run([
                tools["kubectl"],
                "--kubeconfig",
                str(plan["kubeconfig"]),
                "get",
                "pod",
                pod,
                "-n",
                namespace,
                "-o",
                "jsonpath={.status.phase}",
            ])
            if (phase.stdout or "").strip() == "Failed":
                present = run([
                    tools["kubectl"],
                    "--kubeconfig",
                    str(plan["kubeconfig"]),
                    "exec",
                    pod,
                    "-n",
                    namespace,
                    "--",
                    "test",
                    "-s",
                    path,
                ])
                if present.returncode == 0:
                    return pod
                logs = run([
                    tools["kubectl"],
                    "--kubeconfig",
                    str(plan["kubeconfig"]),
                    "logs",
                    pod,
                    "-n",
                    namespace,
                    "--tail=80",
                ])
                raise ClusterError(
                    f"Pod {pod} failed: {(logs.stdout or logs.stderr or '').strip()[-2000:]}"
                )
            present = run([
                tools["kubectl"],
                "--kubeconfig",
                str(plan["kubeconfig"]),
                "exec",
                pod,
                "-n",
                namespace,
                "--",
                "test",
                "-s",
                path,
            ])
            if present.returncode == 0:
                return pod
        time.sleep(2)
    raise ClusterError(f"Timed out waiting for {path} in {label}")


def tools_for(
    plan: Mapping[str, object],
    environ: Mapping[str, str],
    run: Execute = execute,
) -> dict[str, str]:
    return require_tool_versions(plan, environ, run)


def up_plan(checkout: Path) -> dict[str, object]:
    return launch_plan("up", checkout=checkout)

"""Install the cluster monitoring stack from the infrastructure checkout.

Local k3d uses Helm against the pinned kube-prometheus-stack chart and the
shared values file. Flux applies the same chart through HelmRelease on
staging. A monitoring failure is reported and does not roll back the
application workloads.
"""

from __future__ import annotations

import base64
import hashlib
import json
import re
import shutil
import sys
from collections.abc import Mapping
from pathlib import Path
from subprocess import TimeoutExpired

_K3D = Path(__file__).resolve().parent
if str(_K3D) not in sys.path:
    sys.path.insert(0, str(_K3D))

from infra import cluster_dir  # noqa: E402
from runtime import (  # noqa: E402
    ClusterError,
    Execute,
    _kubectl,
    _require_ok,
    inspect_namespaced,
    invoke,
    progress,
)

_CHART_PIN_KEYS = (
    "KUBE_PROMETHEUS_STACK_CHART",
    "KUBE_PROMETHEUS_STACK_VERSION",
    "KUBE_PROMETHEUS_STACK_REPO",
    "KUBE_PROMETHEUS_STACK_SHA256",
)

MONITORING_NAMESPACE = "monitoring"
RELEASE_NAME = "kube-prometheus-stack"
GRAFANA_SECRET = "kube-prometheus-stack-grafana"
CHART_ENV = Path("monitoring") / "chart.env"
VALUES_FILE = Path("monitoring") / "stack" / "values.yaml"
POLICIES_KUSTOMIZATION = Path("monitoring") / "policies"
CONFIG_KUSTOMIZATION = Path("monitoring") / "config"
PODMONITOR_CRD = "podmonitors.monitoring.coreos.com"
MONITORING_OPERATIONAL_ERRORS = (ClusterError, OSError, TimeoutExpired)


def helm_bin(environ: Mapping[str, str]) -> str:
    override = environ.get("HELM_BIN")
    if override:
        path = Path(override)
        if not path.is_file():
            raise ClusterError(f"HELM_BIN is not an executable file: {override}")
        return override
    found = shutil.which("helm")
    if not found:
        raise ClusterError("Missing helm on PATH")
    return found


def load_chart_pin(cluster: Path) -> dict[str, str]:
    path = cluster / CHART_ENV
    if not path.is_file():
        raise ClusterError(f"Monitoring chart pin not found: {path}")
    values: dict[str, str] = {}
    for line in path.read_text(encoding="utf-8").splitlines():
        stripped = line.strip()
        if not stripped or stripped.startswith("#"):
            continue
        if "=" not in stripped:
            raise ClusterError(f"Invalid monitoring chart pin line: {stripped}")
        key, value = stripped.split("=", 1)
        if not re.fullmatch(r"[A-Z][A-Z0-9_]*", key):
            raise ClusterError(f"Invalid monitoring chart pin key: {key}")
        if any(marker in value for marker in ("$", "`")):
            raise ClusterError(f"Monitoring chart pin values must be literals: {key}")
        if key in values:
            raise ClusterError(f"Duplicate monitoring chart pin key: {key}")
        values[key] = value
    for key in _CHART_PIN_KEYS:
        if key not in values or not values[key]:
            raise ClusterError(f"Missing monitoring chart pin key: {key}")
    digest = values["KUBE_PROMETHEUS_STACK_SHA256"]
    if not re.fullmatch(r"[0-9a-f]{64}", digest):
        raise ClusterError("Monitoring chart pin sha256 must be 64 lowercase hex digits")
    return values


def _cached_chart(
    plan: Mapping[str, object],
    pin: Mapping[str, str],
    helm: str,
    run: Execute,
) -> Path:
    version = pin["KUBE_PROMETHEUS_STACK_VERSION"]
    chart = pin["KUBE_PROMETHEUS_STACK_CHART"]
    cache = Path(str(plan["state_dir"])) / "cache"
    cache.mkdir(parents=True, exist_ok=True)
    tarball = cache / f"{chart}-{version}.tgz"
    expected = pin["KUBE_PROMETHEUS_STACK_SHA256"]
    if tarball.is_file():
        digest = hashlib.sha256(tarball.read_bytes()).hexdigest()
        if digest == expected:
            return tarball
        tarball.unlink()
    progress(f"Fetching {chart} {version}")
    _require_ok(
        invoke(
            run,
            [
                helm,
                "pull",
                chart,
                "--repo",
                pin["KUBE_PROMETHEUS_STACK_REPO"],
                "--version",
                version,
                "--destination",
                str(cache),
            ],
            stream=True,
        ),
        "helm pull kube-prometheus-stack",
    )
    if not tarball.is_file():
        raise ClusterError(f"helm pull did not write {tarball}")
    digest = hashlib.sha256(tarball.read_bytes()).hexdigest()
    if digest != expected:
        tarball.unlink(missing_ok=True)
        raise ClusterError(
            f"{chart} {version} sha256 {digest} does not match pin {expected}"
        )
    return tarball


def _helm_release_status(
    plan: Mapping[str, object],
    helm: str,
    run: Execute,
) -> str:
    result = run(
        [
            helm,
            "--kubeconfig",
            str(plan["kubeconfig"]),
            "status",
            RELEASE_NAME,
            "--namespace",
            MONITORING_NAMESPACE,
            "--output",
            "json",
        ]
    )
    if result.returncode != 0:
        detail = (result.stderr or result.stdout).strip().lower()
        if "not found" in detail or "release: not found" in detail:
            return ""
        raise ClusterError(
            f"helm status kube-prometheus-stack failed: {detail or f'exit {result.returncode}'}"
        )
    try:
        payload = json.loads(result.stdout)
    except json.JSONDecodeError as error:
        raise ClusterError("helm status kube-prometheus-stack returned invalid JSON") from error
    info = payload.get("info")
    if not isinstance(info, dict):
        return ""
    status = info.get("status")
    return str(status) if status else ""


def _recover_interrupted_release(
    plan: Mapping[str, object],
    helm: str,
    run: Execute,
) -> None:
    status = _helm_release_status(plan, helm, run)
    kubeconfig = str(plan["kubeconfig"])
    if status in {"pending-install", "uninstalling"}:
        progress("Recovering interrupted monitoring Helm install")
        _require_ok(
            invoke(
                run,
                [
                    helm,
                    "--kubeconfig",
                    kubeconfig,
                    "uninstall",
                    RELEASE_NAME,
                    "--namespace",
                    MONITORING_NAMESPACE,
                    "--wait",
                    "--timeout",
                    "5m",
                ],
                stream=True,
            ),
            "helm uninstall kube-prometheus-stack",
        )
        return
    if status in {"pending-upgrade", "pending-rollback"}:
        progress("Recovering interrupted monitoring Helm upgrade")
        _require_ok(
            invoke(
                run,
                [
                    helm,
                    "--kubeconfig",
                    kubeconfig,
                    "rollback",
                    RELEASE_NAME,
                    "--namespace",
                    MONITORING_NAMESPACE,
                    "--wait",
                    "--timeout",
                    "5m",
                ],
                stream=True,
            ),
            "helm rollback kube-prometheus-stack",
        )


def ensure_monitoring(
    plan: Mapping[str, object],
    tools: Mapping[str, str],
    run: Execute,
    environ: Mapping[str, str],
) -> None:
    """Install or upgrade the monitoring stack. Caller reports failures."""
    checkout = Path(str(plan["checkout"]))
    cluster = cluster_dir(checkout, environ=environ)
    pin = load_chart_pin(cluster)
    values = cluster / VALUES_FILE
    if not values.is_file():
        raise ClusterError(f"Monitoring values not found: {values}")
    helm = helm_bin(environ)
    tarball = _cached_chart(plan, pin, helm, run)
    policies = cluster / POLICIES_KUSTOMIZATION
    if not (policies / "kustomization.yaml").is_file():
        raise ClusterError(f"Missing monitoring policies Kustomization at {policies}")
    _kubectl(plan, tools, run, ["apply", "-k", str(policies)])
    _recover_interrupted_release(plan, helm, run)
    progress(f"Installing {RELEASE_NAME} {pin['KUBE_PROMETHEUS_STACK_VERSION']}")
    argv = [
        helm,
        "--kubeconfig",
        str(plan["kubeconfig"]),
        "upgrade",
        "--install",
        RELEASE_NAME,
        str(tarball),
        "--namespace",
        MONITORING_NAMESPACE,
        "--create-namespace",
        "--values",
        str(values),
        "--wait",
        "--timeout",
        "10m",
    ]
    _require_ok(invoke(run, argv, stream=True), "helm upgrade kube-prometheus-stack")
    _kubectl(
        plan,
        tools,
        run,
        ["wait", "--for=condition=Established", f"crd/{PODMONITOR_CRD}", "--timeout=120s"],
    )
    config = cluster / CONFIG_KUSTOMIZATION
    if not (config / "kustomization.yaml").is_file():
        raise ClusterError(f"Missing monitoring config Kustomization at {config}")
    _kubectl(plan, tools, run, ["apply", "-k", str(config)])


def print_grafana_login(
    plan: Mapping[str, object],
    tools: Mapping[str, str],
    run: Execute,
) -> None:
    """Write the local Grafana origin and generated admin login to stdout."""
    raw = _kubectl(
        plan,
        tools,
        run,
        [
            "-n",
            MONITORING_NAMESPACE,
            "get",
            "secret",
            GRAFANA_SECRET,
            "-o",
            "json",
        ],
    )
    try:
        payload = json.loads(raw)
    except json.JSONDecodeError as error:
        raise ClusterError("Grafana admin Secret is not valid JSON") from error
    data = payload.get("data")
    if not isinstance(data, dict):
        raise ClusterError("Grafana admin Secret is missing data")
    user = _secret_string(data, "admin-user")
    password = _secret_string(data, "admin-password")
    origin = str(plan.get("grafana_origin") or "")
    sys.stdout.write(f"Grafana        {origin}\n")
    sys.stdout.write(f"admin-user     {user}\n")
    sys.stdout.write(f"admin-password {password}\n")


def _secret_string(data: Mapping[str, object], key: str) -> str:
    value = data.get(key)
    if not isinstance(value, str) or not value:
        raise ClusterError(f"Grafana admin Secret is missing {key}")
    try:
        decoded = base64.b64decode(value, validate=True)
    except (ValueError, TypeError) as error:
        raise ClusterError(f"Grafana admin Secret {key} is not base64") from error
    try:
        return decoded.decode("utf-8")
    except UnicodeDecodeError as error:
        raise ClusterError(f"Grafana admin Secret {key} is not UTF-8") from error


def monitoring_installed(
    plan: Mapping[str, object],
    tools: Mapping[str, str],
    run: Execute,
) -> bool:
    return inspect_namespaced(
        plan, tools, run, "namespace", MONITORING_NAMESPACE, None
    )


def describe_monitoring(
    plan: Mapping[str, object],
    tools: Mapping[str, str],
    run: Execute,
) -> str:
    if not monitoring_installed(plan, tools, run):
        return "Monitoring    not installed\n"
    pods = _kubectl(
        plan,
        tools,
        run,
        ["get", "pods", "-n", MONITORING_NAMESPACE, "--no-headers"],
    )
    body = [line for line in pods.splitlines() if line.strip()]
    lines = ["Monitoring    namespace monitoring"]
    if not body:
        lines.append("  (no pods)")
    else:
        for line in body:
            lines.append(f"  {line}")
    return "\n".join(lines) + "\n"

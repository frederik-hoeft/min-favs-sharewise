"""Build the single Traefik HelmChartConfig for a cluster.

K3s HelmChartConfig values replace the packaged chart values for keys that
are set. Each cluster therefore has one object named traefik. Metrics values
come from the infrastructure checkout; developer k3d merges Grafana loopback
and disposable smoke/fixture entrypoints onto that source.
"""

from __future__ import annotations

import sys
from collections.abc import Mapping
from pathlib import Path

try:
    import yaml
except ImportError as error:  # pragma: no cover - exercised when python3-yaml is absent
    raise ImportError(
        "Traefik HelmChartConfig merge requires PyYAML (Debian python3-yaml)"
    ) from error

_K3D = Path(__file__).resolve().parent
if str(_K3D) not in sys.path:
    sys.path.insert(0, str(_K3D))

from infra import cluster_dir  # noqa: E402
from runtime import (  # noqa: E402
    ClusterError,
    Execute,
    _kubectl,
    _kubectl_apply_text,
    progress,
)

DISPOSABLE_PORTS_FILE = "traefik-disposable-ports.yaml"
METRICS_VALUES = Path("components") / "traefik-metrics" / "values.yaml"
METRICS_NETWORK_POLICY = Path("components") / "traefik-metrics" / "networkpolicy.yaml"
ALLOWED_METRICS_KEYS = frozenset({"metrics", "ports", "providers"})


def _mapping(document: object, *, what: str) -> dict[str, object]:
    if not isinstance(document, dict):
        raise ClusterError(f"{what} must be a YAML mapping")
    return document


def _ports_mapping(document: Mapping[str, object], *, what: str) -> dict[str, object]:
    ports = document.get("ports")
    if not isinstance(ports, dict) or not ports:
        raise ClusterError(f"{what} must declare a ports mapping")
    for name, spec in ports.items():
        if not isinstance(name, str) or not name:
            raise ClusterError(f"{what} has an invalid port name")
        if not isinstance(spec, dict):
            raise ClusterError(f"{what} port {name} must be a mapping")
    return ports


def merge_traefik_values(metrics_values: str, disposable_values: str | None) -> str:
    """Return HelmChartConfig valuesContent: metrics plus optional extra ports."""
    try:
        metrics = _mapping(yaml.safe_load(metrics_values), what="Traefik metrics values")
    except yaml.YAMLError as error:
        raise ClusterError("Traefik metrics values are not valid YAML") from error
    extra_keys = [key for key in metrics if key not in ALLOWED_METRICS_KEYS]
    if extra_keys:
        raise ClusterError(
            "Traefik metrics values have unsupported keys: " + ", ".join(str(key) for key in extra_keys)
        )
    if "metrics" not in metrics or "ports" not in metrics:
        raise ClusterError("Traefik metrics values must declare metrics and ports")
    ports = dict(_ports_mapping(metrics, what="Traefik metrics values"))
    if disposable_values is not None:
        try:
            extra = _mapping(
                yaml.safe_load(disposable_values),
                what="Disposable Traefik config",
            )
        except yaml.YAMLError as error:
            raise ClusterError("Disposable Traefik config is not valid YAML") from error
        extra_ports = _ports_mapping(extra, what="Disposable Traefik config")
        overlap = sorted(set(ports) & set(extra_ports))
        if overlap:
            raise ClusterError(
                "Disposable Traefik ports conflict with metrics ports: " + ", ".join(overlap)
            )
        ports.update(extra_ports)
    merged: dict[str, object] = {"metrics": metrics["metrics"]}
    if "providers" in metrics:
        merged["providers"] = metrics["providers"]
    merged["ports"] = ports
    dumped = yaml.safe_dump(
        merged,
        sort_keys=False,
        default_flow_style=False,
    )
    return dumped if dumped.endswith("\n") else dumped + "\n"


def helmchartconfig_yaml(values_content: str) -> str:
    indented = "\n".join(
        f"    {line}" if line else "    " for line in values_content.splitlines()
    )
    return (
        "apiVersion: helm.cattle.io/v1\n"
        "kind: HelmChartConfig\n"
        "metadata:\n"
        "  name: traefik\n"
        "  namespace: kube-system\n"
        "spec:\n"
        "  valuesContent: |-\n"
        f"{indented}\n"
    )


def disposable_values_content(checkout: Path) -> str:
    path = checkout / "deploy" / "k3d" / DISPOSABLE_PORTS_FILE
    try:
        document = yaml.safe_load(path.read_text(encoding="utf-8"))
    except yaml.YAMLError as error:
        raise ClusterError(f"{path} is not valid YAML") from error
    except OSError as error:
        raise ClusterError(f"{path} is unreadable") from error
    mapping = _mapping(document, what=str(path))
    spec = mapping.get("spec")
    if not isinstance(spec, dict):
        raise ClusterError(f"{path} is missing spec.valuesContent")
    content = spec.get("valuesContent")
    if not isinstance(content, str) or not content.strip():
        raise ClusterError(f"{path} is missing valuesContent")
    return content if content.endswith("\n") else content + "\n"


def apply_traefik_config(
    plan: Mapping[str, object],
    tools: Mapping[str, str],
    run: Execute,
    *,
    disposable_ports: bool,
    environ: Mapping[str, str],
) -> None:
    checkout = Path(str(plan["checkout"]))
    cluster = cluster_dir(checkout, environ=environ)
    metrics_path = cluster / METRICS_VALUES
    if not metrics_path.is_file():
        raise ClusterError(f"Traefik metrics values not found: {metrics_path}")
    policy = cluster / METRICS_NETWORK_POLICY
    if not policy.is_file():
        raise ClusterError(f"Traefik metrics NetworkPolicy not found: {policy}")
    progress("Applying Traefik metrics NetworkPolicy")
    _kubectl(plan, tools, run, ["apply", "-f", str(policy)])
    metrics = metrics_path.read_text(encoding="utf-8")
    extra = disposable_values_content(checkout) if disposable_ports else None
    values = merge_traefik_values(metrics, extra)
    document = helmchartconfig_yaml(values)
    progress("Applying Traefik HelmChartConfig")
    _kubectl_apply_text(plan, tools, run, document, "traefik HelmChartConfig")
    _kubectl(
        plan,
        tools,
        run,
        ["-n", "kube-system", "rollout", "status", "deployment/traefik", "--timeout=180s"],
    )

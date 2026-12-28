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


def _top_level_blocks(values: str) -> dict[str, str]:
    """Split a YAML values document into top-level key blocks."""
    blocks: dict[str, str] = {}
    current = ""
    lines: list[str] = []
    for line in values.splitlines():
        if line.strip() == "" or line.lstrip().startswith("#"):
            if current:
                lines.append(line)
            continue
        if line[0] not in (" ", "\t") and ":" in line:
            if current:
                blocks[current] = "\n".join(lines).rstrip() + "\n"
            current = line.split(":", 1)[0]
            lines = [line]
            continue
        if not current:
            raise ClusterError(f"Traefik values have a nested line before a top-level key: {line}")
        lines.append(line)
    if current:
        blocks[current] = "\n".join(lines).rstrip() + "\n"
    return blocks


def _ports_entries(ports_block: str) -> str:
    """Return the nested port entries under a top-level ports: block."""
    lines = ports_block.splitlines()
    if not lines or not lines[0].startswith("ports:"):
        raise ClusterError("Traefik values are missing a ports block")
    body = [line for line in lines[1:] if line.strip()]
    if not body:
        return ""
    return "\n".join(body) + "\n"


def merge_traefik_values(metrics_values: str, disposable_values: str | None) -> str:
    """Return HelmChartConfig valuesContent: metrics plus optional extra ports."""
    metrics = _top_level_blocks(metrics_values)
    if "metrics" not in metrics or "ports" not in metrics:
        raise ClusterError("Traefik metrics values must declare metrics and ports")
    extra_keys = [key for key in metrics if key not in ("metrics", "ports", "providers")]
    if extra_keys:
        raise ClusterError(
            "Traefik metrics values have unsupported keys: " + ", ".join(extra_keys)
        )
    ports = _ports_entries(metrics["ports"])
    if disposable_values is not None:
        extra = _top_level_blocks(disposable_values)
        if "ports" not in extra:
            raise ClusterError("Disposable Traefik config must declare ports")
        ports = ports + _ports_entries(extra["ports"])
    parts = [metrics["metrics"].rstrip()]
    if "providers" in metrics:
        parts.append(metrics["providers"].rstrip())
    parts.extend(["ports:", ports.rstrip()])
    return "\n".join(parts) + "\n"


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
    text = path.read_text(encoding="utf-8")
    marker = "valuesContent: |-\n"
    if marker not in text:
        raise ClusterError(f"{path} is missing valuesContent")
    body = text.split(marker, 1)[1]
    return "\n".join(line[4:] if line.startswith("    ") else line for line in body.splitlines()) + "\n"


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

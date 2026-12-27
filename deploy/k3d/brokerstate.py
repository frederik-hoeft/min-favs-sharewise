"""Broker Secrets for local and disposable k3d namespaces (ShareWise P9.3a/b).

The infrastructure component ``cluster/components/broker`` expects two Secrets:

* ``sharewise-broker-admin``: the RabbitMQ administrator password. RabbitMQ applies it
  only when its data volume is created, so it is never regenerated while the volume
  ``data-rabbitmq-0`` exists.
* ``sharewise-broker-identities``: one password per broker identity, named as in
  ``deploy/rabbitmq/topology.json``. The backend init container re-applies them on
  every start (``broker.py apply``) and the backend projects its own three from this
  Secret, so they can be regenerated safely.

Staging and production receive these Secrets encrypted from the infrastructure repository.
"""

from __future__ import annotations

import base64
import json
import os
import secrets
import shutil
from collections.abc import Mapping
from pathlib import Path

from runtime import (
    ClusterError,
    Execute,
    _kubectl,
    _kubectl_process,
    _require_ok,
    inspect_namespaced,
    reset_command,
)

ADMIN_SECRET = "sharewise-broker-admin"
IDENTITIES_SECRET = "sharewise-broker-identities"
BROKER_VOLUME = "data-rabbitmq-0"
IDENTITIES = (
    "iam-publisher",
    "groups-publisher",
    "groups-iam-consumer",
    "finance-messaging-gateway",
    "sharewise-operator",
    "topology-check",
)


def ensure_broker_secrets(
    plan: Mapping[str, object],
    tools: Mapping[str, str],
    run: Execute,
    namespace: str,
) -> None:
    """Create missing broker Secrets; refuse to replace an administrator password in use."""
    admin = inspect_namespaced(plan, tools, run, "secret", ADMIN_SECRET, namespace)
    identities = inspect_namespaced(plan, tools, run, "secret", IDENTITIES_SECRET, namespace)
    volume = inspect_namespaced(plan, tools, run, "pvc", BROKER_VOLUME, namespace)
    if volume and not admin:
        raise ClusterError(
            f"RabbitMQ data ({BROKER_VOLUME}) exists without {ADMIN_SECRET}; refusing to generate a "
            f"replacement the broker would not accept. Restore the secret or run {reset_command(plan)}."
        )
    if not admin:
        _create_secret(plan, tools, run, namespace, ADMIN_SECRET, {"password": _password()})
    if identities:
        missing = [name for name in IDENTITIES if name not in _secret_keys(plan, tools, run, namespace)]
        if not missing:
            return
        # The backend init container re-applies identity passwords, so replacing them is safe.
        _kubectl(plan, tools, run, ["delete", "secret", IDENTITIES_SECRET, "-n", namespace])
    _create_secret(plan, tools, run, namespace, IDENTITIES_SECRET, {name: _password() for name in IDENTITIES})
    if identities and inspect_namespaced(plan, tools, run, "deployment", "backend", namespace):
        # Only a new pod runs the init container that applies the new passwords; a
        # restarted container alone would read them while the broker keeps the old ones.
        _require_ok(
            _kubectl_process(plan, tools, run, ["rollout", "restart", "deployment/backend", "-n", namespace]),
            "restart backend after regenerating broker identities",
        )


def _password() -> str:
    return secrets.token_hex(32)


def _secret_keys(
    plan: Mapping[str, object],
    tools: Mapping[str, str],
    run: Execute,
    namespace: str,
) -> set[str]:
    raw = _kubectl(plan, tools, run, ["get", "secret", IDENTITIES_SECRET, "-n", namespace, "-o", "json"])
    try:
        data = json.loads(raw).get("data") or {}
        return {key for key, value in data.items() if base64.b64decode(value)}
    except (ValueError, json.JSONDecodeError, AttributeError) as error:
        raise ClusterError(f"{IDENTITIES_SECRET} in {namespace} is unreadable") from error


def _create_secret(
    plan: Mapping[str, object],
    tools: Mapping[str, str],
    run: Execute,
    namespace: str,
    name: str,
    values: Mapping[str, str],
) -> None:
    """Create a generic Secret from private scratch files; values never appear in argv."""
    scratch = Path(str(plan["state_dir"])) / "broker-secret-scratch"
    if scratch.exists():
        shutil.rmtree(scratch)
    scratch.mkdir(parents=True)
    os.chmod(scratch, 0o700)
    try:
        args = ["create", "secret", "generic", name, "-n", namespace]
        for key, value in values.items():
            path = scratch / key
            fd = os.open(path, os.O_WRONLY | os.O_CREAT | os.O_TRUNC, 0o600)
            with os.fdopen(fd, "w", encoding="utf-8") as handle:
                handle.write(value)
            args.extend(["--from-file", str(path)])
        _require_ok(_kubectl_process(plan, tools, run, args), f"create {name} secret")
    finally:
        shutil.rmtree(scratch, ignore_errors=True)

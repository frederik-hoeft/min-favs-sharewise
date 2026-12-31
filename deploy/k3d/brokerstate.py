"""Broker Secrets for local and disposable k3d namespaces (ShareWise P9.3a/b).

The infrastructure component ``cluster/components/broker`` expects two Secrets:

* ``sharewise-broker-admin``: the RabbitMQ administrator password.
* ``sharewise-broker-identities``: one password per broker identity, named as in
  ``deploy/rabbitmq/topology.json``; the backend projects its own three from this Secret and
  the Finance Messaging Gateway its one.

The RabbitMQ pod renders both into the definitions file it imports on every boot
(``broker.py render``), so a missing or incomplete Secret can be regenerated safely. Only a
new RabbitMQ pod imports new passwords, and only new client pods read their new ones, so a
regeneration restarts the running broker, backend and gateway.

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
)

ADMIN_SECRET = "sharewise-broker-admin"
IDENTITIES_SECRET = "sharewise-broker-identities"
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
    """Create missing or incomplete broker Secrets and restart what must read them again."""
    admin = inspect_namespaced(plan, tools, run, "secret", ADMIN_SECRET, namespace)
    identities = inspect_namespaced(plan, tools, run, "secret", IDENTITIES_SECRET, namespace)
    regenerated = False
    missing: list[str] = []
    if not admin:
        _create_secret(plan, tools, run, namespace, ADMIN_SECRET, {"password": _password()})
        regenerated = True
    if identities:
        missing = [name for name in IDENTITIES if name not in _secret_keys(plan, tools, run, namespace)]
        if missing:
            _kubectl(plan, tools, run, ["delete", "secret", IDENTITIES_SECRET, "-n", namespace])
    if not identities or missing:
        _create_secret(plan, tools, run, namespace, IDENTITIES_SECRET,
                       {name: _password() for name in IDENTITIES})
        regenerated = True
    if not regenerated:
        return
    # The broker imports passwords only on boot, its clients read their own only on start.
    # Broker first and until it is Ready, so the clients reconnect with the new passwords.
    if inspect_namespaced(plan, tools, run, "statefulset", "rabbitmq", namespace):
        _restart(plan, tools, run, namespace, "statefulset/rabbitmq")
        _require_ok(
            _kubectl_process(plan, tools, run, ["rollout", "status", "statefulset/rabbitmq", "-n", namespace,
                                                "--timeout=300s"]),
            "wait for the broker after regenerating broker Secrets",
        )
    for client in ("backend", "finance-messaging-gateway"):
        if inspect_namespaced(plan, tools, run, "deployment", client, namespace):
            _restart(plan, tools, run, namespace, f"deployment/{client}")


def _restart(
    plan: Mapping[str, object],
    tools: Mapping[str, str],
    run: Execute,
    namespace: str,
    workload: str,
) -> None:
    _require_ok(
        _kubectl_process(plan, tools, run, ["rollout", "restart", workload, "-n", namespace]),
        f"restart {workload} after regenerating broker Secrets",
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

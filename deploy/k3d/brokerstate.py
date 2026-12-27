"""Broker Secrets for local and disposable k3d namespaces (ShareWise P9.3a/b).

The infrastructure component ``cluster/components/broker`` expects three Secrets:

* ``sharewise-broker-admin``: the RabbitMQ administrator password. RabbitMQ applies it
  only when its data volume is created, so it is never regenerated while the volume
  ``data-rabbitmq-0`` exists.
* ``sharewise-broker-identities``: one password per broker identity, named as in
  ``deploy/rabbitmq/topology.json``. The backend init container re-applies them on
  every start (``broker.py apply``), so they can be regenerated safely.
* ``sharewise-broker-backend``: the backend's copies of its identities' passwords under
  the property keys read through the configtree import.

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

from runtime import ClusterError, Execute, _kubectl, _require_ok, inspect_namespaced, reset_command

ADMIN_SECRET = "sharewise-broker-admin"
IDENTITIES_SECRET = "sharewise-broker-identities"
BACKEND_SECRET = "sharewise-broker-backend"
BROKER_VOLUME = "data-rabbitmq-0"
IDENTITIES = (
    "iam-publisher",
    "groups-publisher",
    "groups-iam-consumer",
    "finance-messaging-gateway",
    "sharewise-operator",
    "topology-check",
)
BACKEND_IDENTITIES = ("iam-publisher", "groups-publisher", "groups-iam-consumer")


def backend_key(identity: str) -> str:
    return f"sharewise.messaging.broker.{identity}.password"


def ensure_broker_secrets(
    plan: Mapping[str, object],
    tools: Mapping[str, str],
    run: Execute,
    namespace: str,
) -> None:
    """Create missing broker Secrets; refuse to replace an administrator password in use."""
    admin = inspect_namespaced(plan, tools, run, "secret", ADMIN_SECRET, namespace)
    identities = inspect_namespaced(plan, tools, run, "secret", IDENTITIES_SECRET, namespace)
    backend = inspect_namespaced(plan, tools, run, "secret", BACKEND_SECRET, namespace)
    volume = inspect_namespaced(plan, tools, run, "pvc", BROKER_VOLUME, namespace)
    if volume and not admin:
        raise ClusterError(
            f"RabbitMQ data ({BROKER_VOLUME}) exists without {ADMIN_SECRET}; refusing to generate a "
            f"replacement the broker would not accept. Restore the secret or run {reset_command(plan)}."
        )
    if not admin:
        _create_secret(plan, tools, run, namespace, ADMIN_SECRET, {"password": _password()})
    if identities and backend:
        return
    if identities:
        passwords = _read_secret(plan, tools, run, namespace, IDENTITIES_SECRET)
        missing = [identity for identity in BACKEND_IDENTITIES if identity not in passwords]
        if missing:
            raise ClusterError(f"{IDENTITIES_SECRET} lacks {', '.join(missing)}; delete it to regenerate")
    else:
        # Identity passwords are re-applied by the backend init container, so new ones are safe;
        # the backend copy must then be replaced as well.
        passwords = {identity: _password() for identity in IDENTITIES}
        _create_secret(plan, tools, run, namespace, IDENTITIES_SECRET, passwords)
        if backend:
            _kubectl(plan, tools, run, ["delete", "secret", BACKEND_SECRET, "-n", namespace])
    _create_secret(plan, tools, run, namespace, BACKEND_SECRET,
                   {backend_key(identity): passwords[identity] for identity in BACKEND_IDENTITIES})


def _password() -> str:
    return secrets.token_hex(32)


def _read_secret(
    plan: Mapping[str, object],
    tools: Mapping[str, str],
    run: Execute,
    namespace: str,
    name: str,
) -> dict[str, str]:
    raw = _kubectl(plan, tools, run, ["get", "secret", name, "-n", namespace, "-o", "json"])
    try:
        data = json.loads(raw)["data"]
        return {key: base64.b64decode(value).decode("utf-8") for key, value in data.items()}
    except (KeyError, ValueError, json.JSONDecodeError, UnicodeDecodeError) as error:
        raise ClusterError(f"{name} in {namespace} is unreadable") from error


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
        argv = [tools["kubectl"], "--kubeconfig", str(plan["kubeconfig"]), "create", "secret", "generic",
                name, "-n", namespace]
        for key, value in values.items():
            path = scratch / key
            fd = os.open(path, os.O_WRONLY | os.O_CREAT | os.O_TRUNC, 0o600)
            with os.fdopen(fd, "w", encoding="utf-8") as handle:
                handle.write(value)
            argv.extend(["--from-file", str(path)])
        _require_ok(run(argv), f"create {name} secret")
    finally:
        shutil.rmtree(scratch, ignore_errors=True)

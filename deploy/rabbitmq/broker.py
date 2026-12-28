#!/usr/bin/env python3
"""Provision, verify and repair the ShareWise RabbitMQ topology (P9.3a, D3 to D5).

The topology, broker identities and permissions live in ``topology.json`` next to this script.
Only privileged deployment steps run this tool; no application declares topology itself.

Commands:
  render  write a RabbitMQ definitions file (vhost, exchanges, queues, bindings, the
          administrator and every identity with permissions) for import on broker boot
          (``definitions.local.path``). Passwords are read from files and written only as
          salted SHA-256 hashes; the file is created with mode 0600. Deployments use this: the
          broker owns its topology, and no management round-trip is needed.
  apply   create or update the vhost, exchanges, queues, bindings, identities and permissions
          (administrator credentials; identity passwords from ``--secrets-dir/<identity>``)
  check   verify that every expected exchange, queue and binding exists (``topology-check``
          credentials). A queue that merely matches the same routing key does not count. Exit 0
          only when nothing is missing; publication must stay disabled otherwise.
  replay  move the messages of ``<queue>.dead-letter`` back to ``<queue>`` through
          ``sharewise.redeliver`` with a one-off shovel (``ack-mode=on-confirm``, so a message
          leaves the dead-letter queue only after the broker confirmed its republication)

Passwords are read from files and never printed. Exit codes: 0 success, 1 incomplete topology
(check), 2 any other failure, 3 broker not reachable yet (connection error or HTTP 503), which a
caller may retry; every other failure is permanent and must not be retried blindly.
"""

from __future__ import annotations

import argparse
import base64
import hashlib
import http.client
import json
import os
import sys
import time
import urllib.error
import urllib.parse
import urllib.request
from pathlib import Path
from typing import Any, Callable

TOPOLOGY = Path(__file__).with_name("topology.json")
REDELIVER = "sharewise.redeliver"
OPERATOR = "sharewise-operator"
ADMINISTRATOR = "sharewise-admin"
HASHING_ALGORITHM = "rabbit_password_hashing_sha256"


class BrokerError(RuntimeError):
    """A management API call failed."""


class BrokerUnreachable(BrokerError):
    """The management API cannot be reached yet; retrying may help."""


class ManagementApi:
    """Minimal client for the RabbitMQ management HTTP API."""

    def __init__(self, base_url: str, user: str, password: str,
                 opener: Callable[..., Any] | None = None) -> None:
        self._base = base_url.rstrip("/")
        token = base64.b64encode(f"{user}:{password}".encode()).decode()
        self._auth = f"Basic {token}"
        # The management API is cluster-internal: never route it through HTTP(S)_PROXY.
        self._open = opener or urllib.request.build_opener(urllib.request.ProxyHandler({})).open

    def request(self, method: str, path: str, body: Any = None) -> Any:
        data = None if body is None else json.dumps(body).encode()
        request = urllib.request.Request(self._base + path, data=data, method=method)
        request.add_header("Authorization", self._auth)
        if data is not None:
            request.add_header("Content-Type", "application/json")
        try:
            with self._open(request, timeout=30) as response:
                payload = response.read()
        except urllib.error.HTTPError as error:
            if error.code == 503:
                raise BrokerUnreachable(f"{method} {path} failed with HTTP 503") from None
            raise BrokerError(f"{method} {path} failed with HTTP {error.code}") from None
        except (urllib.error.URLError, http.client.HTTPException, ConnectionError, TimeoutError) as error:
            reason = getattr(error, "reason", None) or type(error).__name__
            raise BrokerUnreachable(f"{method} {path} failed: {reason}") from None
        try:
            return json.loads(payload) if payload else None
        except ValueError:
            raise BrokerUnreachable(f"{method} {path} returned an unreadable response") from None


def quote(value: str) -> str:
    return urllib.parse.quote(value, safe="")


def load_topology(path: Path = TOPOLOGY) -> dict[str, Any]:
    return json.loads(path.read_text(encoding="utf-8"))


def read_secret(directory: Path, name: str) -> str:
    secret = (directory / name).read_text(encoding="utf-8").strip()
    if not secret:
        raise BrokerError(f"secret for {name} is empty")
    return secret


def password_hash(password: str, salt: bytes | None = None) -> str:
    """RabbitMQ's ``rabbit_password_hashing_sha256``: base64(salt + sha256(salt + password))."""
    salt = os.urandom(4) if salt is None else salt
    if len(salt) != 4:
        raise BrokerError("password salt must be 4 bytes")
    return base64.b64encode(salt + hashlib.sha256(salt + password.encode("utf-8")).digest()).decode()


def render(topology: dict[str, Any], admin_password: str, secrets: Path,
           admin_user: str = ADMINISTRATOR) -> dict[str, Any]:
    """Returns the definitions document RabbitMQ imports on boot."""
    vhost = topology["vhost"]

    def user(name: str, password: str, tags: list[str]) -> dict[str, Any]:
        return {"name": name, "password_hash": password_hash(password),
                "hashing_algorithm": HASHING_ALGORITHM, "tags": tags}

    users = [user(admin_user, admin_password, ["administrator"])]
    permissions = [{"user": admin_user, "vhost": vhost,
                    "configure": ".*", "write": ".*", "read": ".*"}]
    topic_permissions = []
    for identity in topology["identities"]:
        name = identity["name"]
        users.append(user(name, read_secret(secrets, name), list(identity["tags"])))
        permissions.append({"user": name, "vhost": vhost, "configure": identity["configure"],
                            "write": identity["write"], "read": identity["read"]})
        for topic in identity["topic"]:
            topic_permissions.append({"user": name, "vhost": vhost, "exchange": topic["exchange"],
                                      "write": topic["write"], "read": topic["read"]})
    return {
        "users": users,
        "vhosts": [{"name": vhost, "description": "ShareWise integration facts"}],
        "permissions": permissions,
        "topic_permissions": topic_permissions,
        "parameters": [],
        "global_parameters": [],
        "policies": [],
        "exchanges": [{"name": exchange["name"], "vhost": vhost, "type": exchange["type"],
                       "durable": True, "auto_delete": False, "internal": False, "arguments": {}}
                      for exchange in topology["exchanges"]],
        "queues": [{"name": queue["name"], "vhost": vhost, "durable": True, "auto_delete": False,
                    "arguments": queue["arguments"]}
                   for queue in topology["queues"]],
        "bindings": [{"source": binding["source"], "vhost": vhost,
                      "destination": binding["destination"], "destination_type": "queue",
                      "routing_key": binding["routing_key"], "arguments": {}}
                     for binding in topology["bindings"]],
    }


def write_private_json(path: Path, document: dict[str, Any]) -> None:
    """Writes ``document`` atomically with mode 0600: it contains password hashes."""
    path.parent.mkdir(parents=True, exist_ok=True)
    temporary = path.with_name(f".{path.name}.tmp")
    fd = os.open(temporary, os.O_WRONLY | os.O_CREAT | os.O_TRUNC, 0o600)
    with os.fdopen(fd, "w", encoding="utf-8") as handle:
        json.dump(document, handle, indent=2, sort_keys=True)
        handle.write("\n")
    os.chmod(temporary, 0o600)
    os.replace(temporary, path)


def apply(api: ManagementApi, topology: dict[str, Any], secrets: Path) -> None:
    vhost = quote(topology["vhost"])
    api.request("PUT", f"/api/vhosts/{vhost}", {"description": "ShareWise integration facts"})
    for exchange in topology["exchanges"]:
        api.request("PUT", f"/api/exchanges/{vhost}/{quote(exchange['name'])}", {
            "type": exchange["type"], "durable": True, "auto_delete": False, "internal": False,
            "arguments": {}})
    for queue in topology["queues"]:
        api.request("PUT", f"/api/queues/{vhost}/{quote(queue['name'])}", {
            "durable": True, "auto_delete": False, "arguments": queue["arguments"]})
    for binding in topology["bindings"]:
        api.request("POST", f"/api/bindings/{vhost}/e/{quote(binding['source'])}/q/"
                    f"{quote(binding['destination'])}",
                    {"routing_key": binding["routing_key"], "arguments": {}})
    for identity in topology["identities"]:
        name = identity["name"]
        api.request("PUT", f"/api/users/{quote(name)}", {
            "password": read_secret(secrets, name), "tags": ",".join(identity["tags"])})
        api.request("PUT", f"/api/permissions/{vhost}/{quote(name)}", {
            "configure": identity["configure"], "write": identity["write"], "read": identity["read"]})
        for topic in identity["topic"]:
            api.request("PUT", f"/api/topic-permissions/{vhost}/{quote(name)}", topic)


def check(api: ManagementApi, topology: dict[str, Any]) -> list[str]:
    """Returns a description of every missing or different resource; empty means ready."""
    vhost = quote(topology["vhost"])
    problems: list[str] = []
    exchanges = {e["name"]: e for e in api.request("GET", f"/api/exchanges/{vhost}") or []}
    for expected in topology["exchanges"]:
        actual = exchanges.get(expected["name"])
        if actual is None or actual.get("type") != expected["type"] or not actual.get("durable"):
            problems.append(f"exchange {expected['name']} missing or not a durable {expected['type']}")
    queues = {q["name"]: q for q in api.request("GET", f"/api/queues/{vhost}") or []}
    for expected in topology["queues"]:
        actual = queues.get(expected["name"])
        if actual is None or not actual.get("durable"):
            problems.append(f"queue {expected['name']} missing or not durable")
        elif actual.get("arguments", {}) != expected["arguments"]:
            problems.append(f"queue {expected['name']} has different arguments")
    bindings = {(b.get("source"), b.get("destination"), b.get("routing_key"))
                for b in api.request("GET", f"/api/bindings/{vhost}") or []
                if b.get("destination_type") == "queue"}
    for expected in topology["bindings"]:
        key = (expected["source"], expected["destination"], expected["routing_key"])
        if key not in bindings:
            problems.append("binding {} -> {} ({}) missing".format(*key))
    return problems


def replay(api: ManagementApi, topology: dict[str, Any], queue: str, operator_password: str,
           amqp_host: str, amqp_port: int, now: Callable[[], float] = time.time) -> str:
    names = {q["name"] for q in topology["queues"]}
    if queue not in names or f"{queue}.dead-letter" not in names:
        raise BrokerError(f"{queue} is not a subscription queue")
    uri = "amqp://{}:{}@{}:{}/{}".format(quote(OPERATOR), quote(operator_password), amqp_host,
                                        amqp_port, quote(topology["vhost"]))
    name = f"replay-{queue}-{int(now())}"
    api.request("PUT", f"/api/parameters/shovel/{quote(topology['vhost'])}/{quote(name)}", {
        "value": {
            "src-protocol": "amqp091", "src-uri": uri,
            "src-queue": f"{queue}.dead-letter", "src-predeclared": True,
            "src-delete-after": "queue-length",
            "dest-protocol": "amqp091", "dest-uri": uri,
            "dest-exchange": REDELIVER, "dest-exchange-key": queue,
            "dest-add-forward-headers": False,
            "ack-mode": "on-confirm"}})
    return name


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    parser.add_argument("command", choices=["render", "apply", "check", "replay"])
    parser.add_argument("--url", help="management API base URL (apply, check, replay)")
    parser.add_argument("--user", help="management user (apply, check, replay)")
    parser.add_argument("--password-file", type=Path,
                        help="password of --user; render: administrator password")
    parser.add_argument("--topology", type=Path, default=TOPOLOGY)
    parser.add_argument("--secrets-dir", type=Path,
                        help="render, apply, replay: one password file per identity")
    parser.add_argument("--output", type=Path, help="render: definitions file to write")
    parser.add_argument("--queue", help="replay: subscription queue to refill")
    parser.add_argument("--amqp-host", default="localhost", help="replay: broker host seen by the broker")
    parser.add_argument("--amqp-port", type=int, default=5672)
    args = parser.parse_args(argv)
    if args.password_file is None:
        parser.error(f"{args.command} requires --password-file")
    topology = load_topology(args.topology)
    if args.command == "render":
        if args.secrets_dir is None or args.output is None:
            parser.error("render requires --secrets-dir and --output")
        try:
            admin_password = read_secret(args.password_file.parent, args.password_file.name)
            write_private_json(args.output, render(topology, admin_password, args.secrets_dir))
        except (BrokerError, OSError) as error:
            print(error, file=sys.stderr)
            return 2
        print(f"definitions written to {args.output}")
        return 0
    if args.url is None or args.user is None:
        parser.error(f"{args.command} requires --url and --user")
    api = ManagementApi(args.url, args.user, args.password_file.read_text(encoding="utf-8").strip())
    try:
        if args.command == "apply":
            if args.secrets_dir is None:
                parser.error("apply requires --secrets-dir")
            apply(api, topology, args.secrets_dir)
            print("topology applied")
        elif args.command == "check":
            problems = check(api, topology)
            for problem in problems:
                print(problem, file=sys.stderr)
            if problems:
                print("topology incomplete: keep publication disabled", file=sys.stderr)
                return 1
            print("topology complete")
        else:
            if args.queue is None or args.secrets_dir is None:
                parser.error("replay requires --queue and --secrets-dir")
            name = replay(api, topology, args.queue, read_secret(args.secrets_dir, OPERATOR),
                          args.amqp_host, args.amqp_port)
            print(f"replay shovel {name} started")
    except BrokerUnreachable as error:
        print(error, file=sys.stderr)
        return 3
    except (BrokerError, OSError) as error:
        print(error, file=sys.stderr)
        return 2
    return 0


if __name__ == "__main__":
    sys.exit(main())

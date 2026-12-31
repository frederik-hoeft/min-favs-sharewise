"""Group facts reach Finance through RabbitMQ and the Finance Messaging Gateway (P93C-T16).

First the deployed workloads run unchanged, with Finance's local Group listener still active. Then
the backend is replaced by a build without that listener, so Finance can only learn a fact from the
broker path. In that phase a recording proxy between the gateway and the backend shows every outcome,
loses one answer after its commit, sees a renewed signing certificate and disappears for a while.
"""

from __future__ import annotations

import base64
import hashlib
import json
import os
import re
import secrets
import ssl
import sys
import tempfile
import time
from collections.abc import Callable, Sequence
from dataclasses import dataclass, field
from pathlib import Path

_K3D = Path(__file__).resolve().parent
if str(_K3D) not in sys.path:
    sys.path.insert(0, str(_K3D))

from disposable import (  # noqa: E402
    DISPOSABLE_NAMESPACE,
    IMAGE_REGISTRY,
    _wait_pods_gone,
    kubectl_exec,
    overlay_dir,
)
from pki_lifecycle import _edge_mutate, _edge_request, renew_leaves  # noqa: E402
from runtime import ClusterError, _kubectl, execute, invoke, progress  # noqa: E402

GATEWAY = "finance-messaging-gateway"
SIGNING_LEAF = "finance-messaging-gateway-signing"
PROXY = "finance-fault-proxy"
QUEUE = "finance.group-projection"
RETRY = f"{QUEUE}.retry"
DEAD_LETTERS = f"{QUEUE}.dead-letter"
GROUP_CREATED = "groups.group-created.v1"
# Seconds a message waits in the retry queue (deploy/rabbitmq/topology.json).
RETRY_DELAY = 30

Sql = Callable[[str], str]


@dataclass(frozen=True)
class Account:
    user: str
    token: str


@dataclass(frozen=True)
class Attempt:
    """One request of the gateway that Finance answered."""

    event: str
    group: str
    route: str
    fact: str
    outcome: str | None
    lost: bool
    at: float = 0
    signer: str | None = None


@dataclass
class Projection:
    """Finance's root and actors of one group: user ID to (active, source revision)."""

    root: str | None = None
    actors: dict[str, tuple[bool, int]] = field(default_factory=dict)


def parse_attempts(log: str) -> list[Attempt]:
    attempts = []
    for line in log.splitlines():
        if not line.startswith("{"):
            continue
        record = json.loads(line)
        fact = json.loads(record["fact"])
        attempts.append(Attempt(fact["eventId"], fact["groupId"], record["path"].rpartition("/")[2],
                                record["fact"], record["outcome"], record["lost"], record["at"], record["signer"]))
    return attempts


def require_lost_answer_repeated(attempts: Sequence[Attempt], group: str) -> Attempt:
    """The fact whose answer was lost had committed, and the broker's redelivery changed nothing."""
    lost = [attempt for attempt in attempts if attempt.lost]
    if len(lost) != 1 or lost[0].group != group:
        raise ClusterError(f"Expected one lost answer for group {group}, got {lost}")
    deliveries = [attempt for attempt in attempts if attempt.event == lost[0].event]
    outcomes = [attempt.outcome for attempt in deliveries]
    if outcomes != ["COMMITTED", "NO_OP"]:
        raise ClusterError(f"The fact with the lost answer was settled as {outcomes}")
    waited = deliveries[1].at - deliveries[0].at
    # A resend by the HTTP client would follow at once, without the retry queue.
    if waited < RETRY_DELAY - 1:
        raise ClusterError(f"The lost answer was repeated after {waited:.1f} s, not by the retry queue")
    return lost[0]


def routes_in_access_log(log: str, group: str) -> list[str]:
    """Projection routes that the backend answered with 200 for a group."""
    return sorted(re.findall(
        rf'"POST /api/finance/v1/groups/{re.escape(group)}/internal/events/([a-z-]+) HTTP/[0-9.]+" 200 ', log))


def eventually(description: str, probe: Callable[[], object], *, timeout: float = 90,
               pause: Callable[[float], None] = time.sleep, clock: Callable[[], float] = time.monotonic) -> object:
    """Wait until the probe returns a truthy value; it raises AssertionError to describe what it saw."""
    deadline = clock() + timeout
    while True:
        observed: object = None
        try:
            result = probe()
            if result:
                return result
        except AssertionError as error:
            observed = error
        if clock() >= deadline:
            raise ClusterError(f"Timed out waiting for {description}" + (f": {observed}" if observed else ""))
        pause(1)


class Journey:
    """The deployed system as the checks see it: public API, databases, broker and logs."""

    def __init__(self, plan: dict[str, object], tools: dict[str, str], sql: Sql) -> None:
        self.plan = plan
        self.tools = tools
        self.sql = sql
        # Every event, group and user of the journey, none of which may appear in the gateway's log.
        self.identifiers: set[str] = set()

    def kubectl(self, *args: str) -> str:
        return _kubectl(self.plan, self.tools, execute, [*args, "-n", DISPOSABLE_NAMESPACE])

    def exec(self, target: str, *args: str, stdin: str | None = None) -> str:
        return kubectl_exec(self.plan, self.tools, execute, DISPOSABLE_NAMESPACE, target, args, input_body=stdin)

    # Public API

    def account(self) -> Account:
        handle, cookie = tempfile.mkstemp(prefix="sharewise-journey-")
        os.close(handle)
        try:
            status, body = _edge_mutate(cookie, "register", {
                "email": f"journey-{secrets.token_hex(8)}@example.invalid",
                "password": secrets.token_urlsafe(24), "displayName": "Broker journey"})
        finally:
            Path(cookie).unlink(missing_ok=True)
        token = body.get("accessToken") if isinstance(body, dict) else None
        if status != 201 or not isinstance(token, str):
            raise ClusterError(f"Registration failed (HTTP {status})")
        payload = token.split(".")[1]
        claims = json.loads(base64.urlsafe_b64decode(payload + "=" * (-len(payload) % 4)))
        self.identifiers.add(claims["sub"])
        return Account(claims["sub"], token)

    def call(self, account: Account, method: str, path: str, expected: int,
             payload: dict[str, object] | None = None) -> dict[str, object]:
        status, body = _edge_request(method, f"/groups/v1{path}", account.token, payload=payload)
        if status != expected:
            raise ClusterError(f"{method} {path}: expected HTTP {expected}, got {status}")
        return body or {}

    def create_group(self, owner: Account, name: str) -> str:
        group = str(self.call(owner, "POST", "/groups", 201, {"name": name})["id"])
        self.identifiers.add(group)
        return group

    # Databases

    def finance(self, group: str) -> Projection:
        row = json.loads(self.sql(
            "SELECT json_build_object("
            f"'root', (SELECT state FROM finance.groups WHERE id = '{group}'), "
            "'actors', (SELECT json_object_agg(user_id, json_build_array(NOT deleted, upstream_revision)) "
            f"FROM finance.actors WHERE group_id = '{group}'))"))
        return Projection(row["root"], {user: (active, revision)
                                        for user, (active, revision) in (row["actors"] or {}).items()})

    def await_projection(self, group: str, actors: dict[Account, tuple[bool, int]], timeout: float = 90) -> None:
        """Finance shows the expected actors, and these agree with Group Management's own tables."""
        expected = Projection("open", {account.user: state for account, state in actors.items()})

        def converged() -> bool:
            observed = self.finance(group)
            assert observed == expected, f"expected {expected}, observed {observed}"
            return True
        eventually(f"Finance's projection of group {group}", converged, timeout=timeout)
        members = json.loads(self.sql(
            f"SELECT coalesce(json_agg(user_id), '[]') FROM groups.group_members WHERE group_id = '{group}'"))
        revision = int(self.sql(f"SELECT membership_revision FROM groups.groups WHERE id = '{group}'"))
        if (set(members) != {user for user, (active, _) in expected.actors.items() if active}
                or revision != max(latest for _, latest in expected.actors.values())):
            raise ClusterError(f"Finance differs from Group Management for group {group}: "
                               f"members {members} at revision {revision}")

    def require_no_local_publications(self) -> None:
        eventually("local Finance publications to drain", lambda: self.sql(
            "SELECT count(*) FROM messaging.event_publication WHERE listener_id LIKE 'finance.%'") == "0")

    # Broker

    def depths(self) -> dict[str, int]:
        listed = json.loads(self.exec("statefulset/rabbitmq", "rabbitmqctl", "--quiet", "list_queues",
                                      "--vhost", "sharewise", "--formatter", "json", "name", "messages"))
        return {queue["name"]: queue["messages"] for queue in listed}

    def undelivered(self) -> int:
        depths = self.depths()
        return depths[QUEUE] + depths[RETRY]

    def await_settled(self) -> None:
        eventually("every Finance fact to be settled", lambda: self.undelivered() == 0)
        if self.depths()[DEAD_LETTERS] != 0:
            raise ClusterError("A Finance fact was dead-lettered")

    def publish_again(self, attempt: Attempt) -> None:
        """Send the same fact as a second message, as the broker administrator."""
        password = base64.b64decode(self.kubectl(
            "get", "secret", "sharewise-broker-admin", "-o", "jsonpath={.data.password}")).decode("ascii")
        properties = json.dumps({"type": GROUP_CREATED, "message_id": attempt.event, "delivery_mode": 2,
                                 "content_type": "application/json", "app_id": "sharewise-groups"})
        self.exec("statefulset/rabbitmq", "sh", "-ec",
                  'IFS= read -r password; exec rabbitmqadmin --vhost sharewise --username sharewise-admin '
                  '--password "$password" --non-interactive publish message --exchange sharewise.groups.events '
                  '--routing-key "$1" --properties "$2" --payload-file -',
                  "sh", GROUP_CREATED, properties, stdin=f"{password}\n{attempt.fact}")

    # Workloads and logs

    def attempts(self) -> list[Attempt]:
        attempts = parse_attempts(self.kubectl("logs", f"deployment/{PROXY}", "--tail=-1"))
        self.identifiers.update(attempt.event for attempt in attempts)
        return attempts

    def gateway_log(self) -> str:
        return self.kubectl("logs", f"deployment/{GATEWAY}", "--tail=-1")

    def unreachable_receiver_attempts(self) -> int:
        """Deliveries that the running gateway returned to the broker because nobody answered."""
        return self.gateway_log().count("decision=retry_transient reason=transport")

    def gateway_container(self) -> str:
        return self.kubectl("get", "pods", "-l", f"app.kubernetes.io/name={GATEWAY}", "-o",
                            "jsonpath={.items[*].status.containerStatuses[0].containerID}")

    def signing_leaf(self) -> str:
        """Fingerprint of the gateway's current signing certificate, as the proxy reports it."""
        pem = base64.b64decode(self.kubectl(
            "get", "secret", SIGNING_LEAF, "-o", "jsonpath={.data.tls\\.crt}")).decode("ascii")
        leaf = pem[:pem.index("-----END CERTIFICATE-----")] + "-----END CERTIFICATE-----\n"
        return hashlib.sha256(ssl.PEM_cert_to_DER_cert(leaf)).hexdigest()

    def rolled_out(self, name: str) -> None:
        self.kubectl("rollout", "status", f"deployment/{name}", "--timeout=300s")
        # A terminating pod could still deliver facts under the previous configuration.
        eventually(f"the previous {name} pod to leave", lambda: len(self.kubectl(
            "get", "pods", "-l", f"app.kubernetes.io/name={name}", "-o", "name").split()) == 1)

    def require_unreachable(self, host: str, port: int) -> None:
        """The database pod may connect to neither port; a failed lookup would prove nothing."""
        probe = (f"getent hosts {host} >/dev/null || exit 9; "
                 f"if timeout 5 bash -c '</dev/tcp/{host}/{port}' 2>/dev/null; then echo open; else echo closed; fi")
        if self.exec("statefulset/postgres", "bash", "-c", probe).strip() != "closed":
            raise ClusterError(f"NetworkPolicy lets an unrelated pod connect to {host}:{port}")


def membership_journey(system: Journey, name: str) -> str:
    """Create, join, leave and rejoin through the public API; Finance follows every step."""
    owner, guest = system.account(), system.account()
    group = system.create_group(owner, name)
    system.await_projection(group, {owner: (True, 1)})
    token = system.call(owner, "POST", f"/groups/{group}/invitations", 201, {"maxUses": 2})["token"]
    system.call(guest, "POST", "/invitations/redeem", 200, {"token": token})
    system.await_projection(group, {owner: (True, 1), guest: (True, 2)})
    membership = system.call(guest, "GET", f"/groups/{group}/workspace", 200)["callerMembershipId"]
    system.call(guest, "DELETE", f"/groups/{group}/members/{membership}", 204)
    system.await_projection(group, {owner: (True, 1), guest: (False, 3)})
    system.call(guest, "POST", "/invitations/redeem", 200, {"token": token})
    system.await_projection(group, {owner: (True, 1), guest: (True, 4)})
    return group


JOURNEY_ROUTES = sorted(["group-created", "member-added", "member-added", "member-removed", "member-added"])


def overlapping_paths(system: Journey) -> None:
    """Both paths deliver every fact; the backend's access log shows the gateway's share."""
    group = membership_journey(system, "Broker journey, both paths")

    def delivered() -> bool:
        routes = routes_in_access_log(system.exec("deploy/backend", "sh", "-c", "cat /tmp/access/*"), group)
        assert routes == JOURNEY_ROUTES, f"the backend answered {routes}"
        return True
    eventually("the gateway to deliver every fact as well", delivered)
    system.await_settled()
    for host, port in (("backend", 8443), ("rabbitmq", 5672)):
        system.require_unreachable(host, port)


def renewed_signer(system: Journey, owner: Account) -> None:
    """The running gateway signs with its renewed certificate, and Finance accepts that."""
    container, before = system.gateway_container(), system.signing_leaf()
    renew_leaves(system.plan, system.tools, (SIGNING_LEAF,))

    def delivered() -> bool:
        group = system.create_group(owner, "Broker journey, renewed signer")
        system.await_projection(group, {owner: (True, 1)})
        signers = {attempt.signer for attempt in system.attempts() if attempt.group == group}
        current = system.signing_leaf()
        assert current != before and signers == {current}, f"signed by {signers}, issued {current}, before {before}"
        return True
    # The kubelet updates mounted Secrets within about a minute and the gateway reads them later.
    eventually("a fact signed with the renewed certificate", delivered, timeout=240,
               pause=lambda _: time.sleep(10))
    if system.gateway_container() != container:
        raise ClusterError("The gateway restarted instead of reloading its certificate")
    system.await_settled()


def unavailable_receiver(system: Journey, owner: Account) -> None:
    """Facts wait in the retry queue, are attempted again and commit once the receiver returns."""
    refused = system.unreachable_receiver_attempts()
    system.kubectl("scale", f"deployment/{PROXY}", "--replicas=0")
    _wait_pods_gone(system.plan, system.tools, execute, DISPOSABLE_NAMESPACE, f"app.kubernetes.io/name={PROXY}", 60)
    group = system.create_group(owner, "Broker journey, unavailable receiver")

    def attempted_and_waiting(since: int) -> Callable[[], bool]:
        def probe() -> bool:
            depths, attempts = system.depths(), system.unreachable_receiver_attempts() - since
            assert attempts >= 2 and (depths[QUEUE], depths[RETRY]) == (0, 2), f"{attempts} attempts, {depths}"
            return True
        return probe
    eventually("both facts to be attempted and wait for a retry", attempted_and_waiting(refused))
    system.kubectl("rollout", "restart", "statefulset/rabbitmq")
    system.kubectl("rollout", "status", "statefulset/rabbitmq", "--timeout=300s")
    # Counted after the restart, so these attempts prove that the facts survived it.
    eventually("both facts to be attempted again after the broker restart",
               attempted_and_waiting(system.unreachable_receiver_attempts()), timeout=2 * RETRY_DELAY + 60)
    if system.finance(group) != Projection():
        raise ClusterError("Finance learned a fact although the broker path was interrupted")
    system.kubectl("scale", f"deployment/{PROXY}", "--replicas=1")
    system.await_projection(group, {owner: (True, 1)}, timeout=RETRY_DELAY + 120)
    system.await_settled()


def broker_only(system: Journey) -> None:
    """Without a local listener, every projected fact is evidence for the broker path."""
    group = membership_journey(system, "Broker journey, broker only")
    system.await_settled()
    outcomes = [(attempt.route, attempt.outcome) for attempt in system.attempts() if attempt.group == group]
    if sorted(route for route, _ in outcomes) != JOURNEY_ROUTES or {result for _, result in outcomes} != {"COMMITTED"}:
        raise ClusterError(f"Expected each fact to be committed once by the gateway, got {outcomes}")

    progress("Losing one Finance answer after its commit, then delivering a duplicate")
    owner = system.account()
    system.exec(f"deploy/{PROXY}", "touch", "/tmp/lose-next")
    interrupted = system.create_group(owner, "Broker journey, lost answer")
    system.await_projection(interrupted, {owner: (True, 1)})
    eventually("the redelivery of the lost answer", lambda: len(
        [attempt for attempt in system.attempts() if attempt.group == interrupted]) == 3, timeout=RETRY_DELAY + 60)
    require_lost_answer_repeated(system.attempts(), interrupted)
    system.await_settled()

    creation = next(attempt for attempt in system.attempts()
                    if attempt.group == interrupted and attempt.route == "group-created")
    before = len(system.attempts())
    system.publish_again(creation)
    eventually("the duplicate", lambda: len(system.attempts()) > before)
    duplicate = system.attempts()[-1]
    if (duplicate.event, duplicate.outcome) != (creation.event, "NO_OP"):
        raise ClusterError(f"The duplicate was settled as {duplicate}")
    system.await_settled()
    system.await_projection(interrupted, {owner: (True, 1)})

    progress("Renewing the gateway's signing certificate while it runs")
    renewed_signer(system, owner)
    progress("Holding facts in the broker while their receiver is unavailable")
    unavailable_receiver(system, owner)


def build_without_local_listener(system: Journey, tag: str) -> str:
    image = f"{IMAGE_REGISTRY}/backend:{tag}-broker-only"
    context = Path(str(system.plan["checkout"])) / "src" / "backend" / "sharewise"
    build = invoke(execute, [system.tools["docker"], "build", "--pull=false", "-f", str(context / "Dockerfile"),
                             "--target", "broker-only-smoke", "-t", image, str(context)], stream=True)
    if build.returncode != 0:
        raise ClusterError("Refusing the broker-only journey: the backend build without the listener failed")
    return image


def broker_journey_checks(plan: dict[str, object], tools: dict[str, str], ca: Path, *, tag: str, sql: Sql,
                          wait_origin_health: Callable[[Path], None]) -> None:
    """Run both phases on the disposable namespace. Requires the backend's access log.

    The backend keeps the build without the listener afterwards, and the gateway the proxy as target.
    """
    system = Journey(plan, tools, sql)
    overlapping_paths(system)
    logs = [system.gateway_log()]

    progress("Replacing the backend by a build without Finance's local Group listener")
    image = build_without_local_listener(system, tag)
    system.require_no_local_publications()
    system.kubectl("apply", "-k", str(overlay_dir(plan, tag) / "fault-proxy"))
    system.kubectl("wait", "--for=condition=Ready", f"certificate/{PROXY}", "--timeout=120s")
    system.rolled_out(PROXY)
    system.kubectl("set", "image", "deployment/backend", f"backend={image}")
    system.kubectl("set", "env", f"deployment/{GATEWAY}", f"SHAREWISE_MESSAGINGGATEWAY_FINANCEBASEURL=https://{PROXY}:8443")
    system.rolled_out("backend")
    system.rolled_out(GATEWAY)
    wait_origin_health(ca)
    broker_only(system)
    system.attempts()
    logs.append(system.gateway_log())
    if any(identifier in log for identifier in system.identifiers for log in logs):
        raise ClusterError("The gateway logged an event, group or user identifier")

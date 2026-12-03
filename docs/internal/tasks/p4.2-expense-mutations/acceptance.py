#!/usr/bin/env python3
"""P4.2 manual acceptance: the six scenarios of the acceptance gate against the local Compose stack.

Automates acceptance-runbook.md. Every request goes through the HTTPS edge from inside the backend
container, and every check compares the response or the complete committed Finance state of the
group with the expected one. Requires Python 3.10+ (stdlib only) and Docker Compose, and uses the
normal Compose project in deploy/. Never prints passwords, cookies, access tokens or attestations.

Usage: python3 docs/internal/tasks/p4.2-expense-mutations/acceptance.py [--no-tables]
"""

import argparse
from dataclasses import dataclass, field
import json
import os
from pathlib import Path
import secrets
import subprocess
import sys
import time
from typing import Callable
import uuid


DEPLOY = Path(__file__).resolve().parents[4] / "deploy"


class Abort(Exception):
    """A step failed whose result the later steps need."""


def compose(*args: str, input_body: str | None = None, service: str = "backend") -> str:
    cli = os.environ.get("CONTAINER_CLI", "docker")
    # Bytes, not text mode: universal newlines would turn the CRLF of HTTP headers into LF.
    result = subprocess.run([cli, "compose", "exec", "-T", service, *args], cwd=DEPLOY,
                            input=None if input_body is None else input_body.encode(),
                            capture_output=True, check=False)
    if result.returncode != 0:
        raise Abort(f"'{cli} compose exec {service}' failed: {result.stderr.decode(errors='replace').strip()[:500]}")
    return result.stdout.decode()


def revision(value: int) -> str:
    """The REST encoding of a financial revision: 16 hexadecimal digits."""
    return f"{value:016x}"


# --- HTTP through the edge ------------------------------------------------------------------------

@dataclass
class Response:
    status: int
    headers: dict[str, str]
    body: dict | None

    @property
    def code(self) -> str | None:
        return self.body.get("code") if isinstance(self.body, dict) else None

    def describe(self) -> str:
        return f"HTTP {self.status}" + (f" {self.code}" if self.code else "")


def parse(output: str) -> Response:
    rest = output
    while True:
        head, separator, rest = rest.partition("\r\n\r\n")
        if not separator:
            raise Abort("The edge returned a malformed HTTP response")
        lines = head.split("\r\n")
        status = int(lines[0].split()[1])
        if status >= 200:
            break
    headers: dict[str, str] = {}
    for line in lines[1:]:
        name, _, value = line.partition(":")
        headers[name.strip().lower()] = value.strip()
    text = rest.strip()
    try:
        body = json.loads(text) if text else None
    except json.JSONDecodeError:
        body = {"unparsed": text[:200]}
    return Response(status, headers, body)


class Edge:
    def __init__(self, host: str, port: str):
        self.origin = f"https://{host}:{port}"
        self.options = ["curl", "-q", "--silent", "--show-error", "--insecure", "--max-time", "20",
                        "--connect-to", f"{host}:{port}:frontend:443", "--dump-header", "-"]

    def request(self, method: str, path: str, *, token: str | None = None, attestation: str | None = None,
                payload: dict | None = None, jar: str | None = None, csrf: str | None = None) -> Response:
        # curl reads credentials and bodies from a config on stdin, so they never appear in argv.
        config: list[str] = []
        headers: list[str] = []
        if token is not None:
            headers.append(f"Authorization: Bearer {token}")
        if attestation is not None:
            headers.append(f"ShareWise-Attestation: {attestation}")
        if csrf is not None:
            headers += [f"Origin: {self.origin}", f"X-XSRF-TOKEN: {csrf}"]
        if payload is not None:
            headers.append("Content-Type: application/json")
            config.append(f"data-binary = {json.dumps(json.dumps(payload))}")
        if jar is not None:
            config += [f"cookie = {json.dumps(jar)}", f"cookie-jar = {json.dumps(jar)}"]
        config += [f"header = {json.dumps(header)}" for header in headers]
        output = compose(*self.options, "--request", method, "--config", "-", self.origin + path,
                         input_body="\n".join(config) + "\n")
        return parse(output)


# --- Reporting ------------------------------------------------------------------------------------

class Report:
    def __init__(self) -> None:
        self.passed = 0
        self.failed: list[str] = []

    def check(self, label: str, ok: bool, actual: object = "", expected: object = "") -> bool:
        if ok:
            self.passed += 1
            print(f"  PASS  {label}")
        else:
            self.failed.append(label)
            print(f"  FAIL  {label}\n        expected: {expected}\n        actual:   {actual}")
        return ok

    def response(self, label: str, response: Response, status: int, code: str | None = None) -> bool:
        expected = f"HTTP {status}" + (f" {code}" if code else "")
        ok = response.status == status and (code is None or response.code == code)
        return self.check(label, ok, response.describe(), expected)


# --- Committed Finance state ----------------------------------------------------------------------

@dataclass
class State:
    """Committed Finance state of one group, with users shown by name."""
    root: tuple[str, int] | None = None
    actors: dict[str, bool] = field(default_factory=dict)            # name -> deleted
    versions: dict[int, tuple] = field(default_factory=dict)         # revision -> (key, payer, name, description, total, strategy, deleted)
    shares: dict[int, dict[str, int]] = field(default_factory=dict)  # revision -> participant -> amount
    journal: dict[int, tuple] = field(default_factory=dict)          # revision -> (subject, kind, actor, key, new state)
    upstream: dict[str, int] = field(default_factory=dict)           # name -> upstream membership revision


class Database:
    def __init__(self, group: str, names: dict[str, str]):
        self.group = str(uuid.UUID(group))
        self.names = names

    def psql(self, sql: str, machine: bool) -> str:
        options = "-q -At -F '|' -P null=NULL" if machine else "-P null=NULL"
        script = ('PGPASSWORD="$(cat /run/secrets/sharewise.database.app-password)"; export PGPASSWORD; '
                  f"exec psql -X -h 127.0.0.1 -U sharewise_app -d sharewise -v ON_ERROR_STOP=1 {options}")
        return compose("sh", "-ec", script, input_body=sql, service="postgres")

    def rows(self, sql: str) -> list[list[str]]:
        return [line.split("|") for line in self.psql(sql, machine=True).splitlines() if line]

    def name(self, user: str) -> str:
        return self.names.get(user, user)

    def state(self) -> State:
        g = f"'{self.group}'"
        state = State()
        for current, head in self.rows(f"SELECT state, current_revision FROM finance.groups WHERE id = {g};"):
            state.root = (current, int(head))
        for user, deleted, upstream in self.rows(
                f"SELECT user_id, deleted, upstream_revision FROM finance.actors WHERE group_id = {g};"):
            state.actors[self.name(user)] = deleted == "t"
            state.upstream[self.name(user)] = int(upstream)
        for rev, key, payer, name, description, total, strategy, deleted in self.rows(
                "SELECT revision, key, payer_id, name, description, total_amount_minor, split_strategy, deleted "
                f"FROM finance.expenses WHERE group_id = {g};"):
            state.versions[int(rev)] = (key, self.name(payer), name, None if description == "NULL" else description,
                                        int(total), strategy, deleted == "t")
        for rev, participant, amount in self.rows(
                f"SELECT expense_revision, participant_id, amount_minor FROM finance.allocations WHERE group_id = {g};"):
            state.shares.setdefault(int(rev), {})[self.name(participant)] = int(amount)
        for rev, subject, kind, actor, key, new_state in self.rows(
                "SELECT revision, subject, kind, actor_id, expense_key, new_state "
                f"FROM finance.change_records WHERE group_id = {g};"):
            state.journal[int(rev)] = (subject, kind, self.name(actor), None if key == "NULL" else key,
                                       None if new_state == "NULL" else new_state)
        return state

    def await_state(self, condition: Callable[[State], bool], seconds: int = 30) -> State:
        """Finance applies Group facts asynchronously after their commit."""
        deadline = time.monotonic() + seconds
        while True:
            state = self.state()
            if condition(state) or time.monotonic() > deadline:
                return state
            time.sleep(0.5)

    def who(self, column: str) -> str:
        cases = " ".join(f"WHEN '{user}' THEN '{name}'" for user, name in self.names.items())
        return f"CASE {column} {cases} ELSE {column}::text END"

    def show(self) -> None:
        g = f"'{self.group}'"
        print(self.psql(f"""
SELECT state, current_revision FROM finance.groups WHERE id = {g};
SELECT {self.who('user_id')} AS actor, deleted, upstream_revision FROM finance.actors
    WHERE group_id = {g} ORDER BY actor;
SELECT revision, key, {self.who('payer_id')} AS payer, name, description, total_amount_minor AS total,
       split_strategy, deleted
    FROM finance.expenses WHERE group_id = {g} ORDER BY revision;
SELECT expense_revision, expense_key, {self.who('participant_id')} AS participant, amount_minor
    FROM finance.allocations WHERE group_id = {g} ORDER BY expense_revision, participant;
SELECT revision, subject, kind, {self.who('actor_id')} AS actor, expense_key, new_state
    FROM finance.change_records WHERE group_id = {g} ORDER BY revision;
""", machine=False))

    def invariants(self) -> list[list[str]]:
        """Rows that violate an invariant: shares not summing to the total, a version without its
        journal entry or with another author than its payer, or a head that is not the latest entry."""
        g = f"'{self.group}'"
        return self.rows(f"""
SELECT 'version ' || e.revision FROM finance.expenses e
    LEFT JOIN finance.change_records c
        ON c.group_id = e.group_id AND c.revision = e.revision AND c.expense_key = e.key
    WHERE e.group_id = {g}
      AND (c.revision IS NULL OR c.actor_id <> e.payer_id
           OR e.total_amount_minor <> (SELECT coalesce(sum(a.amount_minor), 0) FROM finance.allocations a
               WHERE a.group_id = e.group_id AND a.expense_key = e.key AND a.expense_revision = e.revision));
SELECT 'journal ' || c.revision FROM finance.change_records c
    WHERE c.group_id = {g} AND c.subject = 'expense' AND NOT EXISTS (SELECT 1 FROM finance.expenses e
        WHERE e.group_id = c.group_id AND e.revision = c.revision AND e.key = c.expense_key);
SELECT 'head' FROM finance.groups g
    WHERE g.id = {g} AND g.current_revision <> (SELECT coalesce(max(revision), 0) FROM finance.change_records
        WHERE group_id = g.id);
""")


def shares_match(actual: State, expected: State) -> bool:
    if set(actual.shares) != set(expected.shares):
        return False
    for rev, shares in expected.shares.items():
        found = actual.shares[rev]
        if expected.versions[rev][5] == "equal":
            # Who receives the remainder is the shared split rule, covered by its unit tests.
            if set(found) != set(shares) or sorted(found.values()) != sorted(shares.values()):
                return False
        elif found != shares:
            return False
    return True


def verify(report: Report, db: Database, expected: State, label: str, show: bool) -> State:
    actual = db.state()
    report.check(f"{label}: root state and head", actual.root == expected.root, actual.root, expected.root)
    report.check(f"{label}: actors", actual.actors == expected.actors, actual.actors, expected.actors)
    report.check(f"{label}: expense versions", actual.versions == expected.versions,
                 actual.versions, expected.versions)
    report.check(f"{label}: shares", shares_match(actual, expected), actual.shares, expected.shares)
    report.check(f"{label}: journal", actual.journal == expected.journal, actual.journal, expected.journal)
    violations = db.invariants()
    report.check(f"{label}: invariants (shares sum, journal per version, head)", not violations, violations, "[]")
    if show:
        db.show()
    return actual


# --- Accounts and requests ------------------------------------------------------------------------

@dataclass
class Account:
    name: str
    token: str
    id: str


class Acceptance:
    def __init__(self, edge: Edge, report: Report, show: bool):
        self.edge = edge
        self.report = report
        self.show = show
        self.jars: list[str] = []
        self.password = secrets.token_urlsafe(32)
        self.group = ""

    def require(self, label: str, response: Response, status: int, code: str | None = None) -> Response:
        if not self.report.response(label, response, status, code):
            raise Abort(f"{label} failed, and later steps depend on it")
        return response

    def register(self, name: str) -> Account:
        jar = compose("mktemp", "/tmp/p42-acceptance-cookie.XXXXXXXX").strip()
        self.jars.append(jar)
        csrf = self.edge.request("GET", "/api/iam/v1/auth/csrf", jar=jar)
        if csrf.status != 200 or not isinstance(csrf.body, dict) or not csrf.body.get("token"):
            raise Abort(f"CSRF bootstrap failed: {csrf.describe()}")
        email = f"p42-{name.lower()}-{secrets.token_hex(6)}@example.invalid"
        registered = self.require(f"Register {name}", self.edge.request(
            "POST", "/api/iam/v1/auth/register", jar=jar, csrf=csrf.body["token"],
            payload={"email": email, "password": self.password, "displayName": name}), 201)
        token = registered.body["accessToken"]
        account = self.require(f"Read {name}'s account", self.edge.request("GET", "/api/iam/v1/account", token=token), 200)
        return Account(name, token, str(uuid.UUID(account.body["userId"])))

    def attest(self, account: Account) -> str:
        response = self.edge.request("POST", "/api/groups/v1/domain-principal/attestations", token=account.token,
                                     payload={"kind": "membership", "scope": self.group})
        if response.status != 200:
            raise Abort(f"{account.name} could not acquire an attestation: {response.describe()}")
        return response.body["attestation"]

    def expense(self, account: Account, method: str, suffix: str = "", payload: dict | None = None,
                attested: bool = True) -> Response:
        attestation = self.attest(account) if attested else None
        return self.edge.request(method, f"/api/finance/v1/groups/{self.group}/expenses{suffix}",
                                 token=account.token, attestation=attestation, payload=payload)

    def created(self, label: str, response: Response, rev: int) -> str:
        self.require(label, response, 201)
        body = response.body
        key = body.get("key", "")
        self.report.check(f"{label}: body names the group and revision {revision(rev)}",
                          body.get("groupId") == self.group and body.get("revision") == revision(rev),
                          body, {"groupId": self.group, "revision": revision(rev)})
        self.report.check(f"{label}: key is a UUIDv7", uuid.UUID(key).version == 7, key, "version 7")
        location = response.headers.get("location", "")
        self.report.check(f"{label}: Location names the new expense",
                          location.endswith(f"/api/finance/v1/groups/{self.group}/expenses/{key}"),
                          location, f".../api/finance/v1/groups/{self.group}/expenses/{key}")
        self.report.check(f"{label}: Cache-Control no-store", "no-store" in response.headers.get("cache-control", ""),
                          response.headers.get("cache-control"), "no-store")
        return key

    def changed(self, label: str, response: Response, key: str, rev: int) -> None:
        self.require(label, response, 200)
        expected = {"groupId": self.group, "key": key, "revision": revision(rev)}
        self.report.check(f"{label}: body names the expense and revision {revision(rev)}",
                          response.body == expected, response.body, expected)

    def run(self) -> None:
        report = self.report

        print("\nSetup: two accounts in one group")
        alice = self.register("Alice")
        bob = self.register("Bob")
        print(f"        Alice {alice.id}\n        Bob   {bob.id}")
        created = None
        for _ in range(30):  # Groups learns about new accounts asynchronously.
            created = self.edge.request("POST", "/api/groups/v1/groups", token=alice.token,
                                        payload={"name": "P4.2 acceptance"})
            if created.status == 201:
                break
            time.sleep(1)
        self.group = str(uuid.UUID(self.require("Alice creates the group", created, 201).body["id"]))
        print(f"        Group {self.group}")
        invitation = self.require("Alice invites Bob", self.edge.request(
            "POST", f"/api/groups/v1/groups/{self.group}/invitations", token=alice.token,
            payload={"maxUses": 1}), 201).body["token"]
        joined = self.require("Bob redeems the invitation", self.edge.request(
            "POST", "/api/groups/v1/invitations/redeem", token=bob.token, payload={"token": invitation}), 200)
        report.check("Bob joined the group", joined.body.get("outcome") == "joined", joined.body, "joined")

        db = Database(self.group, {alice.id: "Alice", bob.id: "Bob"})
        expected = State(root=("open", 0), actors={"Alice": False, "Bob": False})
        db.await_state(lambda s: s.root == expected.root and s.actors == expected.actors)
        verify(report, db, expected, "Setup", self.show)

        def add(rev: int, key: str, values: tuple, shares: dict[str, int], kind: str) -> None:
            expected.versions[rev] = (key, "Alice", *values)
            expected.shares[rev] = shares
            expected.journal[rev] = ("expense", kind, "Alice", key, None)
            expected.root = ("open", rev)

        print("\nScenario 1: create an equal and a fixed expense")
        groceries = self.created("Alice creates the equal expense", self.expense(alice, "POST", payload={
            "name": "Groceries", "description": "Weekly shop", "totalAmountMinor": 1001,
            "splitStrategy": "equal", "participantIds": [alice.id, bob.id]}), 1)
        tickets = self.created("Alice creates the fixed expense", self.expense(alice, "POST", payload={
            "name": "Concert tickets", "totalAmountMinor": 1000, "splitStrategy": "fixed",
            "allocations": [{"participantId": alice.id, "amountMinor": 300},
                            {"participantId": bob.id, "amountMinor": 700}]}), 2)
        add(1, groceries, ("Groceries", "Weekly shop", 1001, "equal", False), {"Alice": 501, "Bob": 500}, "create")
        add(2, tickets, ("Concert tickets", None, 1000, "fixed", False), {"Alice": 300, "Bob": 700}, "create")
        verify(report, db, expected, "Scenario 1", self.show)

        print("\nScenario 2: correct an expense, then repeat with the old revision")
        correction = {"expectedRevision": revision(1), "name": "Groceries", "description": "Weekly shop and drinks",
                      "totalAmountMinor": 1200, "splitStrategy": "equal", "participantIds": [alice.id, bob.id]}
        self.changed("Alice corrects the equal expense", self.expense(alice, "PUT", f"/{groceries}", correction),
                     groceries, 3)
        report.response("Alice repeats the correction with the old revision",
                        self.expense(alice, "PUT", f"/{groceries}", correction), 409, "finance_expense_version_conflict")
        add(3, groceries, ("Groceries", "Weekly shop and drinks", 1200, "equal", False), {"Alice": 600, "Bob": 600},
            "update")
        verify(report, db, expected, "Scenario 2", self.show)

        print("\nScenario 3: the other member tries to change the expense")
        report.response("Bob tries to correct Alice's expense", self.expense(bob, "PUT", f"/{groceries}", {
            "expectedRevision": revision(3), "name": "Groceries", "totalAmountMinor": 1,
            "splitStrategy": "equal", "participantIds": [bob.id]}), 403, "finance_payer_required")
        report.response("Bob tries to remove Alice's expense",
                        self.expense(bob, "DELETE", f"/{groceries}?expectedRevision={revision(3)}"),
                        403, "finance_payer_required")
        verify(report, db, expected, "Scenario 3", self.show)

        print("\nScenario 4: remove the expense, then try to correct it")
        self.changed("Alice removes the expense",
                     self.expense(alice, "DELETE", f"/{groceries}?expectedRevision={revision(3)}"), groceries, 4)
        report.response("Alice tries to correct the removed expense", self.expense(alice, "PUT", f"/{groceries}", {
            **correction, "expectedRevision": revision(4)}), 404, "finance_expense_not_found")
        report.response("Alice tries to remove it again",
                        self.expense(alice, "DELETE", f"/{groceries}?expectedRevision={revision(4)}"),
                        404, "finance_expense_not_found")
        add(4, groceries, ("Groceries", "Weekly shop and drinks", 1200, "equal", True), {"Alice": 600, "Bob": 600},
            "delete")
        actual = verify(report, db, expected, "Scenario 4", self.show)
        report.check("Scenario 4: the removal copies the shares of version 3 exactly",
                     actual.shares.get(4) == actual.shares.get(3), actual.shares.get(4), actual.shares.get(3))

        print("\nScenario 5: a participant leaves")
        before = db.state().upstream.get("Bob")
        membership = self.require("Bob reads his membership", self.edge.request(
            "GET", f"/api/groups/v1/groups/{self.group}/workspace", token=bob.token), 200).body["callerMembershipId"]
        self.require("Bob leaves the group", self.edge.request(
            "DELETE", f"/api/groups/v1/groups/{self.group}/members/{membership}", token=bob.token), 204)
        departed = db.await_state(lambda s: s.actors.get("Bob") is True)
        report.check("Finance marks Bob inactive with a newer membership revision",
                     departed.actors.get("Bob") is True and departed.upstream.get("Bob", 0) > (before or 0),
                     (departed.actors.get("Bob"), departed.upstream.get("Bob")), f"(True, > {before})")
        expected.actors["Bob"] = True
        tickets_correction = {"expectedRevision": revision(2), "name": "Concert tickets",
                              "description": "Bob paid his share in cash", "totalAmountMinor": 1000,
                              "splitStrategy": "fixed",
                              "allocations": [{"participantId": alice.id, "amountMinor": 300},
                                              {"participantId": bob.id, "amountMinor": 700}]}
        self.changed("Alice corrects the fixed expense, keeping Bob",
                     self.expense(alice, "PUT", f"/{tickets}", tickets_correction), tickets, 5)
        report.response("Alice tries to create an expense with Bob", self.expense(alice, "POST", payload={
            "name": "Taxi", "totalAmountMinor": 2000, "splitStrategy": "equal",
            "participantIds": [alice.id, bob.id]}), 409, "finance_actor_inactive")
        add(5, tickets, ("Concert tickets", "Bob paid his share in cash", 1000, "fixed", False),
            {"Alice": 300, "Bob": 700}, "update")
        verify(report, db, expected, "Scenario 5", self.show)

        print("\nScenario 6: a request without an attestation")
        challenged = self.expense(alice, "POST", payload={"name": "Coffee", "totalAmountMinor": 300,
                                                          "splitStrategy": "equal", "participantIds": [alice.id]},
                                  attested=False)
        report.response("Alice creates an expense without an attestation", challenged, 401, "attestation_required")
        authorization = (challenged.body or {}).get("authorization") or {}
        report.check("The challenge names the requirement group-membership",
                     authorization.get("requirementId") == "group-membership",
                     authorization.get("requirementId"), "group-membership")
        report.check("The challenge allows path-affine caching",
                     (authorization.get("cache") or {}).get("policy") == "path_affine",
                     authorization.get("cache"), {"policy": "path_affine", "parameters": []})
        report.check("WWW-Authenticate is Bearer", challenged.headers.get("www-authenticate", "").startswith("Bearer"),
                     challenged.headers.get("www-authenticate"), "Bearer")
        report.check("Cache-Control no-store", "no-store" in challenged.headers.get("cache-control", ""),
                     challenged.headers.get("cache-control"), "no-store")
        verify(report, db, expected, "Scenario 6", self.show)

    def cleanup(self) -> None:
        if self.jars:
            try:
                compose("rm", "-f", *self.jars)
            except Abort as failure:
                print(f"Cookie jars not removed: {failure}", file=sys.stderr)


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("--host", default="localhost", help="public host of the stack (default: localhost)")
    parser.add_argument("--port", default="8443", help="public HTTPS port of the stack (default: 8443)")
    parser.add_argument("--no-tables", action="store_true", help="do not print the Finance tables after each step")
    args = parser.parse_args()

    report = Report()
    acceptance = Acceptance(Edge(args.host, args.port), report, show=not args.no_tables)
    try:
        acceptance.run()
    except Abort as failure:
        report.failed.append(str(failure))
        print(f"\n  ABORTED  {failure}")
    finally:
        acceptance.cleanup()

    print(f"\n{report.passed} checks passed, {len(report.failed)} failed.")
    for label in report.failed:
        print(f"  - {label}")
    sys.exit(1 if report.failed else 0)


if __name__ == "__main__":
    main()

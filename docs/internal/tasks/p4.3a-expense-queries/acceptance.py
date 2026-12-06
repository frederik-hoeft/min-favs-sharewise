#!/usr/bin/env python3
"""P4.3a manual acceptance: the four scenarios of the acceptance gate against the local Compose stack.

Automates acceptance-runbook.md. It imports the P4.2 acceptance script for the Compose requests
through the HTTPS edge, the accounts, attestations, reporting and the committed Finance state, and
leaves that script unchanged. After every write it compares the committed state of the group with
the expected one. Every read body is then compared in full with the body that the specification
derives from those committed rows. Requires Python 3.10+ (stdlib only) and Docker Compose, and
uses the normal Compose project in deploy/. Never prints passwords, cookies, access tokens or
attestations.

Usage: python3 docs/internal/tasks/p4.3a-expense-queries/acceptance.py [--no-tables]
"""

import argparse
from datetime import datetime, timezone
import importlib.util
from pathlib import Path
import sys
import time
import uuid


def load_p42():
    """The accepted P4.2 script as a module; its main() runs only when it is executed itself."""
    path = Path(__file__).resolve().parents[1] / "p4.2-expense-mutations" / "acceptance.py"
    spec = importlib.util.spec_from_file_location("p42_acceptance", path)
    module = importlib.util.module_from_spec(spec)
    sys.dont_write_bytecode = True  # Leave the P4.2 directory as it is.
    spec.loader.exec_module(module)
    return module


p42 = load_p42()
Abort, Account, Report, Response, State = p42.Abort, p42.Account, p42.Report, p42.Response, p42.State
revision = p42.revision

ATTESTATION_REUSE = 60  # seconds; an attestation lives 120


# --- Expected read bodies -------------------------------------------------------------------------

class Expected:
    """The read bodies the specification derives from one committed Finance state of the group: revision
    resolution and lifecycle (QRY-B01, B02), effective versions and their exact change metadata (B03,
    B04), list, detail and actor sets (QRY-E01 to E05), journal and Expense history (QRY-J01 to J05).
    None stands for 404 finance_expense_not_found."""

    def __init__(self, group: str, state: State, created: dict[int, str], ids: dict[str, str]):
        self.group = group
        self.state = state
        self.created = created
        self.ids = ids

    def id(self, name: str) -> str:
        return self.ids.get(name, name)

    def head(self) -> int:
        return self.state.root[1]

    def snapshot(self, bound: int | None) -> dict:
        resolved = self.head() if bound is None else bound
        lifecycle = [(rev, entry[4]) for rev, entry in self.state.journal.items()
                     if entry[0] == "group" and rev <= resolved]
        return {"groupId": self.group, "revision": revision(resolved),
                "state": max(lifecycle)[1] if lifecycle else "open"}

    def change(self, rev: int) -> dict:
        return {"actorId": self.id(self.state.journal[rev][2]), "revision": revision(rev),
                "createdAt": self.created[rev]}

    def actors(self, names: set[str], caller: str) -> list[dict]:
        people = {self.id(name) for name in names}
        if caller in self.state.actors:  # The caller only if Finance has an actor for them.
            people.add(self.id(caller))
        status = {self.id(name): "inactive" if deleted else "active" for name, deleted in self.state.actors.items()}
        return [{"userId": person, "status": status[person]} for person in sorted(people)]

    def effective(self, bound: int | None) -> dict[str, int]:
        """Key -> revision of its effective version: the latest at or before the bound, unless deleted."""
        resolved = self.head() if bound is None else bound
        latest: dict[str, int] = {}
        for rev, version in self.state.versions.items():
            if rev <= resolved and rev > latest.get(version[0], 0):
                latest[version[0]] = rev
        return {key: rev for key, rev in latest.items() if not self.state.versions[rev][6]}

    def summary(self, rev: int) -> dict:
        key, payer, name, description, total, strategy, _ = self.state.versions[rev]
        return {"key": key, "change": self.change(rev), "payerId": self.id(payer), "name": name,
                "description": description, "totalAmountMinor": total, "splitStrategy": strategy,
                "participantCount": len(self.state.shares.get(rev, {}))}

    def expense_list(self, caller: str, bound: int | None = None) -> dict:
        revisions = sorted(self.effective(bound).values(), reverse=True)
        involved = {name for rev in revisions for name in (self.state.versions[rev][1], self.state.journal[rev][2])}
        return {**self.snapshot(bound), "items": [self.summary(rev) for rev in revisions],
                "actors": self.actors(involved, caller)}

    def detail(self, caller: str, key: str, bound: int | None = None) -> dict | None:
        rev = self.effective(bound).get(key)
        if rev is None:
            return None
        shares = self.state.shares.get(rev, {})
        allocations = sorted(({"participantId": self.id(name), "amountMinor": amount}
                              for name, amount in shares.items()), key=lambda share: share["participantId"])
        involved = {self.state.versions[rev][1], self.state.journal[rev][2], *shares}
        return {**self.snapshot(bound), "expense": {**self.summary(rev), "allocations": allocations},
                "actors": self.actors(involved, caller)}

    def entry(self, rev: int) -> dict:
        subject, kind, actor, key, new_state = self.state.journal[rev]
        common = {"actorId": self.id(actor), "revision": revision(rev), "createdAt": self.created[rev],
                  "subject": subject, "kind": kind}
        if subject == "group":
            return {**common, "newState": new_state}
        version = self.state.versions[rev]  # The exact version of the entry, a tombstone included.
        return {**common, "expense": {"key": key, "name": version[2], "payerId": self.id(version[1]),
                                      "totalAmountMinor": version[4]}}

    def journal(self, bound: int | None = None, key: str | None = None) -> dict | None:
        resolved = self.head() if bound is None else bound
        revisions = [rev for rev in sorted(self.state.journal, reverse=True)
                     if rev <= resolved and (key is None or self.state.journal[rev][3] == key)]
        if key is not None and not revisions:
            return None
        return {**self.snapshot(bound), "items": [self.entry(rev) for rev in revisions]}

    def actor_list(self) -> dict:
        state, head = self.state.root
        return {"groupId": self.group, "revision": revision(head), "state": state,
                "items": self.actors(set(self.state.actors), "")}


def instant(seconds: int, micros: int) -> str:
    """created_at as Java's ISO_INSTANT writes it: UTC with Z, and 0, 3 or 6 fraction digits as needed."""
    text = datetime.fromtimestamp(seconds, timezone.utc).strftime("%Y-%m-%dT%H:%M:%S")
    if micros:
        text += f".{micros:06d}"[:4 if micros % 1000 == 0 else 7]
    return text + "Z"


# --- The scenarios --------------------------------------------------------------------------------

class Acceptance(p42.Acceptance):
    """Reuses the P4.2 accounts, attestations and expense requests; adds the read routes."""

    def __init__(self, edge, report: Report, show: bool):
        super().__init__(edge, report, show)
        self.attestations: dict[str, tuple[str, float]] = {}
        self.db = None
        self.ids: dict[str, str] = {}

    def attest(self, account: Account) -> str:
        cached = self.attestations.get(account.id)
        if cached is None or time.monotonic() - cached[1] > ATTESTATION_REUSE:
            cached = (super().attest(account), time.monotonic())
            self.attestations[account.id] = cached
        return cached[0]

    def read(self, account: Account, route: str, bound: int | None = None, attested: bool = True,
             query: str | None = None) -> Response:
        query = query if query is not None else ("" if bound is None else f"?maxRevision={revision(bound)}")
        return self.edge.request("GET", f"/api/finance/v1/groups/{self.group}{route}{query}", token=account.token,
                                 attestation=self.attest(account) if attested else None)

    def expected(self) -> Expected:
        created = {int(rev): instant(int(seconds), int(micros)) for rev, seconds, micros in self.db.rows(
            "SELECT revision, floor(extract(epoch FROM created_at))::bigint, "
            "extract(microseconds FROM created_at)::bigint % 1000000 "
            f"FROM finance.change_records WHERE group_id = '{self.group}';")}
        return Expected(self.group, self.db.state(), created, self.ids)

    def view(self, label: str, response: Response, expected: dict | None) -> Response:
        report = self.report
        if expected is None:
            report.response(label, response, 404, "finance_expense_not_found")
            return response
        if report.response(label, response, 200):
            report.check(f"{label}: body", response.body == expected, response.body, expected)
            report.check(f"{label}: Cache-Control no-store", "no-store" in response.headers.get("cache-control", ""),
                         response.headers.get("cache-control"), "no-store")
        return response

    def views(self, reader: Account, key: str, bounds: list[int | None]) -> Expected:
        """List, detail, journal and Expense history of the key, at each bound (None: current)."""
        expected = self.expected()
        for bound in bounds:
            at = "current" if bound is None else f"at {revision(bound)}"
            self.view(f"{reader.name} reads the list {at}", self.read(reader, "/expenses", bound),
                      expected.expense_list(reader.name, bound))
            self.view(f"{reader.name} reads the detail {at}", self.read(reader, f"/expenses/{key}", bound),
                      expected.detail(reader.name, key, bound))
            self.view(f"{reader.name} reads the journal {at}", self.read(reader, "/history", bound),
                      expected.journal(bound))
            self.view(f"{reader.name} reads the Expense history {at}",
                      self.read(reader, f"/expenses/{key}/history", bound), expected.journal(bound, key))
        return expected

    def challenged(self, label: str, response: Response) -> None:
        report = self.report
        report.response(label, response, 401, "attestation_required")
        authorization = (response.body or {}).get("authorization") or {}
        report.check(f"{label}: requirement group-membership", authorization.get("requirementId") == "group-membership",
                     authorization.get("requirementId"), "group-membership")
        report.check(f"{label}: path-affine caching", (authorization.get("cache") or {}).get("policy") == "path_affine",
                     authorization.get("cache"), {"policy": "path_affine", "parameters": []})
        report.check(f"{label}: WWW-Authenticate Bearer",
                     response.headers.get("www-authenticate", "").startswith("Bearer"),
                     response.headers.get("www-authenticate"), "Bearer")
        report.check(f"{label}: Cache-Control no-store", "no-store" in response.headers.get("cache-control", ""),
                     response.headers.get("cache-control"), "no-store")

    def run(self) -> None:
        report = self.report

        print("\nSetup: Alice's group, Bob not yet a member")
        alice = self.register("Alice")
        bob = self.register("Bob")
        print(f"        Alice {alice.id}\n        Bob   {bob.id}")
        self.ids = {"Alice": alice.id, "Bob": bob.id}
        created = None
        for _ in range(30):  # Groups learns about new accounts asynchronously.
            created = self.edge.request("POST", "/api/groups/v1/groups", token=alice.token,
                                        payload={"name": "P4.3a acceptance"})
            if created.status == 201:
                break
            time.sleep(1)
        self.group = str(uuid.UUID(self.require("Alice creates the group", created, 201).body["id"]))
        print(f"        Group {self.group}")
        self.db = db = p42.Database(self.group, {alice.id: "Alice", bob.id: "Bob"})
        expected = State(root=("open", 0), actors={"Alice": False})
        db.await_state(lambda s: s.root == expected.root and s.actors == expected.actors)
        p42.verify(report, db, expected, "Setup", self.show)

        def add(rev: int, key: str, values: tuple, shares: dict[str, int], kind: str) -> None:
            expected.versions[rev] = (key, "Alice", *values)
            expected.shares[rev] = shares
            expected.journal[rev] = ("expense", kind, "Alice", key, None)
            expected.root = ("open", rev)

        print("\nScenario 1: a new group at revision zero")
        empty = self.expected()
        self.view("Alice reads the actors", self.read(alice, "/actors"), empty.actor_list())
        self.view("Alice reads the list", self.read(alice, "/expenses"), empty.expense_list("Alice"))
        self.view("Alice reads the journal", self.read(alice, "/history"), empty.journal())
        report.check("Scenario 1: empty list and journal, Alice an active actor, state open at 0000000000000000",
                     empty.expense_list("Alice")["items"] == [] and empty.journal()["items"] == []
                     and empty.actor_list()["items"] == [{"userId": alice.id, "status": "active"}]
                     and empty.snapshot(None) == {"groupId": self.group, "revision": revision(0), "state": "open"},
                     empty.actor_list(), "Alice active at revision 0, open")
        self.view("Alice reads a detail at revision zero", self.read(alice, f"/expenses/{uuid.uuid4()}"), None)

        print("\nScenario 2: create, correct and remove an expense")
        groceries = self.created("Alice creates the expense", self.expense(alice, "POST", payload={
            "name": "Groceries", "description": "Weekly shop", "totalAmountMinor": 1001,
            "splitStrategy": "equal", "participantIds": [alice.id]}), 1)
        add(1, groceries, ("Groceries", "Weekly shop", 1001, "equal", False), {"Alice": 1001}, "create")
        p42.verify(report, db, expected, "After the creation", self.show)
        self.views(alice, groceries, [None, 0])

        self.changed("Alice corrects the expense: new name and total", self.expense(alice, "PUT", f"/{groceries}", {
            "expectedRevision": revision(1), "name": "Groceries and drinks", "totalAmountMinor": 1200,
            "splitStrategy": "equal", "participantIds": [alice.id]}), groceries, 2)
        add(2, groceries, ("Groceries and drinks", None, 1200, "equal", False), {"Alice": 1200}, "update")
        p42.verify(report, db, expected, "After the correction", self.show)
        corrected = self.views(alice, groceries, [None, 1])
        names = [item["expense"]["name"] for item in corrected.journal()["items"]]
        report.check("The journal shows the old name at the creation", names == ["Groceries and drinks", "Groceries"],
                     names, ["Groceries and drinks", "Groceries"])

        self.changed("Alice removes the expense",
                     self.expense(alice, "DELETE", f"/{groceries}?expectedRevision={revision(2)}"), groceries, 3)
        add(3, groceries, ("Groceries and drinks", None, 1200, "equal", True), {"Alice": 1200}, "delete")
        p42.verify(report, db, expected, "After the removal", self.show)
        removed = self.views(alice, groceries, [None, 2])
        kinds = [item["kind"] for item in removed.journal(key=groceries)["items"]]
        report.check("After the removal: no detail, and the Expense history ends with the delete entry",
                     removed.detail("Alice", groceries) is None and kinds == ["delete", "update", "create"],
                     kinds, ["delete", "update", "create"])

        print("\nScenario 3: the second member, who has no expense of their own, reads before they joined")
        invitation = self.require("Alice invites Bob", self.edge.request(
            "POST", f"/api/groups/v1/groups/{self.group}/invitations", token=alice.token,
            payload={"maxUses": 1}), 201).body["token"]
        joined = self.require("Bob redeems the invitation", self.edge.request(
            "POST", "/api/groups/v1/invitations/redeem", token=bob.token, payload={"token": invitation}), 200)
        report.check("Bob joined the group", joined.body.get("outcome") == "joined", joined.body, "joined")
        expected.actors["Bob"] = False
        db.await_state(lambda s: s.actors == expected.actors)
        p42.verify(report, db, expected, "After Bob joined", self.show)
        tickets = self.created("Alice creates an expense that Bob shares", self.expense(alice, "POST", payload={
            "name": "Concert tickets", "totalAmountMinor": 1000, "splitStrategy": "fixed",
            "allocations": [{"participantId": alice.id, "amountMinor": 300},
                            {"participantId": bob.id, "amountMinor": 700}]}), 4)
        add(4, tickets, ("Concert tickets", None, 1000, "fixed", False), {"Alice": 300, "Bob": 700}, "create")
        p42.verify(report, db, expected, "Scenario 3", self.show)
        shared = self.expected()
        self.view("Bob reads the actors", self.read(bob, "/actors"), shared.actor_list())
        self.views(bob, tickets, [None])
        historical = self.views(bob, groceries, [1])
        report.check("Bob is admitted at revision 1 and appears as the caller, with his current status",
                     {"userId": bob.id, "status": "active"} in historical.expense_list("Bob", 1)["actors"],
                     historical.expense_list("Bob", 1)["actors"], "contains Bob active")

        print("\nScenario 4: reads without an attestation and with a bound above the head")
        routes = ["/actors", "/expenses", f"/expenses/{tickets}", f"/expenses/{tickets}/history", "/history"]
        for route in routes:
            self.challenged(f"Bob reads {route} without an attestation", self.read(bob, route, attested=False))
        self.challenged("Bob reads /expenses without an attestation and above the head",
                        self.read(bob, "/expenses", 5, attested=False))
        for route in routes[1:]:
            report.response(f"Bob reads {route} at {revision(5)}, above the head",
                            self.read(bob, route, 5), 400, "finance_invalid_revision")
        self.view(f"Bob reads /actors with maxRevision {revision(5)}, which it ignores",
                  self.read(bob, "/actors", 5), self.expected().actor_list())
        p42.verify(report, db, expected, "Scenario 4", self.show)


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("--host", default="localhost", help="public host of the stack (default: localhost)")
    parser.add_argument("--port", default="8443", help="public HTTPS port of the stack (default: 8443)")
    parser.add_argument("--no-tables", action="store_true", help="do not print the Finance tables after each step")
    args = parser.parse_args()

    report = Report()
    acceptance = Acceptance(p42.Edge(args.host, args.port), report, show=not args.no_tables)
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

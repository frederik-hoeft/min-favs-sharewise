"""Finance authorization and attestation scenarios for the API smoke."""

from __future__ import annotations

import base64
import json
import os
import time

from . import http
from .credentials import canonical_uuid, require

def finance_lifecycle(host: str, port: str, owner: str, owner_id: str,
                      guest: str, guest_id: str) -> None:
    """P4.5 FA-09: the Finance authorization flow through the real edge, Group issuer and projection."""
    def call(bearer, method, path, *, payload=None, attestation=None):
        return http.api_request(host, port, bearer, method, path, payload, attestation)

    def expect(bearer, method, path, status, *, payload=None, attestation=None, code=None):
        actual, body = call(bearer, method, path, payload=payload, attestation=attestation)
        require(actual == status, f"Finance smoke {method} {path}: expected HTTP {status}, got {actual}")
        if code is not None:
            actual_code = body.get("code") if body is not None else None
            require(actual_code == code, f"Finance smoke {method} {path}: expected {code}, got {actual_code}")
        require(body is not None, f"Finance smoke {method} {path}: missing response body")
        return body

    def attest(bearer, group_id):
        issued = expect(bearer, "POST", "/groups/v1/domain-principal/attestations", 200,
                        payload={"kind": "membership", "scope": group_id})
        attestation = issued.get("attestation")
        require(isinstance(attestation, str) and attestation.count(".") == 2, "Attestation issuance returned no JWT")
        return attestation

    def eventually(description, probe, timeout=60.0):
        # Group facts reach Finance through the asynchronous membership projection.
        deadline = time.monotonic() + timeout
        while True:
            result, observed = probe()
            if result is not None:
                return result
            require(time.monotonic() < deadline,
                    f"Finance smoke: timed out waiting for {description}; last observed {observed}")
            time.sleep(1)

    created = expect(owner, "POST", "/groups/v1/groups", 201, payload={"name": "Compose finance smoke"})
    group_id = canonical_uuid(created.get("id"), "group ID")
    issued = expect(owner, "POST", f"/groups/v1/groups/{group_id}/invitations", 201, payload={"maxUses": 1})
    redeemed = expect(guest, "POST", "/groups/v1/invitations/redeem", 200, payload={"token": issued.get("token")})
    require(redeemed == {"groupId": group_id, "outcome": "joined"}, "Finance smoke invitation did not join the group")
    finance = f"/finance/v1/groups/{group_id}"

    challenge = expect(owner, "GET", finance + "/balances", 401, code="attestation_required")
    authorization = challenge.get("authorization") or {}
    require(authorization.get("requirementId") == "group-membership"
            and authorization.get("credential") == {"authority": "groups", "kind": "membership", "scope": group_id},
            "Finance challenge did not name the group membership credential")
    owner_evidence = attest(owner, group_id)
    guest_evidence = attest(guest, group_id)

    def both_active():
        status, body = call(owner, "GET", finance + "/actors", attestation=owner_evidence)
        code = body.get("code") if body is not None else None
        if status == 409 and code == "finance_group_not_ready":
            return None, f"HTTP {status} {code}"
        require(status == 200 and body is not None, f"Finance smoke actors: unexpected HTTP {status} {code}")
        states = {item.get("userId"): item.get("status") for item in body.get("items", [])}
        return (states if states == {owner_id: "active", guest_id: "active"} else None), states
    eventually("both Finance actors", both_active)
    # Fresh evidence, so the remaining steps never depend on how long the projection took.
    owner_evidence = attest(owner, group_id)
    guest_evidence = attest(guest, group_id)
    if os.environ.get("SHAREWISE_SMOKE_TRANSPORT") == "host":
        extra_scopes = []
        for index in range(4):
            created = expect(owner, "POST", "/groups/v1/groups", 201, payload={"name": f"C10 scope {index}"})
            extra_scopes.append(canonical_uuid(created.get("id"), "c10 group"))
        scopes = [group_id, *extra_scopes[:3]]
        over_scope = extra_scopes[3]
        distinct = [attest(owner, scope) for scope in scopes]
        presented = [_attestation_group_id(token) for token in distinct]
        require(len(set(scopes)) == 4, "C10 did not establish four group scopes")
        require(set(presented) == set(scopes), "C10 attestations did not carry the four distinct group scopes")
        require(len(set(distinct)) == 4, "C10 attestations were not four distinct JWTs")
        four_status, _ = call(owner, "GET", finance + "/balances", attestation=",".join(distinct))
        require(four_status == 200, "Four valid supplementary credentials within the budget were rejected")
        over = distinct + [attest(owner, over_scope)]
        over_count, over_body = call(owner, "GET", finance + "/balances", attestation=",".join(over))
        require(over_count == 401, "Max-count attestation combination was not rejected at the live edge")
        require(isinstance(over_body, dict) and over_body.get("code") == "invalid_attestation",
                "Max-count attestation combination did not fail as invalid_attestation")

    expect(owner, "GET", finance + "/balances", 401, attestation=guest_evidence, code="invalid_attestation")
    created_expense = expect(guest, "POST", finance + "/expenses", 201, attestation=guest_evidence, payload={
        "name": "Smoke dinner", "totalAmountMinor": 1000, "splitStrategy": "equal",
        "participantIds": [owner_id, guest_id]})
    require(created_expense.get("groupId") == group_id and created_expense.get("revision") == "0000000000000001",
            "Expense creation did not return the first revision")
    expense_key = canonical_uuid(created_expense.get("key"), "expense key")
    listing = expect(owner, "GET", finance + "/expenses", 200, attestation=owner_evidence)
    require([item.get("key") for item in listing.get("items", [])] == [expense_key], "Expense missing from the list")
    balances = expect(owner, "GET", finance + "/balances", 200, attestation=owner_evidence)
    positions = {item.get("userId"): (item.get("balance") or {}).get("amountMinor") for item in balances.get("items", [])}
    require(balances.get("revision") == "0000000000000001" and positions == {owner_id: "-500", guest_id: "500"},
            "Balances do not reflect the equal split")

    transition = {"newState": "closed", "expectedRevision": "0000000000000001"}
    expect(guest, "POST", finance + "/transitions", 403, attestation=guest_evidence, payload=transition,
           code="finance_administrator_required")
    closed = expect(owner, "POST", finance + "/transitions", 200, attestation=owner_evidence, payload=transition)
    require(closed == {"groupId": group_id, "revision": "0000000000000002", "state": "closed"},
            "Close did not return the committed transition")
    expect(guest, "POST", finance + "/expenses", 409, attestation=guest_evidence, code="finance_group_not_open", payload={
        "name": "Late taxi", "totalAmountMinor": 200, "splitStrategy": "equal", "participantIds": [guest_id]})
    reopened = expect(owner, "POST", finance + "/transitions", 200, attestation=owner_evidence,
                      payload={"newState": "open", "expectedRevision": "0000000000000002"})
    require(reopened.get("state") == "open" and reopened.get("revision") == "0000000000000003", "Reopen failed")


def _attestation_group_id(token: str) -> str:
    payload = token.split(".")[1]
    padded = payload + "=" * (-len(payload) % 4)
    claims = json.loads(base64.urlsafe_b64decode(padded))
    return canonical_uuid(claims.get("group_id"), "C10 attestation group")



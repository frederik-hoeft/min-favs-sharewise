"""Group, profile and invitation scenarios for the API smoke."""

from __future__ import annotations

import argparse
import json
import secrets
import uuid

from . import credentials
from . import finance as finance_mod
from . import http
from . import runtime
from .constants import SMOKE_DISPLAY_NAME


def provision_group_users(*user_ids: str) -> None:
    # Temporary fixture seam until IAM-to-Group provisioning is implemented.
    # Never seed groups, memberships or invitations directly; exercise their APIs.
    values = ", ".join(f"('{credentials.canonical_uuid(user_id, 'fixture user ID')}')" for user_id in user_ids)
    runtime.compose_exec("sh", "-ec", '''
        PGPASSWORD="$(cat /run/secrets/sharewise.database.app-password)"; export PGPASSWORD
        exec psql -X -h 127.0.0.1 -U sharewise_app -d sharewise -v ON_ERROR_STOP=1 -q
    ''',
                 input_body=f"INSERT INTO groups.users (id) VALUES {values} ON CONFLICT DO NOTHING;\n",
                 service="postgres")


def group_lifecycle(host: str, port: str, owner: str, owner_id: str,
                    guest: str, guest_id: str) -> None:
    def expect(bearer, method, path, status, *, payload=None, code=None):
        actual, body = http.group_request(host, port, bearer, method, path, payload)
        credentials.require(actual == status, f"Group smoke {method} {path}: expected HTTP {status}, got {actual}")
        if code is not None:
            credentials.require(body is not None and body.get("code") == code,
                    f"Group smoke {method} {path}: unexpected problem code")
        if status == 204:
            credentials.require(body is None, f"Group smoke {method} {path}: expected empty response")
        elif body is None:
            raise RuntimeError(f"Group smoke {method} {path}: missing response body")
        return body

    name = "Compose smoke group"
    created = expect(owner, "POST", "/groups", 201, payload={"name": name})
    group_id = credentials.canonical_uuid(created.get("id"), "group ID")
    credentials.require(created.get("name") == name and created.get("callerRole") == "admin"
            and created.get("memberCount") == 1, "Group creation did not establish the owner membership")
    path = f"/groups/{group_id}"
    workspace_path = path + "/workspace"
    invitations_path = path + "/invitations"
    mine = expect(owner, "GET", "/groups", 200)
    credentials.require(any(item.get("id") == group_id and item.get("callerRole") == "admin"
                for item in mine.get("items", [])), "Created group missing from owner list")
    outsider = expect(guest, "GET", "/groups", 200)
    credentials.require(outsider.get("items") == [], "New invitee unexpectedly has groups")
    expect(None, "GET", workspace_path, 401, code="authentication_required")
    expect(guest, "GET", workspace_path, 404, code="group_not_found")

    issued = expect(owner, "POST", invitations_path, 201, payload={"maxUses": 1})
    invitation = issued.get("invitation") or {}
    invitation_id = credentials.canonical_uuid(invitation.get("id"), "invitation ID")
    token = issued.get("token")
    credentials.require(isinstance(token, str) and bool(token), "Invitation creation did not return a token")
    credentials.require(invitation.get("useCount") == 0 and invitation.get("maxUses") == 1,
            "Invitation creation did not establish the usage limit")
    preview = expect(guest, "POST", "/invitations/preview", 200, payload={"token": token})
    credentials.require(preview == {"groupName": name}, "Invitation preview returned unexpected group information")
    expect(guest, "GET", workspace_path, 404, code="group_not_found")
    redeemed = expect(guest, "POST", "/invitations/redeem", 200, payload={"token": token})
    credentials.require(redeemed == {"groupId": group_id, "outcome": "joined"}, "Invitation did not join the expected group")
    listing = expect(owner, "GET", invitations_path, 200)
    items = listing.get("items")
    credentials.require(token not in json.dumps(listing) and isinstance(items, list) and len(items) == 1 and isinstance(items[0], dict)
            and items[0].get("id") == invitation_id and items[0].get("useCount") == 1
            and items[0].get("maxUses") == 1
            and set(items[0]) <= {"id", "createdAt", "expiresAt", "maxUses", "useCount"},
            "Invitation listing did not reflect consumption or exposed unexpected fields")
    expect(guest, "POST", "/invitations/preview", 404, payload={"token": token}, code="group_invitation_unavailable")
    expect(guest, "GET", invitations_path, 403, code="group_admin_required")

    workspace = expect(guest, "GET", workspace_path, 200)
    members = workspace.get("members", [])
    credentials.require(workspace.get("group", {}).get("callerRole") == "member"
            and workspace.get("group", {}).get("memberCount") == 2
            and len(members) == 2
            and {member.get("userId"): member.get("role") for member in members} == {owner_id: "admin", guest_id: "member"},
            "Workspace did not expose the expected two memberships")
    guest_membership = credentials.canonical_uuid(workspace.get("callerMembershipId"), "invitee membership ID")
    credentials.require(any(member.get("id") == guest_membership and member.get("userId") == guest_id for member in members),
            "Workspace caller membership does not match invitee")
    expect(owner, "PUT", path + f"/members/{guest_membership}/role", 204, payload={"role": "admin"})
    # The previously issued guest JWT must immediately gain the new Group role.
    expect(guest, "DELETE", invitations_path + f"/{invitation_id}", 204)
    credentials.require(expect(guest, "GET", invitations_path, 200).get("items") == [], "Revoked invitation remains listed")
    owner_workspace = expect(owner, "GET", workspace_path, 200)
    owner_membership = credentials.canonical_uuid(owner_workspace.get("callerMembershipId"), "owner membership ID")
    expect(owner, "DELETE", path + f"/members/{owner_membership}", 204)
    expect(owner, "GET", workspace_path, 404, code="group_not_found")
    final = expect(guest, "GET", workspace_path, 200)
    credentials.require(final.get("group", {}).get("callerRole") == "admin" and final.get("group", {}).get("memberCount") == 1
            and [(member.get("userId"), member.get("role")) for member in final.get("members", [])] == [(guest_id, "admin")],
            "Group departure did not preserve the remaining administrator")



def profile_lifecycle(host: str, port: str, owner: str, owner_id: str,
                      guest: str, guest_id: str) -> None:
    # No Group projection or membership is needed for authenticated-public lookup.
    route = "/iam/v1/profiles/lookup"
    unknown = str(uuid.uuid4())
    payload = {"userIds": [owner_id, guest_id, owner_id, unknown]}
    status, _ = http.api_request(host, port, None, "POST", route, payload)
    credentials.require(status == 401, "Anonymous profile lookup was not denied")
    status, found = http.api_request(host, port, guest, "POST", route, payload)
    credentials.require(status == 200 and found == {"profiles": [
        {"userId": owner_id, "displayName": SMOKE_DISPLAY_NAME},
        {"userId": guest_id, "displayName": SMOKE_DISPLAY_NAME},
    ]}, "Profile lookup did not preserve distinct IDs, names and the minimal response contract")
    renamed = "Smoke participant renamed"
    status, own = http.api_request(host, port, owner, "PATCH", "/iam/v1/account", {"displayName": renamed})
    credentials.require(status == 200 and isinstance(own, dict) and own.get("userId") == owner_id
            and own.get("displayName") == renamed, "Own profile rename was unsuccessful")
    status, found = http.api_request(host, port, guest, "POST", route, payload)
    credentials.require(status == 200 and found == {"profiles": [
        {"userId": owner_id, "displayName": renamed},
        {"userId": guest_id, "displayName": SMOKE_DISPLAY_NAME},
    ]}, "Renamed profile was not visible through authenticated lookup")


def exercise_groups(args: argparse.Namespace, origin: str, public: str, owner: str, owner_id: str) -> None:
    cookie_file = runtime.smoke_mktemp("group-cookie")
    try:
        status, response = http.mutate(args.host, args.port, cookie_file, "register", origin,
                                  {"email": f"smoke-{secrets.token_hex(12)}@example.invalid",
                                   "password": secrets.token_urlsafe(32), "displayName": SMOKE_DISPLAY_NAME})
        credentials.require(status == 201, "Group invitee registration failed")
        guest, session_id, guest_id = credentials.authenticated_response(response, public, args.issuer, args.audience)
        credentials.require(guest_id != owner_id, "Group smoke requires distinct accounts")
        profile_lifecycle(args.host, args.port, owner, owner_id, guest, guest_id)
        provision_group_users(owner_id, guest_id)
        group_lifecycle(args.host, args.port, owner, owner_id, guest, guest_id)
        finance_mod.finance_lifecycle(args.host, args.port, owner, owner_id, guest, guest_id)
        status, body = http.mutate(args.host, args.port, cookie_file, "logout", origin, {"expectedSessionId": session_id})
        credentials.require(status == 204 and body is None and http.refresh_cookie(cookie_file) is None, "Group invitee logout failed")
    finally:
        runtime.remove_cookie_jars(cookie_file)
    print("Profile HTTPS lookup and rename, Group creation, access control, invitation, membership and departure checks passed.")
    print("Finance challenge, attestation, projection, expense, balance and lifecycle checks passed.")


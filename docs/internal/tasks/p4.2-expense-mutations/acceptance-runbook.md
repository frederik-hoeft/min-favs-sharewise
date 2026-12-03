# P4.2 manual acceptance runbook

This runbook covers the six manual scenarios of the [acceptance gate](specification.md#acceptance-gate) on the local Compose stack. Two disposable accounts, Alice and Bob, share one group. Alice creates, corrects and removes expenses over HTTP. Bob tries to change Alice's expense and later leaves the group. After each step you inspect the committed Finance rows. Record the outcome of each scenario in [Phase I of the plan](plan.md#phase-i---aggregate-acceptance).

Every request goes through the HTTPS edge, exactly like the [Compose smoke](../../../../deploy/scripts/api-http-smoke.py): `curl` runs inside the backend container and is routed to the Nginx frontend. The commands therefore work the same way from the devcontainer and from the Docker host. They need `docker compose` and `jq` in the shell, and they work in Bash and zsh. Run them in one terminal session from `deploy/`, so the variables and helpers stay defined.

## Run it as a script

[acceptance.py](acceptance.py) runs the setup and all six scenarios in this order and checks every expectation stated below. It compares each response's status, problem code, body and relevant headers. After every scenario it compares the complete committed Finance state of the group with the expected one: root and head, actors, versions, shares and journal. It also runs the invariant queries of `finance_checks`. It prints `PASS` or `FAIL` per check and the Finance tables after every step, and it exits non-zero if any check fails. It needs Python 3.10 or later and Docker Compose, and it uses the same normal Compose project as the commands below:

```bash
cd deploy && docker compose up -d --build && cd ..
python3 docs/internal/tasks/p4.2-expense-mutations/acceptance.py              # --no-tables for checks only
```

Every run uses fresh accounts and a fresh group, so runs are independent. The rest of this document explains each step and lets you repeat any of them by hand.

## Prepare the stack

Build and start the normal local stack from the revision under acceptance (see the [deployment README](../../../../deploy/README.md) for first-time setup):

```bash
cd deploy
git rev-parse HEAD                  # Record this revision in the plan
docker compose up -d --build
docker compose ps                   # backend and frontend must be healthy
```

If `groups-key-init` fails on an older `deploy/.env`, add `SHAREWISE_GROUPS_KEY_MODE=generate-if-absent` as in `.env.example` and start the stack again. If your `.env` sets another public host or HTTPS port, change `SW_HOST` and `SW_PORT` below to match.

## Define the helpers

The access token lives for five minutes and an attestation for 120 seconds. The `expense` helper therefore acquires a fresh attestation before every call, and `relogin` replaces both access tokens when a request returns `401 authentication_required`. The API helpers write the response headers to stderr and the body to stdout, so you can see the status and still pipe the body into `jq`.

```bash
SW_HOST=localhost SW_PORT=8443
SW_ORIGIN="https://$SW_HOST:$SW_PORT"

# curl inside the backend container, through the HTTPS edge.
sw_curl() {
    docker compose exec -T backend curl -q --silent --show-error --insecure --max-time 20 \
        --connect-to "$SW_HOST:$SW_PORT:frontend:443" "$@"
}

# sw_auth register|login NAME JSON: prints the access token. The cookie jar stays in the container.
sw_auth() {
    local jar="/tmp/sw-acceptance-$2.jar" csrf
    csrf=$(sw_curl --cookie "$jar" --cookie-jar "$jar" "$SW_ORIGIN/api/iam/v1/auth/csrf" | jq -r .token)
    sw_curl --cookie "$jar" --cookie-jar "$jar" -X POST -H 'Content-Type: application/json' \
        -H "Origin: $SW_ORIGIN" -H "X-XSRF-TOKEN: $csrf" --data-binary "$3" \
        "$SW_ORIGIN/api/iam/v1/auth/$1" | jq -r .accessToken
}

# sw_api TOKEN METHOD ROUTE [JSON]: a bearer call below /api.
sw_api() {
    local token=$1 method=$2 route=$3
    shift 3
    if [ $# -gt 0 ]; then set -- -H 'Content-Type: application/json' --data-binary "$1"; fi
    sw_curl --dump-header /dev/stderr -X "$method" -H "Authorization: Bearer $token" "$@" "$SW_ORIGIN/api$route"
}

# attest TOKEN: a membership attestation for $GROUP.
attest() {
    sw_curl -X POST -H "Authorization: Bearer $1" -H 'Content-Type: application/json' \
        --data-binary "{\"kind\":\"membership\",\"scope\":\"$GROUP\"}" \
        "$SW_ORIGIN/api/groups/v1/domain-principal/attestations" | jq -r .attestation
}

# expense TOKEN METHOD SUFFIX [JSON]: an expense route of $GROUP with fresh membership evidence.
expense() {
    local token=$1 method=$2 suffix=$3 attestation
    shift 3
    attestation=$(attest "$token")
    if [ $# -gt 0 ]; then set -- -H 'Content-Type: application/json' --data-binary "$1"; fi
    sw_curl --dump-header /dev/stderr -X "$method" -H "Authorization: Bearer $token" \
        -H "ShareWise-Attestation: $attestation" "$@" "$SW_ORIGIN/api/finance/v1/groups/$GROUP/expenses$suffix"
}

# psql as the application role, reading SQL from stdin.
sw_sql() {
    docker compose exec -T postgres sh -ec '
        PGPASSWORD="$(cat /run/secrets/sharewise.database.app-password)"; export PGPASSWORD
        exec psql -X -h 127.0.0.1 -U sharewise_app -d sharewise -v ON_ERROR_STOP=1'
}

# who COLUMN: SQL that shows Alice and Bob by name.
who() { echo "CASE $1 WHEN '$ALICE_ID' THEN 'Alice' WHEN '$BOB_ID' THEN 'Bob' ELSE $1::text END"; }
```

`finance_state` prints the complete committed Finance state of the group. `finance_checks` evaluates the invariants that every scenario must preserve: each version has exactly one journal entry with the same revision, expense and payer; its shares add up to its total; and the group head is the latest journal revision. Every boolean column of `finance_checks` must be `t` after every step.

```bash
finance_state() {
    sw_sql <<SQL
SELECT state, current_revision FROM finance.groups WHERE id = '$GROUP';
SELECT $(who user_id) AS actor, deleted, upstream_revision FROM finance.actors
    WHERE group_id = '$GROUP' ORDER BY actor;
SELECT revision, key, $(who payer_id) AS payer, name, description, total_amount_minor AS total,
       split_strategy, deleted
    FROM finance.expenses WHERE group_id = '$GROUP' ORDER BY revision;
SELECT expense_revision, expense_key, $(who participant_id) AS participant, amount_minor
    FROM finance.allocations WHERE group_id = '$GROUP' ORDER BY expense_revision, participant;
SELECT revision, subject, kind, $(who actor_id) AS actor, expense_key, new_state
    FROM finance.change_records WHERE group_id = '$GROUP' ORDER BY revision;
SQL
}

finance_checks() {
    sw_sql <<SQL
SELECT e.revision, count(a.participant_id) AS shares,
       e.total_amount_minor = sum(a.amount_minor) AS shares_match_total,
       c.kind, c.actor_id IS NOT DISTINCT FROM e.payer_id AS journal_actor_is_payer
    FROM finance.expenses e
    LEFT JOIN finance.allocations a
        ON a.group_id = e.group_id AND a.expense_key = e.key AND a.expense_revision = e.revision
    LEFT JOIN finance.change_records c
        ON c.group_id = e.group_id AND c.revision = e.revision AND c.expense_key = e.key
    WHERE e.group_id = '$GROUP'
    GROUP BY e.revision, e.total_amount_minor, e.payer_id, c.kind, c.actor_id
    ORDER BY e.revision;
SELECT g.current_revision = coalesce(max(c.revision), 0) AS head_is_latest_journal_entry,
       count(c.revision) = count(e.revision) AS one_version_per_journal_entry
    FROM finance.groups g
    LEFT JOIN finance.change_records c ON c.group_id = g.id
    LEFT JOIN finance.expenses e ON e.group_id = c.group_id AND e.revision = c.revision
    WHERE g.id = '$GROUP'
    GROUP BY g.current_revision;
SQL
}
```

## Set up the accounts and the group

Register both accounts, create the group as Alice, and let Bob join through an invitation. Groups learns about new accounts and Finance learns about the group and its members from events delivered after each commit. If a step reports an unknown user or a missing row right after the previous one, repeat it after a moment.

```bash
SW_RUN=$(date +%s)
SW_PASSWORD="acceptance-$SW_RUN-correct-horse-battery"
ALICE_EMAIL="alice-$SW_RUN@example.invalid"
BOB_EMAIL="bob-$SW_RUN@example.invalid"

ALICE=$(sw_auth register alice "{\"email\":\"$ALICE_EMAIL\",\"password\":\"$SW_PASSWORD\",\"displayName\":\"Alice\"}")
BOB=$(sw_auth register bob "{\"email\":\"$BOB_EMAIL\",\"password\":\"$SW_PASSWORD\",\"displayName\":\"Bob\"}")
relogin() {
    ALICE=$(sw_auth login alice "{\"email\":\"$ALICE_EMAIL\",\"password\":\"$SW_PASSWORD\"}")
    BOB=$(sw_auth login bob "{\"email\":\"$BOB_EMAIL\",\"password\":\"$SW_PASSWORD\"}")
}
ALICE_ID=$(sw_api "$ALICE" GET /iam/v1/account 2>/dev/null | jq -r .userId)
BOB_ID=$(sw_api "$BOB" GET /iam/v1/account 2>/dev/null | jq -r .userId)
echo "Alice $ALICE_ID, Bob $BOB_ID"

GROUP=$(sw_api "$ALICE" POST /groups/v1/groups '{"name":"P4.2 acceptance"}' | jq -r .id)
INVITATION=$(sw_api "$ALICE" POST "/groups/v1/groups/$GROUP/invitations" '{"maxUses":1}' | jq -r .token)
sw_api "$BOB" POST /groups/v1/invitations/redeem "{\"token\":\"$INVITATION\"}" | jq .
echo "Group $GROUP"
finance_state
```

**Expect:** the redemption reports `"outcome": "joined"`. The Finance root is `open` at `current_revision` 0, and Alice and Bob are actors with `deleted = f`. There are no versions, shares or journal entries yet.

## Scenario 1: create an equal and a fixed expense

Alice pays 10.01 for groceries split equally between both of them, and 10.00 for tickets split into fixed shares.

```bash
GROCERIES=$(expense "$ALICE" POST "" "{\"name\":\"Groceries\",\"description\":\"Weekly shop\",\"totalAmountMinor\":1001,\"splitStrategy\":\"equal\",\"participantIds\":[\"$ALICE_ID\",\"$BOB_ID\"]}" | jq -r .key)
TICKETS=$(expense "$ALICE" POST "" "{\"name\":\"Concert tickets\",\"totalAmountMinor\":1000,\"splitStrategy\":\"fixed\",\"allocations\":[{\"participantId\":\"$ALICE_ID\",\"amountMinor\":300},{\"participantId\":\"$BOB_ID\",\"amountMinor\":700}]}" | jq -r .key)
echo "Groceries $GROCERIES, tickets $TICKETS"
finance_state; finance_checks
```

**Expect over HTTP:** both requests return `201` with `Cache-Control: no-store` and a `Location` of `/api/finance/v1/groups/<group>/expenses/<key>`. The bodies contain the group, the new key and the revisions `0000000000000001` and `0000000000000002`. The REST API encodes a revision as 16 hexadecimal digits, and SQL shows the same value as a number.

**Expect in the database:** the head is 2. Groceries has version 1 with `equal`, total 1001 and the shares 501 and 500. The remainder goes to the participant whose ID sorts first in canonical lowercase form, as in [SPL-03](../p3.3-fixed-unit-accounting/specification.md), so compare `$ALICE_ID` and `$BOB_ID` to tell who receives 501. Tickets has version 2 with `fixed`, total 1000 and the shares 300 for Alice and 700 for Bob; its description is empty. The journal contains `expense create` at revisions 1 and 2 by Alice, each with the key of its expense. Both keys are UUIDv7: the 13th hexadecimal digit is `7`.

## Scenario 2: correct an expense, then repeat with the old revision

Alice raises the groceries total. She expects version 1, the revision she received at creation. Repeating the identical request must fail, because version 1 is no longer the latest.

```bash
CORRECTION="{\"expectedRevision\":\"0000000000000001\",\"name\":\"Groceries\",\"description\":\"Weekly shop and drinks\",\"totalAmountMinor\":1200,\"splitStrategy\":\"equal\",\"participantIds\":[\"$ALICE_ID\",\"$BOB_ID\"]}"
expense "$ALICE" PUT "/$GROCERIES" "$CORRECTION" | jq .
expense "$ALICE" PUT "/$GROCERIES" "$CORRECTION" | jq .
finance_state; finance_checks
```

**Expect:** the first request returns `200` with revision `0000000000000003`. The repetition returns `409` with code `finance_expense_version_conflict`. In the database, Groceries has versions 1 and 3; version 1 is unchanged, and version 3 has total 1200, the new description and the shares 600 and 600. The journal has `expense update` at revision 3 by Alice. The head is 3: the conflict wrote nothing.

## Scenario 3: the other member tries to change the expense

Bob is a member and an active Finance actor, but he did not pay for the groceries.

```bash
expense "$BOB" PUT "/$GROCERIES" "{\"expectedRevision\":\"0000000000000003\",\"name\":\"Groceries\",\"totalAmountMinor\":1,\"splitStrategy\":\"equal\",\"participantIds\":[\"$BOB_ID\"]}" | jq .
expense "$BOB" DELETE "/$GROCERIES?expectedRevision=0000000000000003" | jq .
finance_state; finance_checks
```

**Expect:** both requests return `403` with code `finance_payer_required`, even though they name the latest revision. The rows are unchanged from scenario 2 and the head is still 3.

## Scenario 4: remove the expense, then try to correct it

```bash
expense "$ALICE" DELETE "/$GROCERIES?expectedRevision=0000000000000003" | jq .
expense "$ALICE" PUT "/$GROCERIES" "{\"expectedRevision\":\"0000000000000004\",\"name\":\"Groceries\",\"totalAmountMinor\":1200,\"splitStrategy\":\"equal\",\"participantIds\":[\"$ALICE_ID\",\"$BOB_ID\"]}" | jq .
expense "$ALICE" DELETE "/$GROCERIES?expectedRevision=0000000000000004" | jq .
finance_state; finance_checks
```

**Expect:** the removal returns `200` with revision `0000000000000004`. The correction and the second removal both return `404` with code `finance_expense_not_found`, even though they expect the removal's own revision. In the database, Groceries has a version 4 with `deleted = t` that repeats the name, description, total and shares of version 3. The journal has `expense delete` at revision 4 by Alice. Versions 1 and 3 are unchanged, and the head is 4.

## Scenario 5: a participant leaves

Bob leaves the group. Alice may still correct the tickets while keeping Bob as a participant, because he already shares in them. She may not add Bob to a new expense.

```bash
BOB_MEMBERSHIP=$(sw_api "$BOB" GET "/groups/v1/groups/$GROUP/workspace" | jq -r .callerMembershipId)
sw_api "$BOB" DELETE "/groups/v1/groups/$GROUP/members/$BOB_MEMBERSHIP"
finance_state        # Repeat until Bob's actor shows deleted = t

expense "$ALICE" PUT "/$TICKETS" "{\"expectedRevision\":\"0000000000000002\",\"name\":\"Concert tickets\",\"description\":\"Bob paid his share in cash\",\"totalAmountMinor\":1000,\"splitStrategy\":\"fixed\",\"allocations\":[{\"participantId\":\"$ALICE_ID\",\"amountMinor\":300},{\"participantId\":\"$BOB_ID\",\"amountMinor\":700}]}" | jq .
expense "$ALICE" POST "" "{\"name\":\"Taxi\",\"totalAmountMinor\":2000,\"splitStrategy\":\"equal\",\"participantIds\":[\"$ALICE_ID\",\"$BOB_ID\"]}" | jq .
finance_state; finance_checks
```

**Expect:** the departure returns `204`, and Bob's actor changes to `deleted = t` with a higher `upstream_revision`. The correction returns `200` with revision `0000000000000005`; its version 5 of the tickets keeps Bob's share of 700 and has the new description. The creation returns `409` with code `finance_actor_inactive` and writes nothing: the head is 5, and there is no Taxi expense.

## Scenario 6: a request without an attestation

Alice sends a creation with her bearer but without the `ShareWise-Attestation` header.

```bash
sw_api "$ALICE" POST "/finance/v1/groups/$GROUP/expenses" "{\"name\":\"Coffee\",\"totalAmountMinor\":300,\"splitStrategy\":\"equal\",\"participantIds\":[\"$ALICE_ID\"]}" | jq .
finance_state; finance_checks
```

**Expect:** `401` with `WWW-Authenticate: Bearer`, `Cache-Control: no-store` and code `attestation_required`. The `authorization` member names the requirement `group-membership` and `path_affine` caching. Nothing is written, and the head stays at 5. The `expense` helper has followed this challenge in every earlier scenario: it acquires the attestation from the Groups issuer and sends it in the header.

## Clean up

The accounts and the group are disposable and can stay in the local database. To remove the cookie jars from the backend container:

```bash
docker compose exec -T backend rm -f /tmp/sw-acceptance-alice.jar /tmp/sw-acceptance-bob.jar
```

Finance history is append-only, so the expense rows cannot be deleted by the application role. Use `docker compose down -v` only if you intend to discard the whole local database.

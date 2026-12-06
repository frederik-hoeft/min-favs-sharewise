# P4.3a manual acceptance runbook

This runbook covers the four manual scenarios of the [acceptance gate](specification.md#acceptance-gate) on the local Compose stack. Two disposable accounts, Alice and Bob, use one group. Alice creates the group and reads it at revision zero, then creates, corrects and removes an expense. Bob joins afterwards, shares in a second expense he did not pay, and reads the group both currently and at a revision from before he joined. Record the outcome of each scenario in [Phase G of the plan](plan.md#phase-g---aggregate-acceptance).

The requests go through the HTTPS edge exactly as in the [P4.2 acceptance runbook](../p4.2-expense-mutations/acceptance-runbook.md), which this runbook builds on for the stack, the helpers and the Finance state queries.

## Run it as a script

[acceptance.py](acceptance.py) runs the setup and the four scenarios and exits non-zero if any check fails. It imports the [P4.2 script](../p4.2-expense-mutations/acceptance.py) for the requests through the edge, the accounts, attestations, reporting and the committed Finance state, without changing it.

The script checks in two steps:

1. After every write, it compares the committed Finance state of the group with a state built by hand, as the P4.2 script does, including the P4.2 invariant queries.
2. It then compares every read body in full with the body the specification derives from those committed rows: revision resolution and lifecycle, effective versions with the metadata of their own journal entry, actor sets with current status, the complete journal and the Expense history. `createdAt` is compared with the stored `created_at` in the format the API writes. A detail or Expense history without a match must be `404 finance_expense_not_found`.

It needs Python 3.10 or later and Docker Compose:

```bash
cd deploy && docker compose up -d --build && cd ..
python3 docs/internal/tasks/p4.3a-expense-queries/acceptance.py              # --no-tables for checks only
```

Every run uses fresh accounts and a fresh group. The accounts are registered by the P4.2 helper and therefore have `p42-` e-mail addresses. Access tokens live for five minutes, which a run on a healthy stack stays well within; a run that takes longer fails with `401 authentication_required` and must be repeated.

## Repeat a step by hand

Prepare the stack and define the helpers as in the P4.2 runbook's sections [Prepare the stack](../p4.2-expense-mutations/acceptance-runbook.md#prepare-the-stack) and [Define the helpers](../p4.2-expense-mutations/acceptance-runbook.md#define-the-helpers), in one shell session in `deploy/`. Then add a read helper. It acquires fresh membership evidence for every call unless the third argument is `none`, and it appends the bound when the fourth argument is set:

```bash
# finance TOKEN ROUTE [none] [BOUND]: a Finance read of $GROUP, for example: finance "$BOB" /history "" 0000000000000001
finance() {
    local token=$1 route=$2 attestation=()
    if [ "${3:-}" != none ]; then attestation=(-H "ShareWise-Attestation: $(attest "$token")"); fi
    sw_curl --dump-header /dev/stderr -H "Authorization: Bearer $token" "${attestation[@]}" \
        "$SW_ORIGIN/api/finance/v1/groups/$GROUP$route${4:+?maxRevision=$4}"
}
```

Set up the accounts as in the P4.2 section [Set up the accounts and the group](../p4.2-expense-mutations/acceptance-runbook.md#set-up-the-accounts-and-the-group), with one difference: stop after creating the group and the invitation. Bob redeems the invitation only in scenario 3. Run `finance_state` and `finance_checks` after every write, as in P4.2.

## Scenario 1: a new group at revision zero

```bash
finance "$ALICE" /actors | jq .
finance "$ALICE" /expenses | jq .
finance "$ALICE" /history | jq .
```

**Expect:** each returns `200` with `Cache-Control: no-store`, the group ID, revision `0000000000000000` and state `open`. `/actors` lists Alice as `active`; the list and the journal have no items; the list's `actors` contain only Alice, as the caller. A detail of any key is `404 finance_expense_not_found`.

## Scenario 2: create, correct and remove an expense

Alice creates `Groceries` for 10.01 with herself as the only participant, renames it to `Groceries and drinks` with a total of 12.00, and removes it. This yields revisions 1, 2 and 3. After each step, read the list, the detail, the journal and the Expense history, without a bound and at the previous revision:

```bash
GROCERIES=$(expense "$ALICE" POST "" "{\"name\":\"Groceries\",\"description\":\"Weekly shop\",\"totalAmountMinor\":1001,\"splitStrategy\":\"equal\",\"participantIds\":[\"$ALICE_ID\"]}" | jq -r .key)
for bound in "" 0000000000000000; do
    for route in /expenses "/expenses/$GROCERIES" "/expenses/$GROCERIES/history" /history; do
        finance "$ALICE" "$route" "" "$bound" | jq -c .
    done
done
expense "$ALICE" PUT "/$GROCERIES" "{\"expectedRevision\":\"0000000000000001\",\"name\":\"Groceries and drinks\",\"totalAmountMinor\":1200,\"splitStrategy\":\"equal\",\"participantIds\":[\"$ALICE_ID\"]}" | jq .
expense "$ALICE" DELETE "/$GROCERIES?expectedRevision=0000000000000002" | jq .
```

Repeat the read loop after the correction with the bound `0000000000000001` and after the removal with `0000000000000002`.

**Expect:**

| After | Current reads | Reads at the previous revision |
| --- | --- | --- |
| Creation (head 1) | The list and the detail show version 1, whose `change` names Alice, revision 1 and the journal entry's `createdAt`. Journal and Expense history contain `create` at 1. | At 0: empty list and journal; detail and Expense history `404`. |
| Correction (head 2) | The list and the detail show version 2 with `change.revision` 2, the new name, total 1200 and `description: null`. Journal and Expense history contain `update` at 2 and `create` at 1; the entry at 1 keeps the old name `Groceries`. | At 1: version 1 with its own `change`; one journal entry. |
| Removal (head 3) | The list is empty and the detail `404`. Journal and Expense history contain `delete` at 3 with the tombstone's name and total, then 2 and 1. | At 2: version 2; two journal entries. |

`createdAt` is UTC with `Z`, and the same revision has the same `createdAt` in `change` and in the journal. Every snapshot names revision and state `open` of the bound, or the head without one.

## Scenario 3: the second member reads before they joined

Bob redeems the invitation; repeat `finance_state` until his actor appears. Alice then creates `Concert tickets` at revision 4 with fixed shares of 300 for herself and 700 for Bob, so Bob has a share but no expense of his own. Bob reads the group currently and at revision 1, from before he joined:

```bash
sw_api "$BOB" POST /groups/v1/invitations/redeem "{\"token\":\"$INVITATION\"}" | jq .
finance_state                       # Repeat until Bob is an actor with deleted = f
TICKETS=$(expense "$ALICE" POST "" "{\"name\":\"Concert tickets\",\"totalAmountMinor\":1000,\"splitStrategy\":\"fixed\",\"allocations\":[{\"participantId\":\"$ALICE_ID\",\"amountMinor\":300},{\"participantId\":\"$BOB_ID\",\"amountMinor\":700}]}" | jq -r .key)
finance "$BOB" /actors | jq .
for route in /expenses "/expenses/$TICKETS" "/expenses/$TICKETS/history" /history; do finance "$BOB" "$route" | jq -c .; done
for route in /expenses "/expenses/$GROCERIES" "/expenses/$GROCERIES/history" /history; do
    finance "$BOB" "$route" "" 0000000000000001 | jq -c .
done
```

**Expect:** Bob is admitted on every route. `/actors` lists Alice and Bob as `active` at head 4. The detail of the tickets lists both shares in canonical UUID order and `participantCount` 2, and its `actors` contain Alice and Bob. At revision 1 Bob sees `Groceries` version 1, the journal entry `create` at 1, and the Expense history of the groceries. The list's `actors` there contain Alice and Bob, the caller, with their current status, although Bob had no actor at revision 1.

## Scenario 4: no attestation and a bound above the head

```bash
for route in /actors /expenses "/expenses/$TICKETS" "/expenses/$TICKETS/history" /history; do
    finance "$BOB" "$route" none | jq -c .
done
finance "$BOB" /expenses none 0000000000000005 | jq -c .
for route in /expenses "/expenses/$TICKETS" "/expenses/$TICKETS/history" /history; do
    finance "$BOB" "$route" "" 0000000000000005 | jq -c .
done
finance "$BOB" /actors "" 0000000000000005 | jq -c .
finance_state; finance_checks
```

**Expect:** without an attestation, every route returns `401 attestation_required` with `WWW-Authenticate: Bearer`, `Cache-Control: no-store`, requirement `group-membership` and `path_affine` caching. Without an attestation, a bound above the head also yields this challenge, because the range is checked only after admission. With evidence, the bound `0000000000000005` is `400 finance_invalid_revision` on the four bounded routes. `/actors` ignores it and returns the current actor list. The Finance state is unchanged at head 4.

## Clean up

Remove the cookie jars as described in the P4.2 runbook's section [Clean up](../p4.2-expense-mutations/acceptance-runbook.md#clean-up). The script removes its own.

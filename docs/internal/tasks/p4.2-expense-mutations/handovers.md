# P4.2 handover notes

These notes carry out the handovers listed under [Coordination](specification.md#coordination) in the specification. The maintainer sends each section to its owner and records the answer in [Phase K of the plan](plan.md#phase-k---independent-review-and-merge). They describe the state of `task/p4.2-expense-mutations` at its integration with P4.1b and `main`.

## P4.1b owner

P4.2 builds on P4.1b and has merged `task/p4.1b-shared-writes` up to `3a2fe24` ("P4.1b: mark P4.1 complete"), including the follow-ups C1 to C3.

- **WRT-01 to WRT-05.** The [shared write requirements](specification.md#required-write-capability) of P4.2 are met by P4.1b as merged: the latest version with its shares and deletion flag in the caller's segment, one append for version, shares and journal entry, invariant violations that throw, no segment or revision handling of its own, and a journal typed by subject. P4.2 also uses the application-generated UUIDv7 keys of C1 (`UuidV7Generator`) instead of the former `newExpenseKey`; P4.2's design decision D6 is amended accordingly. Please confirm that this agreement matches your view, so the plan can record it.
- **A failing test in C3.** `JooqFinancialHistoryStoreE2E.occupiedLifecycleRevisionRejectsExpenseAppendAndRollsBackPartialWrites` fails on the P4.1b branch at `3a2fe24` itself. Line 230 compares a jOOQ `Result` with a plain sublist, and `Result.equals` accepts only another `Result`. P4.2 carries this minimal fix, which merges cleanly if P4.1b applies the same change:

    ```java
    // A jOOQ Result equals only another Result, so compare plain lists of the records.
    assertEquals(List.copyOf(originalJournal), after.subList(0, 2));
    ```

- **Merge order.** P4.2 proposes that P4.1b merges into `main` first and P4.2 afterwards, so each merge request shows only its own changes. Please tell us when P4.1b is merged. If P4.1b changes again before that, P4.2 merges it again.

## P4.3 (same maintainer)

P4.3 starts from the merged P4.2 (Q7) and needs no message; this is the checklist for its start.

- The monetary columns use `finance.payment_minor1` (total) and `finance.payment_minor0` (share) from migration `V202612010910__finance_payment_domains`, and the Finance jOOQ metadata is regenerated for them. Aggregates such as balances are not narrowed to these domains.
- Expense versions, their stored shares and journal entries are the input of the reads. A removal is a version with `deleted = true` that repeats the preceding version's terms and shares; the latest version of a removed key is that tombstone. Every version has exactly one journal entry with the same revision, authored by the payer.
- The `Location` of a created expense, `/api/finance/v1/groups/{groupId}/expenses/{key}`, names the detail resource that P4.3a makes readable.

## P4.4c owner

The three mutation routes are implemented as specified in the [Phase 4 REST contract](../../integration/phase-4-foundation.md#routes-and-operations), with these details for live conformance:

| Route | Success |
| --- | --- |
| `POST /api/finance/v1/groups/{groupId}/expenses` | `201` `ExpenseMutationResult`, `Location` of the expense, `Cache-Control: no-store` |
| `PUT .../expenses/{expenseKey}` | `200` `ExpenseMutationResult`, `Cache-Control: no-store` |
| `DELETE .../expenses/{expenseKey}?expectedRevision=R` | `200` `ExpenseMutationResult`, `Cache-Control: no-store` |

- **Authorization.** Every route requires a primary IAM bearer and a Group membership attestation for the group in the path, sent in the `ShareWise-Attestation` header. Without it the route answers `401 attestation_required` with requirement ID `group-membership` and `path_affine` caching. A missing, invalid or expired bearer receives the existing `401` responses of the ingress.
- **Revisions** are 16 lowercase hexadecimal digits, both in `expectedRevision` and in the result. The expected revision is the one of the expense's latest version, not the group head.
- **Problem codes** after admission: `409 finance_group_not_ready`, `409 finance_group_not_open`, `409 finance_actor_not_ready` and `409 finance_actor_inactive` (caller or participant), `404 finance_expense_not_found` (also for removed expenses), `403 finance_payer_required`, `409 finance_expense_version_conflict`. An unexpected failure, including a failed commit, is the generic `500 internal_error`; it is never retried by the server.
- **Input errors** are `400 validation_failed` with `{ field, code, message }` entries, at most 100, using request property names and indices such as `allocations[1].amountMinor`. Malformed JSON, unknown properties, repeated properties, non-integer amounts and integers of more than 1000 digits are `400 malformed_request`. A body on `DELETE` and unknown query parameters are ignored, as on the Group routes.
- **Caching.** Success responses send `Cache-Control: no-store`; problem responses keep the security chain's non-cacheable defaults.

## P4.5 owner

- **Division of work (Q2).** P4.2 enforces membership evidence on all three expense routes and returns the standard challenge, so the API is never merged unprotected. P4.5 keeps the frontend's Finance authorization adapters and the live and deployed authorization acceptance. Finance's expense mutations are the first production consumer of Group attestations.
- **Freshness (Q2b).** Expense mutations do not additionally verify current membership with Group Management. An attestation stays valid for its lifetime of 120 seconds plus verifier skew, so a removed member's evidence can outlive the removal. The Finance actor check under the group lock rejects that member as soon as Finance has applied the removal event. The [specification](specification.md#freshness-of-membership) explains this decision.

## P5.1a owner

- **Payment domains.** `finance.payment_minor0` (nonnegative) and `finance.payment_minor1` (positive), both at most 2147483647 on `int8`, exist since `V202612010910__finance_payment_domains`. Settlement amounts should use `payment_minor1` as the [P5 monetary contract](../../integration/phase-5-foundation.md#shared-monetary-storage-contract) specifies, without new upper-bound DDL.
- **Migration order (U2).** P5.1a's Finance migration must sort after `V202612010910`; never rewrite the applied migration. `FinanceExpenseSchemaE2E` asserts the current domains and their boundaries.

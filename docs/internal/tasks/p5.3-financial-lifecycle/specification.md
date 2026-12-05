# P5.3 - Financial lifecycle: specification

**Status:** Draft for review; P5.3a (close/reopen) specified in full, P5.3b (archive) outlined; P5.2's `BalanceReader` is merged and P5.3b is refined against it. **Scope:** [P5.3](../backlog.md#phase-5---settlements-and-financial-lifecycle-vertical-slice). **Plan:** [Implementation plan](plan.md). **Workflow:** [AI development workflow](../../../development/ai-development-workflow.md).

The binding contracts are the [Phase 5 foundation, financial lifecycle](../../integration/phase-5-foundation.md#financial-lifecycle) and its [REST handoffs](../../integration/phase-5-foundation.md#rest-and-frontend-handoffs), the [Phase 4 foundation](../../integration/phase-4-foundation.md), the [P4.5 authorization matrix](../p4.5-finance-authorization/specification.md#d1---authorization-matrix) and the [distributed authorization architecture](../../../architecture/distributed-authorization.md). This specification defines their lifecycle provider.

## Starting point and boundaries

| Building block | State on `main` |
| --- | --- |
| Root store (P3.4) | `FinancialGroupStore.lockExisting`, `requireReady`, `advanceRevision`; the root row carries `state` and `current_revision`. No business operation changes `state` after activation yet. |
| Ledger (P4.1b, P5.1b) | `FinancialLedgerStore.append` is the only journal writer; `FinancialChange` is sealed and permits `MonetaryChange` only. The schema already allows `subject = group`, `kind = update`, `new_state` in `open`/`closed`/`archived`. |
| Reads (P4.3a, P5.1c) | The journal already projects group entries (`GroupJournalEntry`, `GroupEntryDto`); snapshots report `state`. |
| Lifecycle enforcement of monetary writes (P4.2, P5.1b) | Expense writes require `open`; Settlement writes reject `archived`. They read the materialized root state under the lock, so a committed transition takes effect for every later write. |
| Frontend (P5.4b) | Implemented against mocks: `POST …/transitions` with `{ newState, expectedRevision }`, expects `200` with `{ groupId, revision, state }` and handles the P5 codes. |

P5.3a adds the shared lifecycle operation, the root-store state transition and the typed lifecycle journal subject, and implements close and reopen. P5.3b extends the **same** operation with archival. No migration, generated-source change, new dependency or public cross-module API is expected.

## Design decisions

### D1 - Authorization: administrator attestation, active actor under the lock

Following P4.5 D1/D2 and the P2.2e lesson, the operation calls the published capabilities directly; there is no admission facade. The lifecycle service calls `GroupAuthorizationContext.requireAdministrator(groupId)` first. Missing evidence is the shared `401 attestation_required` challenge (`group-membership`, `path_affine`), invalid evidence `401 invalid_attestation`; valid member-only evidence is `InsufficientPermissions`, answered as terminal `403 finance_administrator_required` (resolves P4.5 Q1). Whichever of P4.5 and P5.3a merges first adds that branch to `FinanceProblems`; the other rebases. The caller's active Finance actor is checked **inside** the write segment after the root lock, like monetary writes, with no preflight. Close and reopen make **no** synchronous Group call; archive adds `verifyCurrent` in P5.3b.

### D2 - One lifecycle operation and its order of checks

`LifecycleService.transition(command)` runs in this order; every rejection has no effect:

1. Administrator evidence (D1) → `NotAdmitted`.
2. Input validation: `newState` is one of `open`, `closed`, `archived`; `expectedRevision` is a canonical revision token decoded with `FinancialRevisionCodec` (not `ExpectedRevision.decode`, which requires a positive entity version), **zero permitted** → `InvalidInput` (`400 validation_failed`).
3. One write segment (`Transactions.executeWrite`): `lockExisting(groupId).requireReady()` → `GroupNotReady`.
4. Caller actor under the lock: missing → `ActorNotReady`, removed → `ActorInactive` (the shared codes).
5. Current state `archived` → `GroupArchived` (terminal).
6. `expectedRevision` equals the locked current revision, else `GroupRevisionConflict`.
7. Allowed transition (D3), else `InvalidTransition`. In P5.3a, the target `archived` is answered `InvalidTransition` until P5.3b replaces that branch.
8. `advanceRevision` once, `FinancialGroupStore.transition(advanced, newState)`, then `FinancialLedgerStore.append` with the snapshot returned by `transition` and a `LifecycleChange`.
9. After the physical commit, return the committed `Snapshot` built inside the operation: requested group, the exact successor of `expectedRevision`, and `newState`. No post-commit read.

Head before transition (6 before 7) matches the implemented P5.4b fixture: a client that reviewed an older state always reloads first. The caller's actor is checked before the archived state, whereas Settlement writes check archived first; both are rejections without effect, and the lifecycle follows the foundation's readiness-then-caller order. A failed commit propagates as an unexpected failure (`500`), never as a typed rejection, and is not retried; the client reconciles its outcome through authorized reads (foundation: uncertain outcome).

### D3 - Allowed transitions

| From \ to | `open` | `closed` | `archived` |
| --- | --- | --- | --- |
| `open` | invalid (no-op) | close | P5.3b: archive if every balance is zero |
| `closed` | reopen | invalid (no-op) | P5.3b: archive if every balance is zero |
| `archived` | `GroupArchived` | `GroupArchived` | `GroupArchived` |

A pure policy function (`LifecyclePolicy`) decides this table; it is unit-tested exhaustively.

### D4 - Root store extension

`FinancialGroupStore.transition(FinancialGroup advanced, FinancialGroupState newState)` updates the materialized state of the locked root and returns the resulting snapshot. It keeps the store's contract: active caller-owned segment, caller holds the lock, no commit, no revision change. The update is conditioned on the expected id, revision and previous state and fails loudly (`IllegalStateException`) if the stored root no longer matches. It rejects `PROVISIONING` as source or target and an unchanged state (`IllegalArgumentException`); it does not decide business transitions (D3).

### D5 - Typed lifecycle journal subject

`FinancialChange` gains a second permitted record, `LifecycleChange(groupId, revision, newState)`; `newState` is never `PROVISIONING`. The ledger adapter's exhaustive switch writes it as one `change_records` row: `subject = group`, `kind = update`, `new_state`, `expense_key` and `settlement_key` null, actor = caller. `append` applies the same coordinate guard as monetary changes (the change's group and revision match the passed snapshot and the stored root head) and additionally requires, in the same probe, that the stored state already equals `newState` (it is written by D4 first), so a journal entry never contradicts the materialized state. The previous state stays derived (foundation).

### D6 - REST contract

`POST /api/finance/v1/groups/{groupId}/transitions` with body `{ "newState": "closed", "expectedRevision": "000000000000000c" }`.

- Success: `200`, `Cache-Control: no-store`, body `{ "groupId", "revision", "state" }` (the committed Snapshot, D2.9).
- Failures (problem+json): challenge `401`; `403 finance_administrator_required`; `400 validation_failed` with field errors for `newState`/`expectedRevision`; `409 finance_group_not_ready`, `finance_actor_not_ready`, `finance_actor_inactive`, `finance_group_archived`, `finance_invalid_transition`, `finance_group_revision_conflict`. P5.3b adds `409 finance_group_unsettled` and `503 finance_authority_unavailable`.
- The path's group ID is parsed before dispatch (syntax only, as for every Finance route). The body is bound as two plain strings, without `@Valid` or an enum type, and its fields are validated inside the admitted operation, as for Settlements; the P4.5 route guard therefore sees the challenge for `{}`.

The authorization failures are mapped through the shared `FinanceProblems` (P4.5 D2), extended with the administrator `403`. The readiness, actor and archived mappings move from `MonetaryProblems` into `FinanceProblems` unchanged, so `MonetaryProblems` and `LifecycleProblems` share them instead of copying them. `finance_administrator_required | 403` is added to the Phase 5 foundation's error table.

### D7 - P5.3b archive (outline)

Archive extends D2 rather than adding a second command: before step 3, `GroupAuthorizationPort.verifyCurrent(groupId)` outside any segment; the result must name the admitted caller, the group and `ADMIN`. `INELIGIBLE` or a non-admin result: `403 finance_administrator_required`; `UNAVAILABLE` or a mismatching result: `503 finance_authority_unavailable`; no fallback to the attestation, no segment. Under the lock, after step 7, P5.2's in-segment balance capability must report every exact position (including inactive actors) as zero, else `409 finance_group_unsettled`. Finalized once P5.2's capability is agreed.

## Verification and acceptance

| ID | Scenario | Expected | Level |
| --- | --- | --- | --- |
| LC-01 | Policy table D3, every pair including provisioning rejection. | Exactly the listed outcomes. | Unit |
| LC-02 | Close at head 0 and at head n; reopen. | State, revision n+1, one `group/update` journal entry with `new_state`, actor = caller, all in one commit; Snapshot = successor and new state. | E2E |
| LC-03 | Stale head; same-state; target `archived` (P5.3a); from `archived`. | `GroupRevisionConflict`, `InvalidTransition`, `InvalidTransition`, `GroupArchived`; state, head and journal unchanged. | Integration/E2E |
| LC-04 | Member attestation; no attestation; removed caller actor; missing actor; provisioning root. Closes P4.5 FA-05 for close/reopen. | `403 finance_administrator_required`; `401` challenge; `finance_actor_inactive`; `finance_actor_not_ready`; `finance_group_not_ready`; no effect. | HTTP E2E |
| LC-05 | Two concurrent closes with the same expected head, queued behind a held root lock; the same close sent twice. | One commits; the other gets `GroupRevisionConflict` (head checked before transition), never two entries. | HTTP E2E |
| LC-06 | Failure after `append` before commit. | Rollback leaves state, head and journal unchanged. | Unit (recording stores); PostgreSQL rollback of the shared segment is covered by the P4.1b ledger E2E |
| LC-07 | Closed group: Expense write rejected `finance_group_not_open`, Settlement write accepted; after reopen Expense write accepted. | Lifecycle enforced through the materialized state. | HTTP E2E |
| LC-08 | Journal and snapshots after transitions. | `GET /history` shows the group entries; read snapshots report the new state. | HTTP E2E |
| LC-09 | Store contract D4/D5: mismatching snapshot, provisioning, unchanged state, journal state contradiction, no active segment. | Translated `InvalidDataAccessApiUsageException`, nothing written. | Integration |
| LC-10 | Route inventory (P4.5 FA-01). | `POST …/transitions` challenges without attestation. | HTTP E2E |
| LC-11 | Frontend P5.4b against the real provider. | Close/reopen succeed; acknowledgment decodes; errors show their messages. | Manual |
| LC-12 | Statement budget of a close. | Six Finance statements: lock, caller actor, advance, state change, journal probe, journal insert. | HTTP E2E |
| LC-13 | Membership replication on a closed group (Q3). | Actor projection continues; lifecycle unchanged. | Covered by the existing projection, which never reads the lifecycle state; no new test. |

P5.3a is accepted when LC-01 to LC-11 pass, the pipeline is green, an independent review has no unresolved findings, and the [persistence](../../../architecture/persistence.md) documentation describes the lifecycle write. P5.3b has its own acceptance after P5.2.

## Coordination

| Counterpart | Agreement |
| --- | --- |
| P4.5 (same owner) | `finance_administrator_required` resolves Q1; whichever branch merges first adds the administrator `403` to `FinanceProblems`; the route inventory lists `POST …/transitions` once both are on `main`. |
| P5.1b (Frederik) | `FinancialChange` gains `LifecycleChange`; the ledger adapter's switch handles it. No change to `MonetaryMutationProtocol`. |
| P5.2 owner | In-segment balance capability for P5.3b (D7). |
| P5.4b (Frederik) | Request and response shape D6 match the implemented client (`decodeLifecycle` checks the exact successor). The fixture's admin denial `403 admin_required` becomes `finance_administrator_required`; the UI already treats every `403` as a denial. In P5.3a the UI's archive preparation needs `GET /balances` (P5.2), so archive is not reachable before P5.2. |

## Open questions

| ID | Question | Proposal |
| --- | --- | --- |
| Q1 | Check order head before transition (D2)? | Yes, matching the P5.4b fixture. |
| Q2 | Does `archived` as target in P5.3a answer `InvalidTransition`? | Yes, until P5.3b. The UI does not reach the request before P5.2's balances exist. |
| Q3 | Does a closed group allow membership replication? | Yes, unchanged (foundation): the projection writes actors, not lifecycle. |

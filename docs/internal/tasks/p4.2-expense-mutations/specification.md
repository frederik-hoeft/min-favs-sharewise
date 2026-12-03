# P4.2 - Expense mutation operations and HTTP API: specification

**Status:** Approved by the maintainer (2026-11-30), including the [decisions on Q1 to Q7](#decided). No code is implemented. Work that needs P4.1b waits for that task and for its owner's agreement on the [required write capability](#required-write-capability). **Scope:** [P4.2](../backlog.md#phase-4---expenses-history-and-balances-vertical-slice) as one task on one branch: the constituent bounds migration, P4.2a (create) and P4.2b (correct and remove). **Shared contract:** the [Phase 4 foundation](../../integration/phase-4-foundation.md) is authoritative for the business rules, the REST representation and the error codes; this specification turns the P4.2 part into verifiable requirements and records the decisions the foundation leaves to the provider. **Workflow:** [AI development workflow](../../../development/ai-development-workflow.md); the implementation plan follows after approval.

## Goal and scope

An authorized group member can record an expense they paid, correct it and remove it through the Finance HTTP API. Every accepted request commits exactly one financial revision, one complete immutable expense version with its shares, and one journal entry, all together or not at all. Every rejected request leaves the financial state unchanged and tells the client, through a typed code, what it can do next.

Creation, correction and removal share the same admission, validation, lock protocol and write path. They differ only in a few checks under the lock, which is why P4.2a and P4.2b are specified together.

### Starting point

| Capability | State on `main` (`6a3ea45`) |
| --- | --- |
| Group root, lock and revision allocator (P3.1, P3.4) | Available: `FinancialGroupStore.lockExisting`, `FinancialGroupLookup.requireReady`, `advanceRevision`. |
| Retained actors (P3.2) | Available: `FinancialActorStore.find` for a single actor; no lookup for a set of actors. |
| Accounting values and split calculation (P3.3) | Available: `Money`, `ExpenseAmount`, `SplitCalculator`, `FinancialRevisionCodec`. |
| Expense, allocation and journal tables (P4.1a) | Available with generated jOOQ metadata. Amount columns use the unbounded `bignatural0`/`bignatural1` domains. No application code writes them. |
| Shared write persistence (P4.1b) | **Not implemented**; developed by another team member as a separate task ([Q1](#decided)). |
| Group attestations and challenge protocol (P2.5) | Available: `GroupAuthorizationContext.requireMember`, `AttestationProblems`. No production consumer yet; live Finance integration is P4.5 ([Q2](#decided)). |
| Strict JSON decoding | Available globally: unknown properties, scalar coercion and fractional numbers for integer fields are configured to be rejected. |
| Frontend consumer (P4.4a) | Implemented against fixtures; it fixes the wire format this API must satisfy. |

### Included

- A Finance migration to the bounded payment domains, regenerated jOOQ metadata and adapted schema tests.
- Expense name and description values with the shared Unicode text policy.
- Application operations for creation, correction and removal, with typed failures.
- The three mutation routes with their request decoding, response DTO and problem mapping.
- Actor lookup for a set of group members, as an extension of the existing actor port.
- Unit, PostgreSQL Integration, E2E and HTTP tests, and reconciliation of the steady-state documentation.

### Excluded

- The shared write capability itself (P4.1b).
- Reads of any kind: lists, detail, actors, history and balances (P4.3).
- Settlements, lifecycle transitions and their journal variants (P5).
- Frontend changes, and live frontend integration with deployed acceptance (P4.4c).
- Idempotency keys, automatic retries, payer transfer, administrative overrides, percentage splits, attachments and currencies.
- Organizational membership checks beyond the admitted attestation, such as a fresh authority check ([Q2b](#decided)).
- Frontend adapters, live and deployed authorization acceptance (P4.5).

## Architectural solution

An HTTP adapter decodes the request and dispatches one operation. The operation checks authorization, validates the input, and then runs one transaction segment in which everything that depends on mutable state is decided under the group's root lock.

```mermaid
sequenceDiagram
    participant C as Client
    participant H as HTTP adapter
    participant S as Expense operation
    participant G as Group authorization evidence
    participant DB as Finance persistence (one segment)

    C->>H: POST / PUT / DELETE
    H->>H: decode structure and identifiers
    H->>S: immutable command
    S->>G: requireMember(groupId)
    S->>S: validate text, amounts and split input
    S->>DB: lock existing root
    S->>DB: readiness, open state, caller actor
    S->>DB: latest version, payer, expected revision
    S->>DB: eligibility of introduced participants
    S->>DB: advance revision once
    S->>DB: append version, shares and journal entry
    DB-->>S: commit
    S-->>H: key and committed revision
    H-->>C: 201 / 200
```

### Responsibilities

| Component | Responsibility |
| --- | --- |
| HTTP adapter (`finance.internal.api`) | Routes, request decoding, canonical identifiers and revision tokens, response DTO, mapping of typed failures to `ProblemDetail`, choice of the attestation cache affinity. No business decision. |
| Expense operations (operation-scoped application services) | Authorization requirement, input validation, transaction boundary, order of checks, participant policy, choice between copying and calculating shares, typed outcome. |
| Expense values | Normalized name and description, split input; independent of HTTP and persistence. |
| Root and actor ports (P3) | Root lock, readiness, revision advancement and actor state. Extended by a set-based actor lookup. |
| Write capability (P4.1b) | Latest-version read and atomic append inside the caller's segment, as required [below](#required-write-capability). |

Finance consumes other modules only through published APIs. Its `allowedDependencies` grow by `groups` (authorization context), `identity` (caller identity) and the shared named interfaces `claims`, `identifiers`, `validation` and `web`. Finance still publishes no Java API, reads no Group or IAM table, and makes no synchronous authority call inside a transaction.

### Required write capability

P4.1b provides the shared write capability. P4.2 depends on the following contract and on nothing else of it. It is P4.2's requirement on P4.1b and needs the agreement of its owner; if the agreed contract differs, this section is reviewed again before the dependent implementation. Work that commits or reads expense versions waits until P4.1b is merged. The migration, the input values, the request decoding, the problem mapping and tests against a recording fake do not wait.

| ID | Contract |
| --- | --- |
| WRT-01 | **Latest version:** for a group and expense key, return the version with the greatest revision, including its shares and its deletion flag, or nothing. A deleted version is returned as such, never replaced by an earlier live one. The read happens in the caller's segment, after the root lock, in its own statement. |
| WRT-02 | **Append:** one call persists a complete expense version, all its shares and its single journal entry at the revision the caller obtained from `advanceRevision`. It is not possible to write one of the three without the others. |
| WRT-03 | **Invariants:** the append accepts only versions with at least one share, distinct participants, shares that sum to the total, and a journal kind that is `delete` exactly for a deleted version. A violation is a programming error and throws; it is never reported as an expected outcome. |
| WRT-04 | **Transaction:** the capability never starts, commits or nests a segment, never advances a revision and never retries. Any failure propagates to the transaction owner. |
| WRT-05 | **Extensibility:** the journal entry is typed by subject so that P5 can add settlements and lifecycle changes without a second journal writer. |

## Requirements

### Constituent bounds migration

| ID | Requirement |
| --- | --- |
| EXM-M01 | One additive Finance migration creates the domains `finance.payment_minor0` on `finance.bignatural0` and `finance.payment_minor1` on `finance.bignatural1`, each with a named check `VALUE <= 2147483647`. `USAGE` is revoked from `PUBLIC` and granted to `sharewise_app`, as for the existing Finance domains. |
| EXM-M02 | The migration changes `finance.expenses.total_amount_minor` to `payment_minor1` and `finance.allocations.amount_minor` to `payment_minor0`. The stored representation stays `int8`. Revision columns, other columns, keys, foreign keys, append-only privileges and applied migrations are unchanged. |
| EXM-M03 | Existing rows within the bound are preserved exactly. If a row exceeds the bound, the migration fails and leaves the database at the previous version; it never truncates, clamps or deletes amounts. |
| EXM-M04 | The Flyway version sorts after every migration on `main` at merge time. Finance jOOQ metadata is regenerated from the migrated database and committed unedited; the freshness check passes. |
| EXM-M05 | `FinanceExpenseSchemaE2E` is adapted to the new column domains and boundaries: zero is accepted for shares only, 2147483647 is accepted, 2147483648 is rejected with `23514`. Its other cases and the version-pinned P4.1a upgrade test remain. |

The domains follow the newer [P5 monetary contract](../../integration/phase-5-foundation.md#shared-monetary-storage-contract). They supersede the wording in P3.3 (DB-01), which described the same bound as additional check constraints on the existing domains.

### Authorization and admission

| ID | Requirement |
| --- | --- |
| EXM-A01 | All three routes require a verified primary IAM bearer. The caller's identity comes from the admitted primary credential only. No request field can select the payer, the journal author or the group role. |
| EXM-A02 | Each operation requires admitted membership evidence for the group in the path before it reads any Finance state or performs any effect. Any group role is sufficient. Missing evidence yields the standard `401 attestation_required` challenge with a stable requirement ID and `path_affine` caching, because the group ID is part of the path. |
| EXM-A03 | An admitted caller without evidence for this group learns nothing about the group, its readiness or its expenses. Not-ready, not-found and all other domain outcomes occur only after admission. |
| EXM-A04 | Order of evaluation: credentials at ingress, then request structure and path identifiers, then membership evidence, then input validation, then state under the lock. Rejecting a malformed request before the membership check reveals nothing, because it uses the request alone. |
| EXM-A05 | The caller must also be an active Finance actor in the group. Actor state is checked under the lock and never replaces the attestation. Operations never create, refresh or repair actors or roots. |

### Input

| ID | Requirement |
| --- | --- |
| EXM-I01 | **Name:** validate the raw text with `UnicodeTextValidator` (single line), then normalize with `String.strip()`. The result has 1 to 128 Unicode code points and at least one letter or number. |
| EXM-I02 | **Description:** optional. Validate the raw text (line breaks `LF` and `CRLF` allowed), then strip. The result has at most 1024 code points; an empty result is stored as `null`. |
| EXM-I03 | **Amounts:** JSON integer tokens. The total is in `1..2147483647`, each fixed share in `0..2147483647`. Fractional or exponent notation, quoted numbers and other token types are rejected as malformed. An integer outside the range is a field error and is never truncated; an integer of more than 1000 digits exceeds the shared parser limit and is malformed. A repeated property of one JSON object is malformed as well. *(Parser limit and repeated properties added by the maintainer before Gate D, 2026-12-01.)* |
| EXM-I04 | **Split:** `equal` requires `participantIds` and no `allocations`; `fixed` requires `allocations` and no `participantIds`. An unknown strategy, a missing list or a list belonging to the other strategy is a field error, so an ambiguous request never falls back to one interpretation. |
| EXM-I05 | **Participants:** a nonempty list of distinct UUIDs. The payer may but need not participate. Fixed shares must sum exactly to the total. Shares are computed and checked by `SplitCalculator`; there is no second implementation. |
| EXM-I06 | **Identifiers:** group IDs, expense keys and participant IDs use the canonical lowercase hyphenated spelling; other spellings are rejected rather than normalized. |
| EXM-I07 | **Expected revision:** correction (body) and removal (query parameter) require a canonical 16-digit token greater than zero. |
| EXM-I08 | Validation reports every detectable field error in one response, up to the first 100, using the property and index names of the request (for example `allocations[1].amountMinor`). Indices refer to the order in the request. Errors of single properties precede errors of list elements, so the limit omits only further list elements; it does not limit the number of participants (Q4). *(Limit added by the maintainer at Gate B, 2026-12-01: without it, a 1 MiB request could produce a 65 MB error list.)* |

### Operations

| ID | Requirement |
| --- | --- |
| EXM-O01 | **Shared protocol:** one transaction segment locks the existing root, then evaluates the checks in the order of [the failure table](#failures). Nothing is written before all checks pass. The revision advances exactly once, after the last expected failure. |
| EXM-O02 | **State:** the group must be activated and `open`. `closed` and `archived` groups reject all three operations. |
| EXM-O03 | **Create:** a new UUIDv7 key is generated once. The caller becomes the payer. The caller and every participant must be active actors. The journal kind is `create`. |
| EXM-O04 | **Correct:** replaces name, description, total, strategy and shares completely, keeping key and payer. The caller must be the original payer, and the expected revision must equal the latest version of this expense. The journal kind is `update`. |
| EXM-O05 | **Former participants:** a participant of the immediately preceding version may stay, and their share may change, even if inactive. Every other participant must be active, including a former participant who was dropped in the preceding version and is added again. |
| EXM-O06 | **Copying shares:** if strategy, total and the split input are equivalent to the preceding version (same participant set for `equal`, same share per participant for `fixed`), the stored shares are copied exactly and not recalculated. In all other cases they are calculated from the request. |
| EXM-O07 | **Remove:** same caller and revision rules as a correction. Appends a complete copy of the preceding version, including its shares, marked as deleted. Participants need not be active. The journal kind is `delete`. Removal is final: the key can be neither corrected nor removed again. |
| EXM-O08 | **Conflicts are per expense:** the expected revision is compared with the affected expense, not with the group head. Changes to other expenses never cause a conflict. Any difference is a conflict, including a token that lies in the future. |
| EXM-O09 | Earlier versions, shares and journal entries are never changed. The payer of an expense is identical in all its versions, and the journal author equals the payer. |
| EXM-O10 | The result is the group ID, the expense key and the committed revision, returned only after the commit is confirmed. |

### HTTP contract

Paths are relative to `/api/finance/v1/groups/{groupId}`. Bodies follow the [wire DTOs](../../integration/phase-4-foundation.md#wire-dtos).

| Method and path | Request | Success |
| --- | --- | --- |
| `POST /expenses` | `ExpenseInput` | `201 ExpenseMutationResult`, with `Location` of the expense |
| `PUT /expenses/{expenseKey}` | `CorrectExpenseInput` | `200 ExpenseMutationResult` |
| `DELETE /expenses/{expenseKey}?expectedRevision=R` | no body | `200 ExpenseMutationResult` |

All responses are non-cacheable. The `Location` header names the resource that P4.3a makes readable.

## Failures

Expected failures are typed results that roll the segment back. When several apply, the first in this order is returned. All state-dependent rows are evaluated under the root lock.

| Order | Condition | Response |
| --- | --- | --- |
| 1 | Missing or invalid primary credential; supplementary credentials that cannot be verified | Existing `401` protocol responses at ingress |
| 2 | Malformed JSON, wrong token type, unknown property, unsupported media type; noncanonical identifier in the path | Existing `400 malformed_request` / `415` mapping; `400 validation_failed` for the identifier |
| 3 | Supplementary credentials that do not match the primary, missing membership evidence, then invalid field values or expected revision | Existing `401` protocol responses, then `400 validation_failed` with field errors |
| 4 | Missing or provisioning group root | `409 finance_group_not_ready` |
| 5 | Group is closed or archived | `409 finance_group_not_open` |
| 6 | Caller has no actor, or an inactive one | `409 finance_actor_not_ready` / `409 finance_actor_inactive` |
| 7 | Expense unknown in this group, or already removed (correct and remove) | `404 finance_expense_not_found` |
| 8 | Caller is not the payer (correct and remove) | `403 finance_payer_required` |
| 9 | Expected revision differs from the latest version (correct and remove) | `409 finance_expense_version_conflict` |
| 10 | A participant that must be active is unknown, or inactive | `409 finance_actor_not_ready` / `409 finance_actor_inactive` |

If both cases of row 10 occur in one request, the unknown actor is reported. A removed expense is always not found, even when the expected revision is stale, as the foundation requires.

Everything else is unexpected: database errors, constraint violations, an exhausted revision range or a violated write invariant. These propagate, roll the segment back and surface as the existing `500 internal_error` without internal detail. After a confirmed rollback nothing of the attempt is committed. A **failed commit attempt has an uncertain outcome**; it is never reported as success, never interpreted as a rollback and never retried by the server. The client reconciles through authorized reads.

## Concurrency and consistency

- Financial mutations and membership projection of the same group serialize on the root lock, so actor eligibility cannot change between check and commit. Different groups do not block each other.
- State that decides the outcome is read in statements that start after the lock is held, so a waiting operation sees the commit of the operation it waited for.
- Two corrections of one expense with the same expected revision produce exactly one success and one conflict. Concurrent changes to different expenses both succeed with consecutive revisions.
- A rolled-back operation leaves no gap: the next successful one uses the same revision.
- The size of a request must not translate into an SQL statement that exceeds the database's parameter limit. Actor lookup and share insertion work for any list the 1 MiB ingress limit admits.

## Verification

Tests follow the [test architecture](../../../architecture/tests.md). Constraints, locking, atomicity and committed results are verified on PostgreSQL only; mocks do not establish them. P4.2b tests seed valid expenses directly and do not depend on the creation endpoint.

| ID | Setup and action | Expected observation | Level |
| --- | --- | --- | --- |
| EXM-T01 | Migrate a fresh database; upgrade a database at the P4.1a version with existing expense rows including the maximum; upgrade one with an amount of 2147483648. | Domains, checks, privileges and column types as specified; in-range rows unchanged; the out-of-range upgrade fails at the previous version with data intact. | E2E |
| EXM-T02 | Insert totals and shares at 0, 1, 2147483647 and 2147483648 as the runtime role. | Accepted and rejected as in EXM-M05; append-only privileges unchanged. | E2E |
| EXM-T03 | Name and description at and above the limit, supplementary letters, invisible and bidirectional characters, unsupported symbols, tabs and line breaks, leading whitespace hiding invalid characters, blank description. | Normalized values or field errors per EXM-I01/I02. | Unit |
| EXM-T04 | Equal and fixed inputs: zero shares, remainder distribution, duplicates, empty list, wrong sum, range violations, wrong list for the strategy, unknown strategy. | Shares equal to the shared split corpus, or field errors with the correct path and index. | Unit |
| EXM-T05 | Equal and fixed creation; payer inside and outside the participants. | One version, complete shares, one `create` entry and the head advanced by one, all with the same revision; the result matches the committed rows. | E2E |
| EXM-T06 | Create with an unknown, an inactive, and an other-group participant; caller unknown or inactive. | The specified code; root, versions, shares and journal unchanged. | Integration |
| EXM-T07 | Correct every field; change strategy in both directions; correct twice. | New complete version with the same key and payer, one `update` entry, earlier rows unchanged. | E2E |
| EXM-T08 | Seed an equal expense whose stored remainder distribution differs from today's algorithm; change only its description; then change its total. | The first correction copies the stored shares exactly; the second calculates new ones. | Integration |
| EXM-T09 | Correct an expense with a former participant: keep them, change their share, drop them, then add them again. Introduce another inactive actor. | Keeping, changing and dropping succeed; adding again and introducing are rejected as inactive. | E2E |
| EXM-T10 | Remove an expense with a former participant; then correct and remove the same key, with current and stale revision. | One deleted version with copied shares and one `delete` entry; afterwards always `finance_expense_not_found`. | E2E |
| EXM-T11 | Correct and remove as another member, as an administrator who is not the payer, and as the payer while inactive. | `finance_payer_required`, or `finance_actor_inactive`; nothing changes. After the payer rejoins, the operation succeeds. | Integration |
| EXM-T12 | Expected revision below, equal to and above the latest version, while other expenses advance the head. | Only the equal revision succeeds; unrelated changes cause no conflict. | Integration |
| EXM-T13 | All three operations on a missing, provisioning, closed and archived root. | Not ready or not open; no root created; nothing changes. | Integration |
| EXM-T14 | Requests that violate several rows of the failure table at once. | The first applicable row is reported. | Unit |
| EXM-T15 | Two simultaneous corrections of one expense with the same expected revision; a correction racing a removal. The second is observed waiting on the root lock. | Exactly one success; the other reports a conflict or not found. | E2E |
| EXM-T16 | Simultaneous mutations of two expenses in one group, and of two groups. | Consecutive revisions in one group; the second group commits while the first holds its lock. | E2E |
| EXM-T17 | Queue a removal of a participant's membership behind a creation, and a creation behind that membership change. | The later operation decides on the committed state of the earlier one; membership changes never advance the financial head. | E2E |
| EXM-T18 | Force a failure after advancing the revision, after the version, after the shares and after the journal insert. | No trace after rollback; the next success uses the same revision. | E2E |
| EXM-T19 | Force a commit failure. | No success result, no retry, `500` without internal detail. | E2E |
| EXM-T20 | HTTP with real credentials: no bearer, no attestation, attestation for another group, for another user or session, expired; then challenge, acquisition and replay. | Standard protocol responses without Finance information and without effects; the replayed request commits once. | E2E (HTTP) |
| EXM-T21 | HTTP requests with the P4.4a frontend fixture payloads, and adversarial ones: `1.0`, `1e3`, `"1000"`, huge integers, `null` elements, unknown fields, uppercase UUIDs, invalid tokens, repeated `expectedRevision`, missing body. | Contract responses with exact field names; non-cacheable; problem bodies contain the specified codes. | Unit (component) and E2E |
| EXM-T22 | Dispatch a creation whose shares would need more than 65535 parameters in one insert (at least 13108 existing actors); another one of the same size with unknown participants. | The first persists every share; the second reports unknown actors. Neither fails in the SQL driver. | Integration |
| EXM-T23 | Module verification and architecture tests. | Only the declared dependencies; no access to other contexts' internals or tables. | Unit |

### Acceptance gate

P4.2 is accepted when all requirements are covered by passing tests, the full backend suites and the GitLab pipeline (including jOOQ freshness) are green, an independent review has no unresolved findings, and the steady-state documentation describes the implemented behavior. The human runs the local deployment smoke and the following manual acceptance on a local Compose stack with two accounts in one group, using HTTP requests and inspecting the committed rows:

1. Create an equal and a fixed expense; check version, shares, journal entry and group head.
2. Correct one; repeat the request with the old revision and observe the conflict.
3. Try to correct and remove it as the other member.
4. Remove it; try to correct it again.
5. Let a participant leave; correct the expense keeping them, then try to create a new expense with them.
6. Send a request without an attestation and observe the challenge.

P4.2 acceptance does not include browser workflows. They need the P4.3 reads and belong to P4.4c.

## Design decisions

These follow from the contracts but are not spelled out there. They are approved as part of this specification.

| ID | Decision | Reason |
| --- | --- | --- |
| D1 | Failure order as in [Failures](#failures), with the payer check before the revision check. | A non-payer cannot make progress by reloading, so a conflict would mislead. The payer never changes, so the check does not depend on the version. |
| D2 | Invalid `expectedRevision` is `validation_failed` on that field, not `finance_invalid_revision`. | The foundation defines the latter for read bounds. The frontend treats both as invalid input. |
| D3 | A request containing both split lists is rejected. | Financial input must not be interpreted by guessing. |
| D4 | Integers outside the range are field errors; non-integer tokens are malformed. | The first is a user-correctable value, the second a broken client. |
| D5 | Noncanonical UUID spellings are rejected with `validation_failed`, also in the path. | The contract fixes one spelling, and Java's UUID parser accepts several others. |
| D6 | Keys are UUIDv7 generated once by the application with the shared `UuidV7Generator` (`shared::identifiers`). | P4.1b (HIS-P01) replaced the database allocation, so no statement is spent on a key; the history store still rejects an existing key under the root lock. *(Changed in Phase I after P4.1b follow-up C1, 2026-12-02; previously "UUIDv7 from PostgreSQL".)* |

## Decisions and remaining unknowns

### Decided

| ID | Question | Decision (2026-11-30) |
| --- | --- | --- |
| Q1 | Who implements P4.1b? | Its current owner, as a separate task. P4.2 waits for it with all work that needs it and agrees WRT-01 to WRT-05 with the owner now. Writing own persistence in the meantime is ruled out, because it would create the competing write path the foundation forbids. |
| Q2 | How much authorization belongs here, and how much to P4.5? | P4.2 enforces membership evidence and returns the standard challenge (EXM-A01 to A04), so the API is never merged unprotected. P4.5 keeps the frontend adapters and the live and deployed authorization acceptance. The [backlog](../backlog.md#phase-4---expenses-history-and-balances-vertical-slice) records this division. |
| Q2b | Should a mutation additionally verify current membership with Group Management? | No. The attestation and the Finance actor check suffice; see [below](#freshness-of-membership). |
| Q3 | Does a correction that changes nothing create a new revision? | Yes. The client requested it explicitly, and the REST contract has no code for a rejection. |
| Q4 | Is there a maximum number of participants per expense? | No business limit. The ingress limits the body to 1 MiB, every participant must be an existing actor, and the parameter-limit rule prevents technical failures. |
| Q5 | Is the deployed smoke extended with mutation requests? | Not in P4.2, because results cannot be read back through the API before P4.3. The existing smoke runs unchanged; P4.4c adds the Finance workflow. |
| Q6 | The status lines of the Phase 4 and Phase 5 foundations still say "subject to approval" while the backlog marks P4.0 and P5.0 complete. | The backlog is decisive. The final documentation step corrects the Phase 4 line; the Phase 5 line stays with its owner. |
| Q7 | How does P4.3 relate to this task? | The maintainer of P4.2 implements P4.3 (a and b) after P4.2, so P4.3 starts from the completed P4.2 and is not developed in parallel. P4.3a still owns revision-bounded read selection; the in-segment latest-version read for writes is WRT-01. |

### Freshness of membership

A removed member is stopped by two independent barriers. The attestation is valid for 120 seconds plus a verification skew of 15 seconds by default, so evidence issued before the removal can outlive it. The Finance actor check (EXM-A05) rejects the caller as soon as Finance has processed the removal event, which is sent when the removal commits. A removed member therefore passes only while **both** are outdated: normally for the short delivery delay of the event, and at most for the remaining lifetime of the attestation if delivery fails or is delayed.

A call to `GroupAuthorizationPort.verifyCurrent` before the transaction would mainly cover failed event delivery. It would make every mutation depend on Group Management, could not prevent a removal that commits between check and expense commit, and would need additional error responses in the shared contract. The foundation applies the bounded-validity policy to mutations and requires fresh evidence only for archival (P5).

### Unknown: to be found out

| ID | Unknown | Effect and how to resolve it |
| --- | --- | --- |
| U1 | Whether any existing database contains expense amounts above the bound, for example manually inserted development data. | No application code can have written them. If one exists, the migration fails by design (EXM-M03) and the row is corrected manually. |
| U2 | Which migrations merge before this branch, in particular from P5.1a or P4.1b. | Choose the version when implementing and check it again before merging. P5.1a must follow this migration; inform its owner. |

## Coordination

| Counterpart | Handoff |
| --- | --- |
| P4.1b owner | Agreement on WRT-01 to WRT-05 (Q1), and notice when P4.1b is merged. |
| P4.3a/b (same maintainer, after P4.2) | Bounded payment domains and regenerated metadata; stored shares and journal entries as its input (Q7). |
| P4.4c owner | Implemented error codes, field paths and attestation requirement ID. |
| P4.5 owner | Division of authorization work (Q2) and the freshness decision for expense mutations (Q2b). |
| P5.1a owner | Payment domains to reuse for settlements, and migration order. |

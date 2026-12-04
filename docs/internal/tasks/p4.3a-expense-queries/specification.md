# P4.3a - Expense and journal queries: specification

**Status:** Approved by the maintainer (2026-12-03), including the design decisions and the [decisions on Q1 to Q3](#decided). Implemented and accepted at Gate G (2026-12-04); after the merge with the P5.1a Settlement schema, QRY-J06, D4 and the P5.1c coordination entry state how stored Settlement entries are handled until P5.1c ([plan decisions D-G1 and D-G2](plan.md#phase-records), Phase G). **Scope:** [P4.3a](../backlog.md#phase-4---expenses-history-and-balances-vertical-slice). The balance read (P4.3b) moved to Phase 5 and is built together with P5.2. **Shared contract:** the [Phase 4 foundation](../../integration/phase-4-foundation.md#read-and-accounting-contracts) owns read semantics, admission and error codes; the [P5 read contract](../../integration/phase-5-foundation.md#rest-and-frontend-handoffs) owns the revised Expense and journal wire shapes. This specification turns the P4.3a part into verifiable requirements and records the decisions the foundations leave to the provider. **Workflow:** [AI development workflow](../../../development/ai-development-workflow.md); the [implementation plan](plan.md) follows the approved specification.

## Goal and scope

An authorized group member can read the group's expenses, a single expense with its shares, the group's financial journal, the history of one expense and the current Finance actors, either at the current financial revision or at any earlier committed revision. Every response describes one consistent committed snapshot and states which group revision and lifecycle state it describes.

P4.3a also owns **effective-version selection** and **revision resolution** as reusable Finance-internal building blocks. P4.3b/P5.2 (balances) and P5.1c (Settlement reads) build on them instead of writing their own.

### Starting point

| Capability | State on `main` (`207684a`) |
| --- | --- |
| Expense, allocation and journal tables (P4.1a, P4.2) | Available with bounded payment domains and generated jOOQ metadata. Every version has exactly one journal entry at its revision, authored by the payer; a removal is a tombstone version that repeats the preceding terms and shares. |
| Shared write capability (P4.1b) | `FinancialHistoryStore`: the only writer, plus the in-segment latest-version read used by mutations. It has no revision-bounded read. |
| Expense mutations and routes (P4.2) | `POST`, `PUT` and `DELETE` on `/expenses`. The `Location` of a created expense names the detail resource this task makes readable. |
| Root, readiness, actors (P3) | `FinancialGroupStore.lockExisting`, `FinancialGroupLookup.requireReady`, `FinancialActorStore`. All are lock-based write-side ports; none reads without the root lock. |
| Group attestations (P2.5) | `GroupAuthorizationContext.requireMember`, `AttestationProblems`, used by the mutation routes with requirement ID `group-membership` and `path_affine` caching. |
| Transactions | `Transactions.executeRead` abstains on success. Segments run at PostgreSQL `READ COMMITTED`; the port offers no per-segment isolation level. |
| Frontend consumer (P4.4, P5.4) | Merged. `finance-codecs.ts` decodes **only the P5 read shapes**: `change` metadata on Expense projections, nested journal payloads, and `GET /expenses/{key}/history`. It has no fallback to the original P4 shapes. |

### Included

- Five read routes: Expense list, Expense detail, group journal, Expense history and current actors.
- Admission, readiness and revision-bound resolution shared by all five.
- A Finance-owned read port with a jOOQ adapter, and the reusable effective-version and revision-resolution building blocks.
- Unit, PostgreSQL Integration, E2E and HTTP tests, and reconciliation of the steady-state documentation.

### Excluded

- Balances (`GET /balances`): P4.3b, delivered with P5.2.
- Settlement reads and the Settlement journal variant (P5.1c). This task's journal model is built so that P5.1c adds that variant rather than a second journal reader ([D4](#design-decisions)).
- Exact-version inspection, field-level diffs, pagination and server-side subject filtering of the journal.
- Frontend changes, live frontend integration and deployed acceptance (P4.4c); frontend authorization adapters (P4.5).
- Any schema change or new index ([D7](#design-decisions)).

## Architectural solution

A read follows the same shape as a mutation, without a lock or a write: the HTTP adapter decodes the request, one operation checks membership evidence, and one read segment executes a **single SQL statement** that returns the root, the resolved revision and every financial fact of the response. The application then decides readiness, bound validity and not-found from that one result.

```mermaid
sequenceDiagram
    participant C as Client
    participant H as HTTP adapter
    participant S as Read operation
    participant G as Group authorization evidence
    participant DB as Finance read port (one statement)

    C->>H: GET ...?maxRevision=R
    H->>H: canonical path IDs, bound syntax
    H->>S: immutable query
    S->>G: requireMember(groupId)
    S->>DB: one statement: root, revision, lifecycle at R, projection
    DB-->>S: snapshot-qualified projection (or no ready root)
    S->>S: readiness, R <= head, not found
    S-->>H: typed result
    H-->>C: 200 / problem
```

### Why one statement per response

The foundation requires that the resolved revision and all contributing data come from one consistent database snapshot. Under `READ COMMITTED`, every statement sees its own snapshot, so two statements can straddle a concurrent commit: a journal read after a revision read could contain an entry newer than the revision it reports. Group Management's read projections solve the same problem with one statement per response, and the `Transactions` port offers no isolation level. A single statement therefore establishes consistency without changing shared infrastructure, takes no lock, never waits on a writer and gives a fixed round-trip cost. jOOQ multisets, already used by the write store's latest-version read, express the nested parts (shares, actors, journal items) in that statement.

### Responsibilities

| Component | Responsibility |
| --- | --- |
| HTTP adapter (`finance.internal.api`) | Routes, canonical path identifiers, syntax of `maxRevision`, response DTOs and wire encoding, mapping of typed failures to `ProblemDetail`. Shares the membership-challenge mapping with the mutation routes instead of copying it. No business decision. |
| Read operations (operation-scoped application services) | Admission, the read segment, readiness, bound validity, not-found and the typed outcome. They contain no SQL and no wire representation. |
| Read model (Finance-internal values) | Snapshot, change metadata, Expense projections, actor references and the journal entry type sealed by subject. Independent of HTTP and jOOQ. |
| Read port and jOOQ adapter (`finance.internal.persistence`) | One statement per call; revision resolution, lifecycle at a revision and effective-version selection as reusable query building blocks. Participates in the caller's segment and never commits. |
| Write capability (P4.1b) | Unchanged. Its in-segment latest-version read stays the mutations' lock-protected read; the read port does not replace it, because mutations must read after the root lock, not from a bounded snapshot. |

Finance publishes no Java API and gains no module dependency: it already depends on `groups` (authorization context) and `identity` (caller identity).

### Shared query building blocks

These are the parts P4.3b/P5.2 and P5.1c must reuse, so they are defined as named, composable query parts of the adapter rather than inlined into one route's SQL.

| ID | Building block | Definition |
| --- | --- | --- |
| QRY-B01 | **Revision resolution** | From the root row: absent or `provisioning` → not ready. Otherwise the resolved revision is the requested bound, or `current_revision` when no bound is given. A bound above `current_revision` is invalid. |
| QRY-B02 | **Lifecycle at a revision** | The `new_state` of the group-subject journal entry with the greatest revision at or before the resolved revision, or `open` if there is none. Applied to every bound, including the head, so current and historical reads use one rule. |
| QRY-B03 | **Effective expense versions** | For each logical key of the group, the version with the greatest revision at or before the resolved revision; a key whose selected version is deleted has no effective version. Selection happens **before** the deletion filter, never after it. |
| QRY-B04 | **Exact change metadata** | The journal entry at the selected version's `(group_id, revision)`: its actor, revision and `created_at`. Never the creation entry or the latest entry of the key. |

## Requirements

### Admission and input

| ID | Requirement |
| --- | --- |
| QRY-A01 | All five routes require a verified primary IAM bearer and admitted membership evidence for the group in the path; any group role suffices. Missing evidence yields the standard `401 attestation_required` challenge with requirement ID `group-membership` and `path_affine` caching, identical to the mutation routes. |
| QRY-A02 | Read access does not depend on the caller's Finance actor: a member without a replicated actor, and a member reading revisions from before they joined, are admitted. A retained former actor without valid evidence is not. |
| QRY-A03 | No Finance state is read before admission. Not-ready, an out-of-range bound and not-found are reported only to admitted callers. |
| QRY-A04 | Group IDs and expense keys use the canonical lowercase hyphenated UUID spelling; another spelling is `400 validation_failed`, as on the mutation routes. |
| QRY-A05 | `maxRevision` is optional on every route except `/actors`. When present it occurs once and is a canonical 16-digit token (`[0-7][0-9a-f]{15}`), zero included. An empty, malformed, out-of-domain or repeated value is `400 finance_invalid_revision`. `/actors` and all routes ignore unknown query parameters, as the Group and mutation routes do. |
| QRY-A06 | Order of evaluation: credentials at ingress, then path identifiers and bound syntax, then membership evidence, then readiness, then bound range, then not-found. Request-only checks precede admission because they reveal nothing about the group. |

### Snapshot and revision

| ID | Requirement |
| --- | --- |
| QRY-R01 | Every successful response carries a `Snapshot`: the group ID from the path, the resolved revision (QRY-B01) and the lifecycle at that revision (QRY-B02). An explicit bound is echoed exactly. `/actors` reports the current head and current state. |
| QRY-R02 | An activated root at revision zero is a valid empty financial snapshot: empty Expense list, empty journal, state `open`. Detail and Expense history at revision zero are not found. |
| QRY-R03 | `closed` and `archived` groups are readable at every valid revision. |
| QRY-R04 | All financial facts of one response, including the root revision and lifecycle, come from one SQL statement ([why](#why-one-statement-per-response)). Actor states in the same response come from the same statement. |
| QRY-R05 | **Read-after-write:** a read whose statement starts after a mutation's commit was acknowledged observes that commit or a later one. This follows from QRY-R04 under `READ COMMITTED`, and the provider tests it. |

### Expense list and detail

| ID | Requirement |
| --- | --- |
| QRY-E01 | `GET /expenses` returns every effective Expense (QRY-B03) in descending `change.revision` order. Each item carries the key, `change` metadata (QRY-B04), payer, name, description (`null` when absent), total, split strategy and `participantCount`, the number of stored shares of the selected version. |
| QRY-E02 | `GET /expenses/{key}` returns the effective version of that key with the same fields and all its stored shares, in canonical lowercase UUID order of the participant. Shares are returned exactly as stored, including zero shares and remainder distributions that differ from today's split algorithm; nothing is recalculated. |
| QRY-E03 | A key with no effective version at the resolved revision is `404 finance_expense_not_found`: unknown in this group, belonging to another group, created after the bound, or removed at or before the bound. A tombstone never appears in list or detail and an earlier live version is never substituted for it. |
| QRY-E04 | Names and descriptions are returned as stored, without re-validating them against the current input policy. Amounts are read through the checked bounded conversion; a stored value outside the payment domain is a data-contract error. |
| QRY-E05 | **Actor sets:** the list's `actors` contain the payers and change authors of the listed versions; the detail's contain the payer, every participant and the change author. Both also contain the caller if Finance has an actor for them, whatever its state, and no one else. Every ID occurs once, in canonical UUID order, with its **current** status even at a historical bound. A caller without an actor is omitted, never reported as active. |

### Actors

| ID | Requirement |
| --- | --- |
| QRY-C01 | `GET /actors` returns the current head and state and every retained actor of the group, active and inactive, in canonical UUID order. It has no revision bound; its statuses are the Finance projection at the statement's snapshot, not a claim of synchronization with Group Management. |

### Journal and Expense history

| ID | Requirement |
| --- | --- |
| QRY-J01 | `GET /history` returns every journal entry from the resolved revision down to 1, in descending revision order. Each entry carries the common metadata (`actorId`, `revision`, `createdAt`) and its subject variant: `expense` with kind `create`, `update` or `delete` and a payload of key, name, payer and total, or `group` with kind `update` and `newState`. |
| QRY-J02 | An Expense payload comes from the exact version its entry references, including a tombstone, never from the effective or latest version. A renamed expense shows its old name at its old entries. |
| QRY-J03 | The journal is complete: at resolved revision `R` it has exactly `R` entries. If the statement returns any other count, the read fails as an unexpected error rather than presenting a history with gaps. This turns a violated write invariant into a visible failure instead of a misleading view. |
| QRY-J04 | `GET /expenses/{key}/history` restricts the same projection to the entries of that Expense key, applied in the database. It keeps descending order; nonconsecutive revisions are expected. Its snapshot is the resolved **group** revision and lifecycle, even when the latest matching entry is older. |
| QRY-J05 | The Expense history is `404 finance_expense_not_found` when the key has no entry at or before the resolved revision: unknown, in another group, or created after the bound. Once created, the history stays available, including at and after the removal, whose `delete` entry it contains. |
| QRY-J06 | The journal entry type is sealed by subject, with one variant per subject. The adapter dispatches on the stored subject and fails on a subject it cannot present: an unknown one, and `settlement`, which the schema admits since P5.1a, until P5.1c adds its variant to the same type and adapter ([D4](#design-decisions)). Such a failure is a data-contract error (`500 internal_error`); the Expense history is unaffected, because it selects only its own key. |

### Wire format

| ID | Requirement |
| --- | --- |
| QRY-W01 | Response bodies follow the [P5 read DTOs](../../integration/phase-5-foundation.md#version-provenance) for Expense projections (`change` replaces the former top-level entity `revision`) and the [P5 journal shape](../../integration/phase-5-foundation.md#polymorphic-journal-and-entity-history) restricted to the `expense` and `group` variants, and the [P4 DTOs](../../integration/phase-4-foundation.md#wire-dtos) for `Snapshot`, `ActorRef`, `ActorList` and `Allocation`. |
| QRY-W02 | Revisions are 16 lowercase hexadecimal digits; amounts are JSON integers; `createdAt` is ISO 8601 in UTC with the `Z` designator (for example `2026-12-03T10:15:30.123456Z`); enum values are lowercase as in the contract. |
| QRY-W03 | Successful responses send `Cache-Control: no-store`; problem responses keep the security chain's non-cacheable defaults. |

## HTTP contract

Paths are relative to `/api/finance/v1/groups/{groupId}`.

| Method and path | Request | Success |
| --- | --- | --- |
| `GET /expenses` | Optional `maxRevision` | `200 ExpenseList` |
| `GET /expenses/{expenseKey}` | Optional `maxRevision` | `200 ExpenseDetail` |
| `GET /expenses/{expenseKey}/history` | Optional `maxRevision` | `200 JournalView` |
| `GET /history` | Optional `maxRevision` | `200 JournalView` |
| `GET /actors` | None | `200 ActorList` |

## Failures

When several apply, the first in this order is returned. Every row after the third is decided from the single statement's result.

| Order | Condition | Response |
| --- | --- | --- |
| 1 | Missing or invalid primary credential; supplementary credentials that cannot be verified | Existing `401` protocol responses at ingress |
| 2 | Noncanonical group ID or expense key; malformed or repeated `maxRevision` | `400 validation_failed` with field errors; `400 finance_invalid_revision` |
| 3 | Supplementary credentials that do not match the primary; missing membership evidence | Existing `401` protocol responses |
| 4 | Missing or provisioning group root | `409 finance_group_not_ready` |
| 5 | `maxRevision` above the current head | `400 finance_invalid_revision` |
| 6 | Detail: no effective version at the bound. Expense history: no entry at or before the bound | `404 finance_expense_not_found` |

Everything else is unexpected, including database errors, a stored value outside its domain and an incomplete journal (QRY-J03). It surfaces as the existing `500 internal_error` without internal detail. Reads have no effects, so there is no uncertain outcome to reconcile; the client may retry a read.

## Consistency and performance

- Each read executes exactly **one** SQL statement after admission and none when admission fails. The statement count is independent of the number of expenses, shares, actors and journal entries, and it uses a fixed number of bind parameters.
- Reads take no row lock and never wait on a writer. A mutation holding the root lock does not delay a read of the same group.
- The existing primary keys serve every access path: `expenses (group_id, key, revision)` for effective selection and Expense history, `change_records (group_id, revision)` for the journal and for metadata, `allocations (group_id, expense_key, expense_revision, participant_id)` for shares, and `actors (group_id, user_id)` for actor sets.
- Responses are not paginated ([D6](#design-decisions)).

## Verification

Tests follow the [test architecture](../../../architecture/tests.md). Snapshot consistency, effective selection and statement counts are verified on PostgreSQL; recording fakes establish only the order of checks. Historical cases seed committed rows directly where that is clearer than driving mutations, and use the real P4.2 operations where the interaction with writes is the point.

| ID | Setup and action | Expected observation | Level |
| --- | --- | --- | --- |
| QRY-T01 | All five routes with no bearer, without evidence, with evidence for another group, for another user or session, and expired. | Standard protocol responses with no Finance information; no SQL statement executed. | E2E (HTTP) |
| QRY-T02 | Malformed bounds: empty, uppercase, 15 and 17 digits, `8000000000000000`, repeated parameter; noncanonical group ID and key. Sent with and without evidence. | `finance_invalid_revision` or `validation_failed` in both cases, before any admission decision. | Unit (component) and E2E (HTTP) |
| QRY-T03 | Missing root, provisioning root; activated root at revision zero; `closed` and `archived` roots. | Not ready for all five routes; revision zero gives empty list and journal and `404` for detail and history; closed and archived groups are readable. | Integration |
| QRY-T04 | Bounds omitted, `0`, intermediate, head and head + 1, with seeded group lifecycle entries (`closed`, then `open` again). | Resolved revision as requested or the head; lifecycle per QRY-B02 at each bound and equal to the root's state at the head; head + 1 rejected. | Integration |
| QRY-T05 | One key created at 1, corrected at 3 and removed at 5, with unrelated expenses at 2 and 4. List and detail at every bound from 0 to 5. | Absent, v1, v1, v3, v3, absent; no earlier live version after the removal; the unrelated expenses as of each bound. | Integration |
| QRY-T06 | Correct an expense as described in T05 and read list and detail at each bound. | `change` holds the author, revision and timestamp of the selected version's own journal entry, not of the creation or the latest one. | Integration |
| QRY-T07 | Seeded detail with zero shares, a stored remainder distribution the current algorithm would not produce, and an inactive former participant. | Shares exactly as stored in canonical order; `participantCount` equals their number; the former participant appears with status `inactive`. | Integration |
| QRY-T08 | Actor sets with the caller as payer, as participant only, as an uninvolved active actor, as an inactive actor, and without an actor; read at a historical bound after a participant left. | Exactly QRY-E05: referenced and caller actors once each, canonical order, current status; a caller without an actor is absent. | Integration |
| QRY-T09 | `/actors` with active and inactive actors, a reader without an actor, and a `maxRevision` parameter. | All retained actors with current status, current head and state; the parameter is ignored; the reader is admitted. | Integration and E2E (HTTP) |
| QRY-T10 | Journal after creation, rename, share change, removal and seeded lifecycle entries; read at every bound. | Complete descending prefix of exactly `R` entries; payloads from the exact versions (old name at old entries, tombstone payload at the removal); group entries with their `newState`; empty at zero. | Integration |
| QRY-T11 | Expense history for the key of T05, another key, an unknown key and a key of another group, at bounds before creation, between versions, at the removal and after it. | Only that key's entries in descending order; `404` before creation and for unknown or foreign keys; the removal entry included at and after the removal. | Integration |
| QRY-T12 | Seed a root whose revision exceeds its journal entries (a gap). | `/history` fails with `500 internal_error` and no partial body. | Integration |
| QRY-T13 | Concurrent readers of all five routes while writers commit creations, corrections and removals in the same group. | Every response is internally consistent: journal count equals its revision, no item or `change.revision` exceeds it, detail shares sum to the total. | E2E |
| QRY-T14 | After each acknowledged creation, correction and removal, read list, detail, journal and Expense history without a bound. | Each read reflects the acknowledged commit; after the removal, detail is `404` and the history contains the `delete` entry. | E2E |
| QRY-T15 | Count SQL statements for each route on success, on not-ready, on an out-of-range bound and on not-found; read while another transaction holds the root lock. | Exactly one statement in every case; the read completes without waiting for the lock. | E2E |
| QRY-T16 | Wire conformance: field names, `change` metadata, journal variants, revision tokens, `createdAt` in UTC with `Z`, `null` description, `Cache-Control: no-store`, problem codes. | Bodies match QRY-W01 to W03 and are accepted by the structure the frontend codec checks. | Unit (component) and E2E (HTTP) |
| QRY-T17 | Module verification and architecture tests. | No new module dependency; no access to other contexts' internals or tables. | Unit |

### Acceptance gate

P4.3a is accepted when all requirements are covered by passing tests, the full backend suites and the GitLab pipeline (including jOOQ freshness) are green, an independent review has no unresolved findings, and the steady-state documentation describes the implemented behavior. The human runs the local deployment smoke and the following manual acceptance on a local Compose stack with two accounts in one group, using HTTP requests in the style of the [P4.2 acceptance runbook](../p4.2-expense-mutations/acceptance-runbook.md):

1. Read `/actors`, `/expenses` and `/history` of a new group at revision zero.
2. Create, correct and remove an expense; after each step read list, detail, journal and Expense history, current and at the previous revision.
3. Read the group as the second member, who has no expense of their own, and at a revision from before that member joined.
4. Read without an attestation and with a bound above the head.

Browser workflows need P4.5 and the balance read and belong to P4.4c.

## Design decisions

These follow from the contracts but are not spelled out there. They are approved as part of this specification.

| ID | Decision | Reason |
| --- | --- | --- |
| D1 | One SQL statement per response, at `READ COMMITTED`, without locks. | Consistent snapshots without new transaction infrastructure, no waiting on writers, and the pattern Group Management already uses ([why](#why-one-statement-per-response)). |
| D2 | The lifecycle at any bound, including the head, is derived from the journal (QRY-B02), not read from `groups.state` at the head. | One rule for current and historical reads. The foundation makes the materialized state equal to the latest lifecycle entry, and T04 checks that equality. |
| D3 | A malformed `maxRevision` is `finance_invalid_revision`, not `validation_failed`, and is reported before admission. | The foundation assigns that code to invalid read bounds. Syntax depends on the request alone, so reporting it first reveals nothing; a bound above the head depends on group state and is reported only after admission and readiness. |
| D4 | The read model's journal entry is a sealed type with the variants `expense` and `group`; the adapter fails on an unknown stored subject and, until P5.1c, on a stored `settlement`. | P5.1c must add `settlement` to the same type, adapter and statement instead of writing a competing journal provider, and the compiler then finds every place that has to handle it. Settlement writes (P5.1b) are not released before that variant exists, because the journal of a group with a Settlement fails until then. |
| D5 | The journal's completeness is checked at read time (QRY-J03). | A gap can only come from a violated write invariant. Failing visibly is cheaper and safer than presenting a history that silently omits a revision. |
| D6 | No pagination of the list, the journal or the Expense history. | The contract requires complete prefixes and the consumer loads them whole. A group's history grows by one entry per change, which is small for the MVP's scale. Pagination would change the shared contract and belongs to a later, reviewed extension. |
| D7 | No new index. | The primary keys cover every access path. The foundation allows indexes only for a demonstrated need, which a measured query plan would have to show. |
| D8 | Read operations reuse the mutation routes' membership mapping, moved to one shared place in the HTTP adapter. | One challenge definition for all Finance routes, so the requirement ID and caching policy cannot drift apart. |

## Decisions and remaining unknowns

### Decided

| ID | Question | Decision (2026-12-03) |
| --- | --- | --- |
| Q1 | Does P4.3a serve the original P4 wire shapes or directly the P5 read shapes (`change` metadata, nested journal payloads)? | **P5 shapes.** The merged frontend decodes only the P5 shapes and has no fallback, so a P4-shaped provider would fail against `main` and be migrated again by P5.1c. Serving the P5 shapes for the Expense and group variants now means P5.1c only adds Settlement reads and the Settlement journal variant. |
| Q2 | Does P4.3a also implement `GET /expenses/{key}/history`? | **Yes.** It follows from Q1: the merged Expense detail view loads it, and it reuses the journal projection with one added restriction. The backlog assigns it to P5.1c today. |
| Q3 | Is a complete, unpaginated journal acceptable for the MVP (D6)? | **Yes**, as described in D6. |

With Q1 and Q2 approved, the backlog's P5.1c entry is narrowed to Settlement reads and the Settlement journal variant. The final documentation step records in the [P5 foundation](../../integration/phase-5-foundation.md#polymorphic-journal-and-entity-history) that P4.3a delivered the Expense part of the read migration.

### Unknowns

| ID | Unknown | Effect and how to resolve it |
| --- | --- | --- |
| U1 | Whether the frontend's attestation acquisition works against these routes in a browser before P4.5. | Not needed for acceptance, which uses HTTP requests. P4.4c and P4.5 own the browser path; any finding is handed to them. |
| U2 | Whether jOOQ renders the single statement with nested multisets efficiently enough on PostgreSQL for groups with thousands of expenses. | Measured with a seeded group during implementation. If the plan is poor, the statement is restructured, still as one statement; an index is proposed only with the measured plan (D7). |

## Coordination

| Counterpart | Handoff |
| --- | --- |
| P4.3b/P5.2 (balances) | QRY-B01 to B03 as the shared revision resolution and effective selection; the balance projection reuses them in its own single statement. |
| P5.1c (Settlement reads) | Q1/Q2 decisions (P4.3a delivers the Expense read migration); the sealed journal type and adapter to extend with the `settlement` variant, replacing the explicit failure for stored Settlement entries (D4); QRY-B04 for Settlement provenance. P5.1b's Settlement writes are released only together with this variant. |
| P4.4c owner | Implemented routes, codes, `createdAt` format and the shared requirement ID for live conformance. |
| P4.5 owner | Read routes use the same membership requirement as the mutation routes; no new authorization contract. |

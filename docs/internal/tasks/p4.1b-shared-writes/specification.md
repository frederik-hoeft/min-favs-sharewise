# P4.1b - Shared write persistence: specification

**Status:** Review follow-up C1–C3 approved in task-owner discussion; implementation and final acceptance remain gated. Preconditions are met: P4.1a (schema) and P3.4 (financial revisions) are merged. **Scope:** [P4.1b](../backlog.md#phase-4---expenses-history-and-balances-vertical-slice). **Workflow:** [AI development workflow](../../../development/ai-development-workflow.md); see the [implementation plan](plan.md). **Consumers:** P4.2 expense mutations (its specification, section "Required write capability", WRT-01 to WRT-05, on branch `task/p4.2-expense-mutations`) and P5.1b/P5.3a.

## Architectural solution and scope

P4.1a created the history tables, but nothing writes them. P4.1b adds the one shared Finance capability that does: a persistence port `FinancialHistoryStore` with a jOOQ adapter, plus the immutable values it stores. Every Finance mutation uses it inside its own transaction segment, after locking the root and allocating one revision with P3.4's `advanceRevision`. The store is the only writer of `finance.expenses`, `finance.allocations` and `finance.change_records`. It enforces the cross-row invariants that the P4.1a schema deliberately leaves to it ([P4.1a specification](../p4.1a-finance-schema/specification.md#architectural-solution-and-scope)).

```mermaid
sequenceDiagram
    participant M as Mutation (P4.2 / P5)
    participant R as FinancialGroupStore (P3)
    participant H as FinancialHistoryStore (P4.1b)
    participant DB as PostgreSQL
    M->>R: lockExisting(group)
    M->>H: latestExpenseVersion(group, key)
    Note over M: business checks (payer, expected revision, participants)
    M->>R: advanceRevision(locked)
    R-->>M: advanced snapshot (revision n)
    M->>H: append(advanced, actor, change)
    H->>DB: key lifecycle check, version, shares, journal entry at n
    M->>DB: commit or roll back (segment owner)
```

The mutation owns authorization, business validation, the order of checks and the transaction outcome. The store owns the persistence protocol and its invariants. It never decides a business outcome.

**Placement.** Values and port live in the new package `finance.internal.history`; the adapter lives next to the other Finance adapters in `finance.internal.persistence`. P4.2's `finance.internal.expense` package keeps the input rules; its own `SplitStrategy` is replaced by this task's type at the P4.2 gate (P4.2 plan note).

**Review follow-up:** C1 publishes a singleton `shared::identifiers` UUIDv7 generator with injected clock, no monotonicity promise and no new dependency. Replace the standalone Expense and refresh-token selector queries; preserve the necessary invitation UUID/database wall-clock projection and existing insert defaults. Selector timestamps never determine financial or session ordering/eligibility; opaque bearer secrets remain independently generated. C2 consolidates the latest-version projection with generated jOOQ FK navigation and MULTISET. C3 centralizes canonical UUID ordering and clarifies the caller-owned allocation and transaction completion contracts. No schema or generated metadata changes.

**Out of scope:** expense operations, input validation, payer and expected-revision rules, participant eligibility and the HTTP API (P4.2); revision-aware queries (P4.3); Settlement and lifecycle subjects (P5.1b, P5.3a extend the sealed change type); new migrations or generated sources; the P4.2a bounds migration.

## Values

| ID | Requirement |
| --- | --- |
| HIS-V01 | `ExpenseVersion(groupId, key, revision, payerId, name, description, total, splitStrategy, deleted, shares)` is one complete stored version. All components except `description` are non-null; `description` is `null` when absent. The revision is positive. |
| HIS-V02 | **WRT-03:** construction requires a positive total, at least one share, distinct participants and shares whose exact sum equals the total. The sum uses `long`, so no `int` overflow can make an invalid version pass. A violation throws `IllegalArgumentException`. |
| HIS-V03 | Shares are kept in ascending lexical order of canonical lowercase UUID strings, as required by P3.3, using the same `UuidComparators.CANONICAL` as `SplitCalculator`. The list is an immutable copy, so a version read back equals the one appended. |
| HIS-V04 | Name and description are not validated against the Unicode input policy. Reading an old version never depends on today's input rules (P4.2 plan note). The database still enforces length and the non-blank name. |
| HIS-V05 | `tombstoneAt(revision)` returns the complete copy of a live version marked as deleted at the given revision, which must be greater than the version's own revision (`IllegalArgumentException`). A deleted version cannot be deleted again (`IllegalStateException`). |
| HIS-V06 | Shares are P3.3's `accounting.Allocation(participantId, amount)` with `ExpenseAmount`, the same type `SplitCalculator` produces, so P4.2 needs no conversion; zero is a valid share. `SplitStrategy` is `EQUAL` or `FIXED`; `ChangeKind` is `CREATE`, `UPDATE` or `DELETE`. |
| HIS-V07 | **WRT-05:** `FinancialChange` is a sealed interface, one permitted record per journal subject. P4.1b permits `ExpenseChange(version, kind)`. Its kind is `DELETE` exactly for a deleted version, otherwise construction throws `IllegalArgumentException`. P5 adds its subjects as further permitted records; the adapter's exhaustive `switch` then fails to compile until each new subject is written. |

## Port and adapter

| ID | Requirement |
| --- | --- |
| HIS-P01 | The application constructs new logical expense keys using the shared `UuidV7Generator` before append. No standalone database allocation query or transaction dependency. The existing logical-key lifecycle check remains mandatory under the root lock. This supersedes P4.2 D6 (database-generated keys); the downstream owner must reconcile D6 and statement budgets at integration. |
| HIS-P02 | **WRT-01:** `Optional<ExpenseVersion> latestExpenseVersion(groupId, key)` returns the version with the greatest revision for this group and key, with all its shares and its deletion flag, or empty. A deleted version is returned as such. It reads in the caller's segment in one statement using a typed `MULTISET` projection and the generated inverse allocation FK path (group, key, revision), without taking row locks; the caller calls it after the root lock. |
| HIS-P03 | **WRT-02:** `append(advanced, actorId, change)` persists, for an `ExpenseChange`, the version row, all allocation rows and exactly one journal entry (`subject = expense`, the change's kind, `actorId`, `expense_key`, `new_state` NULL) at the revision of `advanced`. There is no public operation that writes only one or two of the three. |
| HIS-P04 | `append` requires that `advanced` is not provisioning, that the version's group and revision equal `advanced.id()` and `advanced.currentRevision()`, and that the stored root is at exactly that revision. Otherwise it throws `IllegalArgumentException` before anything is written. The stored revision is read in the same statement as the key lifecycle (HIS-P05). This checks coordinate consistency, not snapshot provenance: the caller must hold the root lock and obtain `advanced` by allocating exactly one revision in this segment. An identical fabricated snapshot cannot be distinguished from the legitimately advanced value. The journal primary key rejects an occupied group revision across all subjects. |
| HIS-P05 | **Key lifecycle** (P4.1a cross-row invariant, enforced under the caller's root lock): `CREATE` requires that the key has no version in the group; `UPDATE` and `DELETE` require that its latest version is live and has a lower revision. A deleted key cannot be reused. A violation throws `IllegalStateException` before anything is written. |
| HIS-P06 | Allocations are inserted in statements of at most 4096 rows (`ALLOCATION_ROWS_PER_STATEMENT`), so any share count stays below PostgreSQL's limit of 65535 bind parameters per statement (P4.2 requires at least 13108 participants). |
| HIS-P07 | **WRT-04:** the store never starts, commits, nests or retries a segment and never advances a revision. Every method requires an active segment; without one it fails. All failures propagate to the transaction owner. |
| HIS-P08 | The adapter is `@Repository @Scope("operation")`, like the P3 adapters. Its `IllegalArgumentException`/`IllegalStateException` reach callers as `InvalidDataAccessApiUsageException` with the original cause; SQL errors (for example a payer, participant or journal actor that is no actor of the group) as other `DataAccessException` subtypes; null arguments as untranslated `NullPointerException`. These are programming or consistency errors, never expected business outcomes. |

The P4.2 requirements WRT-01 to WRT-05 map to HIS-P02, HIS-P03, HIS-V02/HIS-V07, HIS-P07 and HIS-V07. The P4.2 phase E–H services call `lockExisting`, `latestExpenseVersion` (correction, removal), their business checks, `advanceRevision`, then `append`, and finally return the outcome to `Transactions.executeWrite`.

## Failure behavior

A rejected precondition (HIS-P04, HIS-P05) writes nothing. A database failure after a partial write (for example the journal insert after the version and shares) aborts the PostgreSQL transaction; the segment owner is responsible for rollback. Confirmed rollback before commit, including successfully finalized abstention or confirmed rollback after an exception inside the segment, leaves no newly committed version, allocation, journal entry or revision increment; the next valid allocation may reuse the uncommitted coordinate. A failed physical commit attempt can have an uncertain outcome, and an exception after commit cannot reverse durable changes. Do not infer rollback or revision availability from an exception, or from a rollback attempt following an uncertain commit. The store delegates transaction completion to its caller and performs no automatic retry or compensation; see [transaction completion](../../../architecture/transactions.md#completion-and-failure-behavior).

## Verification and acceptance

| ID | Test | Expected | Level |
| --- | --- | --- | --- |
| HIS-T01 | Value invariants: canonical order across signed UUID boundaries, comparator equivalence to lexical order, immutability, zero and maximal shares, unvalidated stored text, empty, duplicate, wrong sum, overflowing sum, zero total and zero revision, nulls, tombstone, journal kind against deletion flag. | As HIS-V01 to V07. | Unit |
| HIS-T02 | Append and read back: all columns of the three rows, `null` description, maximal amount, zero share. | Version equals the read version; one journal entry per version. | Integration |
| HIS-T03 | Create, second create, correction and deletion; latest for each key, unknown key and other group. | Greatest revision including tombstone; group-local; earlier versions unchanged; journal kinds in order. | Integration |
| HIS-T03a | Latest-version SQL: same logical key and revision across groups, changed shares across versions, missing key and tombstone; capture query execution. | Exact composite-FK allocation projection; one statement for present and absent versions, no row lock. | E2E |
| HIS-T04 | Lifecycle violations: create on existing key, update or delete of unknown key, update, delete and create after deletion. | `IllegalStateException` (translated), nothing written. | Integration |
| HIS-T05 | Mismatched snapshot: unadvanced root, other group, other revision, provisioning; a fabricated snapshot claiming an unallocated coordinate and one ahead of the root; null arguments. | `IllegalArgumentException` (translated) resp. `NullPointerException`, nothing written. | Integration |
| HIS-T06 | 13108 shares in one version (volume smoke test). | All allocations written and read back. | Integration |
| HIS-T07 | Shared application UUIDv7 generator: fixed/advancing clock, unsigned 48-bit boundary, RFC version and variant, concurrent same-millisecond generation, singleton wiring. IAM initial and successor selectors round-trip through the existing credential and persistence contracts. | Correct layout, no transaction requirement, independently generated random bits; existing commit/rollback and collision checks retained. | Unit + Integration/E2E |
| HIS-T08 | Participant that is no actor. | `DataIntegrityViolationException`. | Integration |
| HIS-T09 | Each method without active segment. | Fails with "No active logical transaction segment". | Integration |
| HIS-T10 | Lock, advance and append, then observe from an independent connection before commit; capture the statements of `append`. | Nothing visible before the commit, everything after it; exactly the lifecycle read and three inserts, no update. | E2E |
| HIS-T10a | 4097 shares with statement capture. | Two allocation inserts, so chunking is proven independently of jOOQ's automatic inlining above its bind limit. | E2E |
| HIS-T11 | Confirmed rollback, finalized abstention and confirmed rollback after an exception inside the segment following `append`. | Committed state unchanged, revision 0; the next success commits revision 1. | E2E |
| HIS-T12 | Failing allocation insert and failing journal insert after earlier inserts. | `DataIntegrityViolationException`; nothing committed; next success at revision 1. | E2E |
| HIS-T12a | Append a new Expense at an occupied group-lifecycle journal coordinate under the root lock without allocating a new revision. | SQLSTATE `23505` on the journal primary key; confirmed rollback leaves the original root and journal unchanged, no Expense or allocations; subsequent valid append at the next revision succeeds. | E2E |
| HIS-T13 | Committed create, correction and deletion of one key; an independent group. | Three versions, six allocations, three journal entries, revision 3; other group unchanged; latest is the tombstone. | E2E |

P4.1b is accepted when the code matches this specification, `./mvnw clean verify` and the GitLab pipeline are green, an independent review against this specification and against WRT-01 to WRT-05 found no unresolved issues, and the P4.2 owner confirms the contract. There is no UI workflow. The persistence architecture describes the implemented write capability.

## Questions

| ID | Question | Decision |
| --- | --- | --- |
| Q1 | Does the store enforce the key lifecycle, or does P4.2? | The store (HIS-P05): the P4.1a specification assigns it to the shared write operation, and P5 reuses it. P4.2 still checks it first to report typed outcomes; the store's check is a safety net, not a business result. |
| Q2 | Does the store check the payer of a correction? | No. "Payer unchanged" is a business rule of P4.2's correction operation. |
| Q4 | Must P4.2's statement budgets count the store's statements? | Yes: `append` runs one read (root revision and key lifecycle) and then the inserts; `latestExpenseVersion` runs one nested projection (version and shares). Both are consistent under the root lock. |
| Q3 | Group lifecycle journal entries? | Not in P4.1b. P5.3a adds a permitted subject together with its state transition, so no journal entry can exist without the matching root update. |

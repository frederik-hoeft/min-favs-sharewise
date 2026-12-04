# P4.3a - Expense and journal queries: implementation plan

**Status:** Approved by the maintainer (2026-12-03), including the [decisions on PQ1 and PQ2](#decisions). Follows the approved [specification](specification.md). Checkboxes denote verified and human-approved work, not merely written code. The [AI development workflow](../../../development/ai-development-workflow.md) applies in its default human-gated form; no autonomous execution is authorized.

## Approach

The read side is built from the database outward. The single-statement projections come first, because they carry the specification's hardest guarantees (snapshot consistency, effective selection, exact provenance) and the building blocks that P4.3b/P5.2 and P5.1c reuse. The operations and routes on top of them are thin. Nothing in this task needs another team's work, so there is no external gate.

```mermaid
flowchart LR
    A["A: Read port and snapshot"] --> B["B: Expense projections"]
    B --> C["C: Journal projections"]
    C --> D["D: Read operations"]
    D --> E["E: Routes"]
    E --> F["F: Consistency evidence"]
    F --> G["G: Acceptance"]
    G --> H["H: Documentation"]
    H --> I["I: Review and merge"]
```

### Structure

| Package | Content |
| --- | --- |
| `finance.internal.query` | Read model values (snapshot, change metadata, actor reference, Expense projections, the sealed journal entry), the read port, the read operations and their typed failures. Separate from `history`, which stays the write side. |
| `finance.internal.persistence` | jOOQ adapter of the read port, with the shared building blocks QRY-B01 to B04 as named, package-private query parts. |
| `finance.internal.api` | Bound parsing, response DTOs, the shared membership-challenge mapping (D8), problem mapping and the GET routes. Expense routes join the existing `ExpenseController`; journal and actor routes get their own controller. |

Class names are working names. The read port's shape is settled in Phase A and reviewed at Gate A, under one rule from the specification: **the adapter returns facts, the operation decides.** One port call returns whether a ready root exists, its head, and the projection at the resolved revision; readiness, bound range and not-found are decided in the operation, not in SQL.

### Working rules

- Each phase is one focused change set, staged for human review with a self-review record and a review guide. The next phase starts after approval.
- During the phases, the agent runs only the test classes the phase's change affects, against the development PostgreSQL, never the full suites. **The maintainer runs the full Unit, Integration and E2E suites in Phase G**; CI runs them on every push. The plan records any suite that has not run as outstanding.
- The engineering-quality skill is reread at the start of every phase; the documentation skill before Phase H.
- Java code uses explicit local types. No migration, generated-source change, new dependency, POM change or frontend change is expected; if one becomes necessary, it returns to review first.
- Every projection test seeds committed rows with `FinanceTestFixture` or drives the real P4.2 operations, and asserts the single statement with `JooqStatementCapture`.

## Baseline and prerequisites

- [x] Maintainer approves the specification, including D1 to D8 and Q1 to Q3 (2026-12-03).
- [x] Create `task/p4.3a-expense-queries` from `main` at `207684a`; commit the specification and the backlog changes.
- [x] Maintainer approves this plan, including PQ1 and PQ2 (2026-12-03); it is committed and pushed before implementation.
- [x] Confirm a green pipeline on the baseline, or record the failing jobs.
- [x] Tell the P5.1c owner that P4.3a now delivers the Expense read migration and the Expense history route (Q1, Q2).

## Phase A - Read port and snapshot

**Covers:** QRY-B01, B02, R01 to R04 (store level), C01; QRY-T03 and T04 at store level, T09 at store level.

- [x] Add the read model values: snapshot (group, resolved revision, lifecycle state), actor reference with current status, and the actor list. Lifecycle state at a revision is `open`, `closed` or `archived`; `provisioning` cannot occur in a snapshot.
- [x] Define the read port with its first method, the current actor list, and its result shape for every later method: absent or provisioning root, ready root with head, and the projection at the resolved revision. Document the segment precondition and the exception translation in the style of the existing Finance ports.
- [x] Implement revision resolution (QRY-B01) and lifecycle at a revision (QRY-B02) as reusable query parts, and the actor list on top of them in one statement. When a bound exceeds the head, the statement returns the head without computing the projection.
- [x] Add a recording fake of the port to `RecordingFinanceStores`.
- [x] Integration tests: missing, provisioning, activated revision zero, `closed` and `archived` roots; bounds omitted, `0`, intermediate, head, head + 1; seeded lifecycle entries (`closed`, then `open`) and the lifecycle at each bound, equal to the root state at the head; actor list with active and inactive actors in canonical order. One statement in every case.

**Suggested commit:** `P4.3a-A: Resolve financial read snapshots`

**Gate A:** Human reviews the port's result shape, the lifecycle rule (D2) and the reusable query parts that P4.3b/P5.2 and P5.1c will build on.

## Phase B - Expense projections

**Covers:** QRY-B03, B04, E01 to E05; QRY-T05 to T08 at store level.

- [x] Add the read values for an Expense summary with change metadata and for the detail with its stored shares.
- [x] Implement effective selection (QRY-B03) as a reusable query part: greatest revision per key at or before the resolved revision, then the deletion filter. Implement exact change metadata (QRY-B04) by joining the selected version's journal entry on `(group_id, revision)`.
- [x] Add the list and detail methods to the port, each in one statement: items, `participantCount`, shares in canonical participant order, and the actor set of QRY-E05 including the caller if Finance has an actor for them. Amounts use the checked bounded conversion; names and descriptions are returned as stored.
- [x] Integration tests for T05 (create at 1, correct at 3, remove at 5 with unrelated expenses between; every bound from 0 to 5), T06 (metadata of the selected version, timestamps compared to the microsecond), T07 (zero shares, a stored remainder distribution the algorithm would not produce, an inactive former participant) and T08 (every caller situation, current status at a historical bound).
- [x] Measure the list statement's plan on a seeded group with several thousand expenses (U2) and record it; restructure within one statement if the plan is poor. No index without a recorded plan (D7).

**Suggested commit:** `P4.3a-B: Project effective expenses`

**Gate B:** Human reviews effective selection, the provenance join, the actor sets and the recorded plan.

## Phase C - Journal projections

**Covers:** QRY-J01 to J06; QRY-T10 to T12 at store level.

- [x] Add the journal entry as a sealed type with the variants `expense` (kind, key, name, payer, total) and `group` (`update`, new state), with common metadata. The adapter maps the stored subject exhaustively and fails on an unknown one (D4).
- [x] Add the general journal and the Expense history to the port, both on one shared query part: entries at or before the resolved revision in descending order, Expense payloads from the exact referenced version including tombstones. The Expense history adds the key restriction in the database through the `expenses` primary key.
- [x] Add the completeness check (QRY-J03, D5): a general journal whose entry count differs from the resolved revision is an unexpected failure. It belongs to the port's result, not to the HTTP adapter, so P5.1c inherits it.
- [x] Integration tests for T10 (creation, rename, share change, removal and lifecycle entries at every bound; old name at old entries; empty at zero), T11 (the key of T05, another key, an unknown key and another group's key, before creation, between versions, at and after removal) and T12 (seeded gap).

**Suggested commit:** `P4.3a-C: Project the financial journal`

**Gate C:** Human reviews the sealed journal type as the extension point for P5.1c, payload provenance and the completeness check.

## Phase D - Read operations

**Covers:** QRY-A01 to A03, A06 (from admission onward), R02, R03, E03, J05; the order of the [failure table](specification.md#failures).

- [x] Add the operation-scoped read services and their typed failures (not admitted, group not ready, invalid revision, expense not found). Order: `requireMember`, caller identity, then one `Transactions.executeRead` segment with one port call, then readiness, bound range and not-found decided from its result.
- [x] Extract the shared steps of the five operations into one collaborator, so the order of checks exists once, as `ExpenseMutationProtocol` does for writes.
- [x] Unit tests with the recording fake: no port call before admission, exactly one port call after it, precedence of not ready over an out-of-range bound over not found, and a reader without an actor admitted.

**Suggested commit:** `P4.3a-D: Add financial read operations`

**Gate D:** Human reviews the order of checks against the failure table.

## Phase E - Routes

**Covers:** QRY-A01, A04 to A06, W01 to W03, the HTTP contract; QRY-T01, T02, T09 (HTTP), T16, T17.

- [x] Move the membership-challenge mapping out of `ExpenseProblems` into one Finance-wide place used by the mutation and read routes (D8); the mutation routes' responses stay byte-identical, which their existing tests confirm.
- [x] Add bound parsing from the raw query values, so a repeated `maxRevision` is detected; reuse `FinancialRevisionCodec` and the canonical UUID parsing of the mutation routes.
- [x] Add the response DTOs per QRY-W01 and W02: `change` metadata, journal variants with their nested payloads, `createdAt` as UTC with `Z`, revision tokens, `null` description.
- [x] Add the GET routes for list, detail and Expense history to `ExpenseController`, and a controller for `/history` and `/actors`; every success sends `Cache-Control: no-store`.
- [x] Component tests against the application's JSON mapper for every DTO, including the field names the frontend codec requires, and for malformed bounds and identifiers before admission (T02).
- [x] HTTP E2E with real credentials, reusing the `ExpenseHttpE2E` fixtures: every route without bearer, without evidence, with evidence for another group, user or session, and expired; responses identical for existing, missing and provisioning groups; no SQL statement executed before admission (T01). `/actors` for a reader without an actor and with an ignored `maxRevision` (T09).
- [x] Run the module structure tests (T17).

**Suggested commit:** `P4.3a-E: Expose financial reads over HTTP`

**Gate E:** Human reviews non-disclosure, the wire format against the frontend codec and the shared challenge mapping.

## Phase F - Consistency and statement evidence

**Covers:** Consistency and performance; QRY-T13 to T15.

- [x] Concurrency E2E (T13): readers of all five routes run while writers commit creations, corrections and removals through the real P4.2 operations. Every response is checked for internal consistency: journal count equals its revision, no `change.revision` above it, detail shares sum to the total. Run with several workers.
- [x] Read-after-write E2E (T14): after each acknowledged creation, correction and removal, an unbounded read of list, detail, journal and Expense history reflects it; after removal, detail is not found and the history ends with the `delete` entry.
- [x] Statement and lock E2E (T15): exactly one statement per route on success, not ready, out-of-range bound and not found; a read completes while another transaction holds the root lock, observed with `PostgresLockWaits` rather than timing.

**Suggested commit:** `P4.3a-F: Verify read consistency`

**Gate F:** Human reviews whether each test would fail if its guarantee were broken, in particular whether T13 would detect a two-statement projection.

## Phase G - Aggregate acceptance

- [x] Agent reviews the complete branch against the specification and the [review checklist](../../../../.agents/skills/engineering-quality/references/review-checklist.md), resolves findings and records them here.
- [x] Maintainer runs the full Unit, Integration and E2E suites, or accepts the CI results on the branch head, and records which.
- [x] Maintainer runs `cd deploy && ./scripts/test-compose.sh` on the integrated revision and records revision and result. The smoke does not exercise Finance reads; P4.4c extends it.
- [x] Agent writes the acceptance script and a short runbook in this directory, at this point and not earlier (PQ2). The script reuses the P4.2 script's helpers by import and leaves that script unchanged.
- [x] Maintainer performs the four manual scenarios of the [acceptance gate](specification.md#acceptance-gate) with them.
- [x] Maintainer accepts the implementation behavior.

## Phase H - Documentation

- [x] [Persistence architecture](../../../architecture/persistence.md): the Finance read port, single-statement snapshots, effective selection, provenance and journal completeness, next to the write-side description.
- [x] [Phase 4 foundation](../../integration/phase-4-foundation.md): provider status of the read routes, and that they serve the P5 Expense and journal shapes. [Phase 5 foundation](../../integration/phase-5-foundation.md): P4.3a delivered the Expense part of the read migration and the Expense history route; P5.1c extends the same provider (Q1, Q2).
- [x] [Domain model](../../../data-model-design.md) and other documents that describe Finance reads or the journal as future work; search for paraphrases, not just route names.
- [x] Validate links, headings and whitespace; record the self-review.

**Suggested commit:** `P4.3a-H: Document financial reads`

**Gate H:** Human reviews the documentation against the implemented behavior.

## Phase I - Independent review and merge

- [ ] Independent agent review of the complete merge request; findings resolved or justified, affected checks repeated.
- [ ] Update from `main`; check CI and jOOQ freshness again.
- [ ] Hand over to the P4.3b/P5.2, P5.1c, P4.4c and P4.5 owners as listed under [Coordination](specification.md#coordination).
- [ ] Maintainer authorizes the merge. Only then mark P4.3a complete in a final backlog commit; P4.3 stays open until P4.3b is delivered with P5.2.

## Coverage

| Requirement | Phase |
| --- | --- |
| QRY-B01, B02 | A |
| QRY-B03, B04 | B |
| QRY-A01 to A03 | D, E |
| QRY-A04, A05 | E |
| QRY-A06 | D, E |
| QRY-R01, R04 | A, B, C |
| QRY-R02, R03 | A, D |
| QRY-R05 | F |
| QRY-E01, E02, E04, E05 | B |
| QRY-E03 | B, D |
| QRY-C01 | A, E |
| QRY-J01 to J04, J06 | C |
| QRY-J05 | C, D |
| QRY-W01 to W03 | E |

| Test | Phase |
| --- | --- |
| QRY-T01, T02, T16, T17 | E |
| QRY-T03, T04 | A |
| QRY-T05 to T08 | B |
| QRY-T09 | A, E |
| QRY-T10 to T12 | C |
| QRY-T13 to T15 | F |

## Risks

| Risk | Handling |
| --- | --- |
| jOOQ's multiset emulation through JSON loses `timestamptz` precision or offset | T06 compares timestamps to the microsecond in Phase B; if it fails, the timestamp is projected in a form that round-trips exactly. |
| The single statement performs poorly for large groups (U2) | Plan measured and recorded in Phase B; restructured within one statement; an index only with a recorded plan. |
| Phases B and C reveal that the port's result shape from Phase A does not fit | Gate A reviews the shape with all five projections in view; a change after Gate A is reviewed before it spreads. |
| The merged frontend expects a detail the specification does not state (for example field order or an empty `actors` set) | Phase E checks every DTO against `finance-codecs.ts`; a real mismatch goes back to the specification, not into the provider silently. |
| P5.1c starts in parallel on the same journal code | Informed at the baseline; the sealed type and the shared query parts are the agreed extension points. |
| Moving the challenge mapping changes a mutation response | Existing mutation HTTP tests run in Phase E. |

## Decisions

| ID | Question | Decision (2026-12-03) |
| --- | --- | --- |
| PQ1 | Do the Phase F consistency tests drive the real P4.2 mutations, or seed rows concurrently? | Real mutations: they produce the actual commit pattern the reads must tolerate, and P4.2 is merged. |
| PQ2 | How is the manual acceptance prepared? | A new script and short runbook in this task's directory, written in Phase G when they are needed, not earlier. The script imports the P4.2 script's helpers (accounts, login, attestations, Compose requests, database state); P4.2's accepted script stays unchanged. If importing would require changing it, that is raised with the maintainer instead of copying code. |

## Phase records

Self-review findings, check results and gate decisions are recorded here per phase.

### Phase A - Read port and snapshot

**State:** Complete. Gate A approved by the maintainer (2026-12-03).

**Changes.**

- `finance.internal.query`: `RevisionBound`, `FinancialSnapshot` (never provisioning), `ActorReference` (current `MembershipState`), `SnapshotRead` and the port `FinancialReadStore` with `currentActors`. `SnapshotRead` carries the root as the existing `FinancialGroupLookup`, so the operation reuses the shared readiness check, plus the snapshot and projection only for a ready root and a bound within its head. Its constructor rejects a resolution that contradicts the root.
- `finance.internal.persistence`: `SnapshotQuery` implements QRY-B01 and B02 as the shared first part of every read statement. It contributes the resolved revision, the lifecycle and a `readable()` condition that keeps projections from being computed for a provisioning root or an exceeded bound. `JooqFinancialReadStore` builds `currentActors` on it as one statement and applies canonical UUID order after the fetch.
- `PersistedStates` replaces the private state mappings of the group and actor adapters, so the three adapters share one mapping. This is behavior-preserving.
- `RecordingFinanceStores` gains the read port for the Phase D Unit tests. It needs an active segment but no root lock, and takes the lifecycle from the root, because the fake has no lifecycle journal.

**Self-review.**

| Severity | Finding | Disposition |
| --- | --- | --- |
| Medium | The lifecycle test would not have detected a missing `subject = group` filter, because every seeded expense entry followed an `open` state. | Fixed: an expense entry now follows a `closed` transition. Verified by removing the filter: the test fails at bound 3; restored, it passes. |
| Low | The lifecycle subquery scans the journal backwards from the bound until it finds a group entry, so it reads most of the journal of a group with many expense entries and no transition. | Recorded for the U2 plan measurement in Phase B; an index only with a recorded plan (D7). |
| Low | The refactored adapter lines exceeded the surrounding code's width. | Wrapped. |

**Checks.**

- Unit: `ReadValueTests` (3) and `RecordingFinanceStoresTests` (5) pass.
- Integration: `JooqFinancialReadStoreIT` (8) passes on the development PostgreSQL. It covers missing, provisioning and revision-zero roots, the actor order and group isolation, the lifecycle at every bound from 0 to 6 including archived, a bound above the head, one statement without `FOR UPDATE` for each case, and the segment and null preconditions.
- Integration, for the state-mapping refactor: `JooqFinancialActorStoreIT` (10) and `JooqFinancialGroupStoreIT` (7) pass.
- Unit: `ApplicationModuleStructureTests` (12) passes with the new `query` package.
- Not run, because Phase A does not affect them: the remaining Integration and E2E classes and the full suites (Phase G).

### Phase B - Expense projections

**State:** Complete. Gate B approved by the maintainer (2026-12-04), including these decisions:

| ID | Question | Decision |
| --- | --- | --- |
| D-B1 | Is the actor set selected in SQL or from all retained actors fetched by the same statement? | From the fetched actors, in the application: a group has few actors, and selecting in SQL would evaluate the effective versions twice. |
| D-B2 | May a detail whose stored shares contradict its total or participant count be returned? | No. It fails as a data-contract error; shares are still returned exactly as stored and never recalculated. |

**Changes.**

- `finance.internal.query`: `ChangeMetadata` (actor, positive revision, `Instant`), `ExpenseSummary`, `ExpenseList` (descending change revision) and `ExpenseDetail` (stored shares in canonical order, matching the participant count and total). `ActorSets.select` implements QRY-E05 as one rule for every entity response, so P5.1c's Settlement reads reuse it. The port gains `expenses` and `expense`; a detail without an effective version is an empty `Optional`, decided as not-found by the operation.
- `finance.internal.persistence`: `EffectiveVersions.expenses` (QRY-B03) selects per key the greatest revision at or before the resolved revision through a `NOT EXISTS` probe for a later version, and only then filters removals. `ChangeProvenance` (QRY-B04) joins the journal entry on `(group_id, revision)` and the version's key; the join is outer so that a version without its entry fails the read instead of disappearing. Each read is one statement on `SnapshotQuery`: the effective versions with their participant count (and, for the detail, their shares) and the group's retained actors as multisets. The actor set is selected in Java from those actors, because a group has few actors and selecting them in SQL would evaluate the effective versions a second time.
- Rows are mapped after the fetch, not in multiset converters: jOOQ reports a failing converter as an `SQLException`-backed `DataAccessException`, so a data-contract violation would look like a database error and bypass the port's documented `InvalidDataAccessApiUsageException`. `SnapshotQuery.fetch` therefore takes the projection's fields and a mapping; the single-field variant is removed.
- Reuse: `Allocation.canonicalShares` holds the share invariants (nonempty, distinct, summing to the total, canonical order) once for `ExpenseVersion` and `ExpenseDetail`. The split-strategy mapping moves from the history store into `PersistedStates`. Both are behavior-preserving.
- Tests: `FinanceTestFixture.seedExpense` gains an overload with the journal entry's actor and time. `RecordingFinanceStores` implements the new methods by the same selection rule for the Phase D Unit tests.

**Plan measurement (U2, D7).** A disposable migrated database with three groups of 8 actors and 5,400 versions each (4,000 creations, 1,000 corrections, 400 removals, 4 shares per version), analyzed, measured with `EXPLAIN (ANALYZE, BUFFERS)` on the statements the adapter renders. The measurement harness is not committed.

| Read | Plan | Execution |
| --- | --- | --- |
| List at the head (3,600 effective) | Bitmap scans on `finance_expenses_group_revision_unique` for candidates and later versions, hash anti join, hash join to the group's journal entries; participant count by index-only scan on `allocations_pkey` per item | 21.5 ms |
| List at bound 2,700 | Same shape, restricted by the bound in the index condition | 16.3 ms |
| Detail of one key | Index scans on `expenses_pkey` and `change_records_pkey`, nested loop anti join | 0.3 ms |
| Current actors | Sequential scan of the small actors table | 0.3 ms |

The lifecycle subquery of Phase A reads the group's 5,400 journal entries through `change_records_pkey` and filters them in 0.25 ms. The plans are adequate for the MVP; no restructuring and no index is proposed.

**Self-review.**

| Severity | Finding | Disposition |
| --- | --- | --- |
| Medium | Validating mappers inside multiset converters turned a missing journal entry into a jOOQ `DataAccessException` with an `SQLException` cause, contrary to the port's failure contract. | Fixed as described above; the test asserts `InvalidDataAccessApiUsageException` with the adapter's `IllegalStateException` as cause. |
| Low | `SnapshotQuery.fetch(Field)` remained only for a Phase A test. | Removed; the test uses the general variant. |
| Low | `JooqFinancialHistoryStore.latestExpenseVersion` still converts shares inside a multiset converter. Its stored amounts are constrained by the payment domains, so the converter cannot fail on valid schema data. | Unchanged, outside this task's write-side scope. |

Mutation checks against the Integration tests, each reverted afterwards: applying the deletion filter before selection, omitting the later-version probe, taking provenance from the key's latest entry, and sorting actor sets by Java's signed `UUID` order each make `JooqFinancialExpenseReadsIT` fail.

**Checks.**

- Unit: `ExpenseReadValueTests` (5), `ReadValueTests` (3), `RecordingFinanceStoresTests` (6), `ExpenseVersionTests` (8), `JooqFinancialHistoryQueryTests` (1) and `ApplicationModuleStructureTests` (12) pass.
- Integration on the development PostgreSQL: `JooqFinancialExpenseReadsIT` (13) covers T05 and T06 at every bound from 0 to 5 with microsecond timestamps at a non-UTC offset, T07, T08 for all five caller situations at a historical and the current bound, revision zero, closed and archived groups, group isolation, missing, provisioning and exceeded reads, a version without its journal entry, and one statement without `FOR UPDATE` for every outcome. `JooqFinancialReadStoreIT` (8) passes after the `SnapshotQuery` change.
- Integration, for the moved split-strategy mapping and share invariants: `JooqFinancialHistoryStoreIT` (8) and `ExpenseCorrectionAndRemovalIT` (14) pass.
- Not run, because Phase B does not affect them: the remaining Integration and E2E classes and the full suites (Phase G).

### Phase C - Journal projections

**State:** Complete. Gate C approved by the maintainer (2026-12-04), including this decision:

| ID | Question | Decision |
| --- | --- | --- |
| D-C1 | May an expense entry whose kind contradicts its version's deletion flag be presented? | No. It fails as a data-contract error, like an incomplete journal (D5). |

**Changes.**

- `finance.internal.query`: the sealed `JournalEntry` with the variants `ExpenseJournalEntry` (kind and a payload of key, name, payer and total) and `GroupJournalEntry` (resulting state; the kind is always update), both carrying `ChangeMetadata`. `Journal` holds entries in strictly descending order, and `Journal.requireCompleteAt` implements QRY-J03: the first entry is at the resolved revision and there are as many entries. The port gains `journal` and `expenseHistory`; an Expense history without entries is empty, decided as not-found by the operation.
- `finance.internal.persistence`: `JournalQuery` is the one journal projection for the general journal and every entity history. It reads the entries at or before the resolved revision with the version they reference through the composite `(group_id, expense_key, revision)` reference, so a payload is that exact version, including a tombstone. The Expense history adds `key = ?` on the version table, which PostgreSQL serves from `expenses_pkey`. Subject, kind and state are fetched as their stored labels and mapped after the fetch, with an exhaustive switch over the generated subject enum: an unknown subject, a kind that contradicts its subject or the version's deletion flag, or an expense entry without its version is a data-contract error. When the `settlement` label is generated, the switch no longer compiles until P5.1c adds its case (D4).
- The completeness check sits in the adapter's `journal` method, so every consumer of the port inherits it. For that, `SnapshotQuery.fetch` passes the resolved snapshot to the mapping.
- Reuse: `ChangeProvenance` exposes its journal alias so that the journal maps metadata with the same code as the Expense projections. The journal-kind mapping moves from the history store into `PersistedStates`. Both are behavior-preserving.
- Tests: `FinanceTestFixture.seedTransition` seeds lifecycle entries. `RecordingFinanceStores` implements both reads, with the completeness rule, over its expense-only journal.

**Plan measurement.** The same seeded group as in Phase B (5,400 expense entries), measured with `EXPLAIN (ANALYZE, BUFFERS)`; the harness is not committed.

| Read | Plan | Execution |
| --- | --- | --- |
| Journal at the head | Bitmap scan on `change_records_pkey`, hash join to the group's versions | 17.2 ms |
| Journal at bound 2,700 | Same shape | 9.1 ms |
| Expense history of a corrected and removed key | Index scan on `expenses_pkey` for the key, nested loop to `change_records_pkey` | 0.3 ms |

The client round trip of the full 5,400-entry journal is about 150 ms, most of it jOOQ decoding the nested JSON; adequate for the MVP's scale (D6). No index is proposed.

**Self-review.**

| Severity | Finding | Disposition |
| --- | --- | --- |
| Low | An unknown stored subject cannot be seeded in PostgreSQL: the subject enum and the payload check constraint reject it. | The exhaustive mapping is tested offline in `JournalQueryTests` with fabricated rows, including `settlement`; the Integration tests cover every stored subject and kind. |
| Low | Decoding a journal of several thousand entries dominates its round trip. | Recorded with the measurement; pagination stays out of scope (D6). |

Mutation checks against the Integration tests, each reverted afterwards: taking the payload from the key's latest version instead of the referenced one, omitting the completeness check, omitting the key restriction, and omitting the revision bound each make `JooqFinancialJournalReadsIT` fail.

**Checks.**

- Unit: `JournalValueTests` (3), `JournalQueryTests` (2), `RecordingFinanceStoresTests` (7), `ReadValueTests` (3), `ExpenseReadValueTests` (5), `JooqFinancialHistoryQueryTests` (1) and `ApplicationModuleStructureTests` (12) pass.
- Integration on the development PostgreSQL: `JooqFinancialJournalReadsIT` (6) covers T10 at every bound from 0 to 8 with lifecycle entries, a rename, a share change and a removal, compared to the microsecond at a non-UTC offset; T11 for the key, another key, an unknown key and another group's key at every bound; T12 with a gap below the head; revision zero; missing, provisioning and exceeded reads; and one statement without `FOR UPDATE` for every outcome.
- Integration, for the `SnapshotQuery` change and the moved kind mapping: `JooqFinancialReadStoreIT` (8), `JooqFinancialExpenseReadsIT` (13) and `JooqFinancialHistoryStoreIT` (8) pass.
- Not run, because Phase C does not affect them: the remaining Integration and E2E classes and the full suites (Phase G).

### Phase D - Read operations

**State:** Complete. Gate D approved by the maintainer (2026-12-04), including this decision:

| ID | Question | Decision |
| --- | --- | --- |
| D-D1 | What does a successful read return: a type nested in the port's `SnapshotRead`, or a top-level type? | The top-level `FinancialView<T>`, the snapshot and the projection it describes. It replaces the nested `SnapshotRead.Resolved`, so the port's resolution and the operations' success are the same type. |

**Changes.**

- `FinancialReadProtocol` holds the order of checks once, like `ExpenseMutationProtocol` for writes: `requireMember`, then the caller's identity, then one `Transactions.executeRead` segment with exactly one port call. From that call's `SnapshotRead` it decides readiness through the root's shared `requireReady`, then a ready root without a resolution as a bound above the head, then the operation's own outcome. The segment abstains on success and rolls back on an expected failure; unexpected port failures propagate unchanged.
- `ExpenseReadService` (list, detail, history) and `GroupFinanceReadService` (journal, actors) are operation-scoped services over the protocol and the port. Their inputs are the immutable `GroupReadQuery` and `ExpenseReadQuery`; the actor list takes only the group. A successful read returns a `FinancialView`, the snapshot and the projection (D-D1). The detail is not found for an empty `Optional`, the history for an empty journal.
- `FinancialReadFailure` has the variants `NotAdmitted`, `GroupNotReady`, `RevisionAboveHead` and `ExpenseNotFound`. `RevisionAboveHead` is the specification's out-of-range bound; malformed bounds are rejected by the HTTP adapter before admission (Phase E), and both map to `finance_invalid_revision`.
- `FinancialView` is promoted from `SnapshotRead.Resolved`; `SnapshotRead` now holds the root lookup and an optional `FinancialView`. The adapter, the recording fake and their tests follow the rename without behavior change.
- Reuse: `TestCaller` moves from the expense tests to `finance.internal.testing`, so the mutation and read operation tests share one identity and evidence fake.

**Self-review.**

| Severity | Finding | Disposition |
| --- | --- | --- |
| Medium | The first version of `FinancialReadServiceIT` bound the caller around the service call instead of the test invocation, so the operation scope saw an anonymous caller. | Fixed in the test; production code was unaffected. The test now confirms that the services resolve with the production identity, evidence and transaction ports. |
| Low | The actor list can never be above the head, yet it runs through the same bound check. | Kept: one protocol for all five reads; the Unit test confirms that an ignored bound yields the current head. |

Mutation checks against the Unit tests, each reverted afterwards: deciding the bound before readiness and making a port call before admission each make `FinancialReadOperationTests` fail.

**Checks.**

- Unit: `FinancialReadOperationTests` (27) covers, for all five operations, no port call or segment for an anonymous caller, a caller without evidence and evidence for another group, at an existing, provisioning and missing group; not ready before a bound above the head before not found; exactly `begin`, one port call and `ABSTAIN` for a reader without an actor; not found for an unknown key, a removal and a bound before creation, with the history kept after removal; propagation of a port failure. It also requires an authenticated caller once evidence admits.
- Unit, for the moved `TestCaller`: `ExpenseCreationServiceTests` (12) and `ExpenseCorrectionAndRemovalServiceTests` (9) pass; `RecordingFinanceStoresTests` (7) and `ApplicationModuleStructureTests` (12) pass.
- Integration on the development PostgreSQL: `FinancialReadServiceIT` (2) resolves both services in the operation scope, reads a detail as an admitted member without an actor, and rejects a caller without evidence.
- After the `FinancialView` promotion, repeated: Unit `FinancialReadOperationTests` (27), `ReadValueTests` (3), `ExpenseReadValueTests` (5), `JournalValueTests` (3), `JournalQueryTests` (2), `RecordingFinanceStoresTests` (7) and `ApplicationModuleStructureTests` (12); Integration `JooqFinancialReadStoreIT` (8), `JooqFinancialExpenseReadsIT` (13), `JooqFinancialJournalReadsIT` (6) and `FinancialReadServiceIT` (2). All pass.
- Not run, because Phase D does not affect them: the remaining Integration and E2E classes and the full suites (Phase G).

### Phase E - Routes

**State:** Complete. Gate E approved by the maintainer (2026-12-04), including this decision:

| ID | Question | Decision |
| --- | --- | --- |
| D-E1 | What shows that no SQL statement runs before admission (T01)? | No statement on the `finance` schema in a server-wide jOOQ log, with a positive control in the same test. Finance reaches PostgreSQL only through jOOQ, so this covers all Finance state (QRY-A03); statements of admission itself belong to other modules. |

**Changes.**

- D8: `FinanceProblems` is the one definition of the membership challenge (requirement ID `group-membership`, path-affine caching) and of the problems both route families report: not ready and expense not found. `ExpenseProblems` delegates to it; its remaining codes are unchanged. The only text that changed is the message of the defect raised for an unexpected role denial, which never reaches a client.
- `PathIdentifiers` holds the canonical UUID check that `ExpenseCommands` had privately; mutation and read routes share it.
- `FinancialReadRequests` converts a read request before its operation runs: path identifiers first (`validation_failed`), then the bound (`finance_invalid_revision`). The bound is read from all raw values of `maxRevision`, so a repeated parameter and a single value containing a comma are both rejected; a single value is decoded by `FinancialRevisionCodec`, zero included. `/actors` ignores `maxRevision` like any unknown parameter.
- `FinancialReadBodies` holds the wire records named after the contract DTOs (`ActorListDto`, `ExpenseListDto`, `ExpenseDetailDto`, `JournalViewDto` and their parts). The snapshot fields are explicit record components rather than an unwrapped object, so each record reads like its TypeScript declaration. `createdAt` is formatted with `DateTimeFormatter.ISO_INSTANT` (UTC, `Z`, fraction only when present). Membership states map `active` and `removed` to `active` and `inactive`. The journal entry is a sealed interface whose switch over the sealed `JournalEntry` fails to compile when P5.1c adds `settlement` (D4).
- `FinancialReadResponses` answers in the failure table's order: a rejected request, then the operation's outcome. A bound above the head and a malformed bound get the same problem. Successes send `Cache-Control: no-store`.
- Routes: `ExpenseController` gains `GET /expenses`, `/expenses/{expenseKey}` and `/expenses/{expenseKey}/history`; the new `GroupFinanceController` serves `GET /history` and `/actors`. Each handler dispatches exactly one read operation through the request's ingress.
- Tests: `FinanceHttpFixture` holds the server, attestation acquisition, clock and assertions that `ExpenseHttpE2E` had privately; both HTTP E2E classes use it, and the `ExpenseHttpE2E` scenarios are unchanged. `JooqStatementLog` records every jOOQ statement of a context on any thread, because the lexically scoped `JooqStatementCapture` cannot observe requests handled on the server's threads.

**Wire check against the frontend codec.** A throwaway harness, not committed, captured the nine success bodies of `FinancialReadHttpE2E` from PostgreSQL and passed each through the frontend's own `decodeExpenses`, `decodeExpense`, `decodeHistory` (with the entity selection for the Expense history) and `decodeActors`, with the request's group and bound as context. All nine decoded. Lifecycle entries cannot be produced over HTTP before P5.3, so the `group` variant is checked by the exact JSON in `FinancialReadControllerTests` against the codec's structure (`subject`, `kind: "update"`, `newState`).

**Self-review.**

| Severity | Finding | Disposition |
| --- | --- | --- |
| Medium | T01 asks for "no SQL statement executed" before admission, but the log sees only jOOQ statements, and the application also reaches PostgreSQL outside jOOQ (its transactions run through Hibernate). Whether admission itself issues statements was not examined. | Measured as no statement on the `finance` schema, which covers all Finance state: Finance accesses PostgreSQL only through jOOQ and has no JPA entities. A positive control in the same test shows the log observes an admitted read's statement. Decision D-E1. |
| Low | Two of my test expectations were wrong at first: a group ID without hex letters is unchanged by uppercasing, and the list's actors exclude a participant who is neither payer nor author (QRY-E05). | Fixed in the tests; production code was unaffected. |
| Low | The fixture extraction touches `ExpenseHttpE2E`. | Only its private helpers moved; its six scenarios pass unchanged. |

Mutation checks against the Unit and component tests, each reverted afterwards: accepting the first of repeated bounds, omitting `Cache-Control: no-store` on successes, and spelling a former member's status `removed` each make `FinancialReadControllerTests` fail, together with `FinancialReadRequestsTests` or `FinancialReadResponsesTests` where they cover the unit.

**Checks.**

- Unit and component: `FinancialReadControllerTests` (7) runs every route through the production servlet stack, security chain and JSON mapper: exact bodies of all five routes, including a historical detail, a former participant shown as `inactive`, an empty journal at revision zero and ignored unknown parameters; the `group` journal variant and sub-second instants through the application mapper; not ready, a bound above the head and not found for admitted members; nine malformed bounds on four routes and noncanonical identifiers, with and without evidence and for an unknown group, before any transaction (T02); for existing, provisioning and missing groups a challenge byte-identical to the mutation route's, and evidence for another group rejected; no bearer, expired and wrong-profile bearers. `FinancialReadRequestsTests` (4) and `FinancialReadResponsesTests` (4) cover the conversion and the mapping offline, including that reads and mutations answer shared failures identically (D8).
- Unit, for the moved helpers and the shared mapping: `ExpenseControllerTests` (8), `ExpenseProblemsTests` (4), `ExpenseCommandsTests` (5), `ExpenseRequestJsonTests` (7), `FinancialRevisionCodecTests` (2) and `FinancialReadOperationTests` (27) pass.
- Module structure (T17): `ApplicationModuleStructureTests` (12) and `ModuleVerificationFixtureTests` (14) pass; no module dependency was added.
- E2E with real credentials and PostgreSQL: `FinancialReadHttpE2E` (4) reads all five routes after real creations and corrections, with `createdAt` equal to the stored timestamps, exact shares and actor sets, and one Finance statement per read (T16); without a bearer, with an expired bearer, without evidence, with evidence for another group, user or session and with expired evidence, every route is rejected without a Finance statement, and existing, provisioning, rootless and missing groups answer identically for a member and an outsider (T01); a member without an actor reads `/actors` with ignored bounds and the empty expense list (T09); Tomcat-parsed empty, noncanonical, out-of-domain and repeated bounds and noncanonical identifiers are rejected without a Finance statement, and the failure table reaches admitted members (T02). `ExpenseHttpE2E` (6) passes with the extracted fixture.
- Not run, because Phase E does not affect them: the Integration classes, the remaining E2E classes and the full suites (Phase G). The frontend's own test suite was not run; its decoders were exercised only by the throwaway harness.

### Phase F - Consistency and statement evidence

**State:** Complete. Gate F approved by the maintainer (2026-12-04), including this decision:

| ID | Question | Decision |
| --- | --- | --- |
| D-F1 | Is T13's interleaving-dependent detection of a split read sufficient? | Yes, together with T15: T13 shows consistent responses under real concurrent commits, and T15's exact count of one statement per read is the deterministic guard of the same property. |

**Changes.** One test class, `FinancialReadConsistencyE2E` in `finance.internal.api`, over real HTTP and PostgreSQL with the `FinanceHttpFixture` of Phase E. Writes are the P4.2 routes, so every commit follows the production pattern (PQ1). No production code changed.

- T13: four readers loop over all five routes while three writers each create, correct and remove four expenses in the same group, 36 commits in all. Each observed response is checked for its own invariants: list items at or below the snapshot revision and strictly descending; a journal of exactly `R` entries, `R` down to 1; an Expense history of only that key, descending, at or below `R`; detail shares summing to the total and numbering `participantCount`. Each response is then compared with the same caller's bounded read at its own revision after the writers stopped. Because history is immutable, a response that mixes a later snapshot into an earlier revision differs from that read. The test requires the list to have been observed at three or more revisions, so the readers demonstrably overlap the writes. Each writer also reads its own expense after every acknowledgment while the others commit.
- T14: after each acknowledged creation, correction and removal, the next unbounded list, detail, journal and Expense history show exactly the acknowledged revision, kind and name. After the removal, the detail is not found and both histories start with the `delete` entry.
- T15: the server-wide statement log (D-E1) shows exactly one Finance statement, without a row-lock clause, for all five routes on success, at a provisioning and a rootless group, for a bound above the head, and for not found (unknown key in detail and history, detail before creation). In a second test, a fixture transaction holds the root lock with `FOR UPDATE`, and a correction queued behind it is observed as the only lock waiter with `PostgresLockWaits`. Reads of all five routes then complete with the pre-lock revision. The correction is still the only waiter and still pending, and it commits once the lock is released.

**Would each test fail if its guarantee broke?** Mutation checks in a scratch copy, each reverted afterwards:

| Mutation | Result |
| --- | --- |
| The list takes its snapshot from one statement and its items from a second | T13 failed in 2 of 2 runs (an item's `change.revision` above the response's revision); T15 fails deterministically (two statements) |
| The journal takes its snapshot from one statement and its entries from a second | T13 failed in 2 of 2 runs (entry count differs from the revision) |
| The snapshot query locks the root row `FOR SHARE` | Both T15 tests fail: the row-lock clause is found, and the reads do not complete while the root lock is held |

T13 can only catch a two-statement projection when a commit lands between the two statements, so its detection is probabilistic in principle; with continuous writes it detected every mutation run. T15's statement count is the deterministic guard of the same property. Decision D-F1.

**Self-review.**

| Severity | Finding | Disposition |
| --- | --- | --- |
| Medium | T13's detection of a split read depends on interleaving. | Combined with T15's deterministic one-statement count; see D-F1. |
| Low | The list's actor set includes the caller, so the settled re-read must use the observing caller. | The comparison is keyed by caller and bounded path. |
| Low | Actor statuses are current, not versioned, so a membership change during T13 would make settled re-reads differ legitimately. | T13 changes no membership; `/actors` responses are checked only for status, not compared. |

**Checks.**

- E2E: `FinancialReadConsistencyE2E` (4) passed three times on its own and once together with `FinancialReadHttpE2E` (4) and `ExpenseHttpE2E` (6) under the E2E profile's concurrent class execution.
- Not run, because Phase F changes no production code: Unit, Integration, the remaining E2E classes and the full suites (Phase G).

### Phase G - Aggregate acceptance

**State:** Complete. Gate G approved by the maintainer (2026-12-04), including D-G2 and D-G3. The maintainer accepted the green CI pipeline of branch head `167e3eff` in place of local full suites, ran `./scripts/test-compose.sh` with a passing result, and ran [acceptance.py](acceptance.py) against the Compose stack with all checks passing, covering the four manual scenarios.

| ID | Question | Decision |
| --- | --- | --- |
| D-G1 | How does the journal treat a stored `settlement` subject, which the schema admits since P5.1a, until P5.1c adds its read variant? | It fails explicitly as a data-contract error naming the Settlement (maintainer, 2026-12-04). Presenting the journal without the entry would break QRY-J03's completeness, and a placeholder variant would publish a wire shape before P5.1c defines it. Expense history is unaffected, because it selects only entries of its own key. |
| D-G2 | When are QRY-J06, D4 and the P5.1c coordination row aligned with D-G1? | In Phase H, together with the other documentation; the behavior is accepted at Gate G. |
| D-G3 | May the acceptance script extend the P4.2 script's `Acceptance` class rather than import only its helper functions? | Yes: it reuses registration, attestations and the response checks without copying them; the accounts keep P4.2's `p42-` e-mail prefix. |

**Integration with `main`.** The branch merged `main` with the P5.1a Settlement schema (`settlement` change subject, `finance.settlements`, `change_records.settlement_key`). The merge had no textual conflicts. The regenerated jOOQ enum made the journal's subject switch non-exhaustive, and `JournalQuery` maps `settlement` to the error of D-G1. When P5.1c adds the Settlement entry to the sealed `JournalEntry`, the compiler reports the switches in `JournalQuery` and `FinancialReadBodies` that must handle it. **Handoff:** P5.1b must not release Settlement writes before P5.1c's read variant, or the journal of every group with a Settlement fails with `500 internal_error`. This matches the P5 foundation's requirement that P5.1b and P5.1c are accepted together. Phase H aligns the wording of QRY-J06, D4 and the P5.1c coordination row with this state.

**Branch review** against the specification and the review checklist:

| Severity | Finding | Disposition |
| --- | --- | --- |
| Medium | QRY-T12 was covered only at the port: no test showed that a journal violating its data contract reaches the client as the generic `500 internal_error` without a partial body. | `FinancialReadHttpE2E` covers a gap below the head and a Settlement entry over HTTP; both are the exact generic problem body, and the Expense history of the Settlement group stays readable. |
| Medium | The P5.1a merge admits a subject the read model cannot present. | D-G1, with Integration coverage in `JooqFinancialJournalReadsIT` and Unit coverage in `JournalQueryTests`. |
| Low | The Settlement seed lived privately in one IT, while the E2E needs the same rows. | `FinanceTestFixture.seedSettlement` serves both. |
| Low | `JooqFinancialReadStore` accepted a null `JooqAccess`; two Javadoc lines exceeded the line length. | Null check added; lines rewrapped. |
| None | The frontend's request paths in `finance-api.ts` against the routes; module dependencies; `var` and explicit types; transaction and lock behavior of reads. | Consistent; no change. |

**Acceptance script and runbook** (PQ2): [acceptance.py](acceptance.py) and [acceptance-runbook.md](acceptance-runbook.md). The script loads the P4.2 script as a module by path, without writing bytecode into its directory, and extends its `Acceptance` class. It reuses the edge requests, accounts, attestations, reporting, the committed-state queries and the invariant checks unchanged. After every write it compares the committed state with a hand-built expectation, as P4.2 does. It then compares each read body in full with the body derived from those committed rows by the specification's rules (QRY-B01 to B04, E01 to E05, J01 to J05), including `createdAt` from the stored `created_at`. Bob joins only after revision 3, so scenario 3 reads at a revision from before he joined. The derivation was checked offline against a hand-written state covering effective selection, tombstones, actor sets with an inactive and an absent caller, lifecycle, and the 0, 3 and 6 fraction digits of `createdAt`. The script has not run against a Compose stack; that is the maintainer's acceptance step.

**Checks** on the final tree, each in an isolated checkout:

- Unit: `JournalQueryTests`, `JournalValueTests`, `RecordingFinanceStoresTests`, `FinancialReadOperationTests`, `FinancialReadControllerTests`, `ApplicationModuleStructureTests`, `ModuleVerificationFixtureTests` (72) after the merge.
- Integration: every Finance IT (69) after the merge; `JooqFinancial*IT` (53) after the last changes.
- E2E: `FinancialReadHttpE2E`, `FinancialReadConsistencyE2E`, `ExpenseHttpE2E`, `Finance*SchemaE2E`, `FinanceHistoryMigrationE2E`, `JooqFinancial*E2E` (59) after the merge; `FinancialReadHttpE2E` (5) after the last changes.
- Not run: the full Unit, Integration and E2E suites and the Compose smoke, which are the maintainer's Gate G items.

### Phase H - Documentation

**State:** Complete. Gate H approved by the maintainer (2026-12-04), including this decision:

| ID | Question | Decision |
| --- | --- | --- |
| D-H1 | Does the backlog record the release constraint for P5.1b now, or only at Phase I? | Now: the P5.1b entries name P5.1c as a release precondition, and the P5.1c entry names replacing the explicit Settlement failure. Marking P4.3a complete stays with Phase I. |

**Changes.**

- [Persistence architecture](../../../architecture/persistence.md#revision-aware-reads): a section on revision-aware reads next to the expense mutations. It describes the read port and its one statement per read under `READ COMMITTED`, and the shared building blocks: revision resolution and lifecycle at a bound, effective selection before the removal filter, exact provenance, and current actor status. It also covers journal completeness, the Expense history, the explicit failure for stored Settlement entries, the protocol's order of checks, and the routes. The verification boundary names the read tests.
- [Phase 4 foundation](../../integration/phase-4-foundation.md): the status and the API coordination name the read routes as implemented in the P5 shapes, and the balance route as P4.3b's. The read contract no longer defers the per-expense history.
- [Phase 5 foundation](../../integration/phase-5-foundation.md#rest-and-frontend-handoffs): P4.3a delivered the Expense and group parts of the read contract, including the Expense history endpoint, and P5.1c adds the Settlement variant to the same provider (Q1, Q2). The release constraint for P5.1b's Settlement writes appears in the read handoff and the coordination table.
- [Domain model](../../../data-model-design.md), [architecture overview](../../../architecture.md) and [technical stack overview](../../../stack/overview.md): status statements that described Finance reads as future work, and in the stack overview also the Finance mutation routes and persistence that P4.2 and P3 had already delivered.
- [Specification](specification.md): status, and QRY-J06, D4 and the P5.1c coordination entry per D-G2.
- [Backlog](../backlog.md): the release constraint for P5.1b in its lane table row and task entry and in the P5.1c entry (D-H1).

**Self-review.** I searched the documentation for the route names, "read provider", "query provider", "revision-aware", "journal" and "P4.3a", and for paraphrases such as "remain planned" and "pending". Task records of other tasks describe their own time and stay unchanged. The [backlog](../backlog.md) still lists P4.3a as open; Phase I marks it complete after the merge. The frontend architecture describes the consumer and needed no change. The relative links and anchors of every changed document resolve, and `git diff --check` reports no whitespace errors.

### Phase I - Independent review and merge

**State:** In progress.

**Review findings.**

| Source | Finding | Disposition |
| --- | --- | --- |
| PR #54 | T13 accepted `404` from every expense route, so a history of an acknowledged expense that became unavailable during concurrent writes went undetected (QRY-J05, R05). | Fixed in the test. Readers pick keys only after their creation was acknowledged, and each observation records this. An unbounded Expense history of such a key must succeed, also after its removal. `404` remains valid for an unknown key's detail and history and for a removed expense's detail, and every success still undergoes the consistency and bounded replay checks. Mutation check in a scratch copy: the history reports not found when its newest entry is a removal by another actor than the caller. The original T13 passed under this mutation, the fixed T13 failed on the new assertion. |
| PR #54 (non-blocking) | T13 still accepted `404` for the detail of an acknowledged expense without checking that it had been removed, so a live expense that was intermittently not found went undetected (QRY-E03). | Fixed in the test. After such a `404`, the reader immediately reads the key's Expense history and requires its newest entry to be the `delete`. A `404` carries no revision, but the history request starts after the detail's response, so its snapshot contains every commit the detail's did (QRY-R05); a removal is final and keys are never reused, so a newest entry other than `delete` proves the expense was live when the detail was not found. Mutation check in a scratch copy: the detail reports not found to every caller but the author of the effective version, which the writers' own reads cannot notice. The committed T13 passed under this mutation, the extended T13 failed on the new assertion. |
| PR #54 (non-blocking) | T13 checked read-after-write only for each writer's own expense, not for the concurrent readers' responses (QRY-R05). | Fixed in the test. Writers raise a shared highest acknowledged revision with `Math::max` after every acknowledged creation, correction and removal, and readers capture it immediately before each request. Every successful response of the five routes, `/actors` included, must report at least that revision. The floor is read before the request and raised only after an acknowledgment, so it never exceeds a revision committed before the request started, and a concurrent acknowledgment can only leave it lower than necessary. Mutation check in a scratch copy: `/actors` reports the head minus one, a stale snapshot that neither the consistency checks nor the replay compare. T13 of the previous commit passed under this mutation, the extended T13 failed on the new assertion; the root-lock test failed in both, since it pins the `/actors` revision in one fixed scenario. |

**Checks.**

- E2E: `FinancialReadConsistencyE2E` (4) passed three times on its own in an isolated copy of the branch after each fix.
- Not run, because only this test changed: Unit, Integration, the remaining E2E classes and the full suites.

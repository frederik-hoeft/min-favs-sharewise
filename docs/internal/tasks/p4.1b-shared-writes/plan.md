# P4.1b - Shared write persistence: implementation plan

**Status:** Draft for review, together with the [P4.1b specification](specification.md). Checkboxes mark verified and human-approved work, not prepared patches. **Workflow:** [AI development workflow](../../../development/ai-development-workflow.md).

## Baseline and prerequisites

- [x] P4.1a (schema and generated jOOQ metadata) and P3.4 (`advanceRevision`) are merged into `main`.
- [ ] Specification and this plan reviewed in the draft MR; the P4.2 owner confirms that the port meets WRT-01 to WRT-05.
- [ ] Task branch `task/p4.1b-shared-writes` updated from the current `main` before merge.
- [ ] Validation: `./mvnw clean verify` in the dev container against PostgreSQL 18 and a green GitLab pipeline.

The task adds no migration and no generated source. The original A/B implementation is followed by three task-owner-approved review-fix patches C1, C2 and C3. The supplied PR #50 head is `0a2ea36e597d7c97f3e41fde204c4c97922e7904`. Review all three patches and run real PostgreSQL verification, CI and relevant deployment smoke before merge; no acceptance or merge is implied.

```mermaid
flowchart LR
    A["A: Values, port, adapter + tests"] --> B["B: Docs + review + acceptance"]
```

## Phase A - Values, port, adapter and tests

**Scope:** HIS-V01–V07, HIS-P01–P08, HIS-T01–T13 (including C2/C3 regressions).

- [ ] Package `finance.internal.history`: `SplitStrategy`, `ChangeKind`, `ExpenseVersion` over P3.3's `Allocation` (invariants, canonical share order, `tombstoneAt`), sealed `FinancialChange` with `ExpenseChange`, and the port `FinancialHistoryStore`.
- [ ] Adapter `finance.internal.persistence.JooqFinancialHistoryStore` (`@Repository @Scope("operation")`, `JooqAccess`): application-generated keys (C1 supersedes the original `newExpenseKey` contract), `latestExpenseVersion` as one typed nested projection (C2), `append` as snapshot check, one read of root revision and key lifecycle, version insert, allocation inserts of at most 4096 rows, journal insert. No transaction control, no revision update.
- [ ] `ExpenseVersionTests` (Unit), `JooqFinancialHistoryStoreIT` (rollback-only segment), `JooqFinancialHistoryStoreE2E` (real commits on a disposable database, committed state observed on independent connections, statement capture).
- [ ] Run `./mvnw clean verify` and `git diff --check`.

**Suggested commit:** `P4.1b-A: Add shared Finance history persistence`

## Phase B - Documentation, review and acceptance

- [ ] [Persistence architecture](../../../architecture/persistence.md): the shared write capability replaces "No application code writes these tables yet"; verification paragraph extended.
- [ ] [Phase 4 foundation](../../integration/phase-4-foundation.md) status: P4.1b implemented.
- [ ] Independent review of the complete MR against the specification and WRT-01 to WRT-05; findings resolved or recorded.
- [ ] P4.2 owner informed; backlog checkbox only after merge.

**Suggested commit:** `P4.1b-B: Document shared Finance history persistence`

## Phase C1 - Shared UUIDv7 generation

Replace UUID-only queries for Expense logical keys and IAM refresh selectors with a shared application generator. Preserve invitation wall-clock material, database insert defaults, independent bearer secrets, history lifecycle checks and transaction ownership. Verify RFC layout, boundaries, concurrency, DI and IAM workflows. Update P4.2's D6 handoff without editing its WIP branch.

**Suggested commit:** `P4.1b-C1: Eliminate standalone UUIDv7 allocation queries`

**Agent checkpoint:** Supplied archive reconstructed to exact PR #50 tree `b1b9f6317b808c1ae15f39941ab35f831f23694c`; Maven cache, JDK/Maven archives and Maven descriptors matched the supplied manifests. Baseline `mvn -B -ntp -o -Punit-tests clean verify` passed 630 tests; C1 passed 635, including UUID bit layout, invalid timestamps, clock rollback, concurrent same-millisecond generation, singleton wiring and module structure. Test compilation includes the PostgreSQL fixtures. Self-review: use the existing adjustable test clock; do not publish another unqualified Clock bean; remove the now-obsolete persistence-level UUID test and replace it with shared infrastructure coverage. Only the invitation UUID/wall-clock query remains among explicit production UUIDv7 projections. At C1, Finance had no production generator consumer; C3 declares the named-interface dependency for canonical ordering, and P4.2 adds its creation service. PostgreSQL Integration/E2E, smoke, independent re-review and downstream handoff acceptance remain open (no PostgreSQL server or container runtime available here).

## Phase C2 - Latest-version multiset projection

Use generated inverse composite-FK navigation and a typed nested allocation projection. Preserve complete latest versions including tombstones, test exact group/key/revision correlation and capture the one-statement read. Reconcile statement budgets and persistence documentation.

**Suggested commit:** `P4.1b-C2: Project expense versions using jOOQ multisets`

**Agent checkpoint:** The adapter projects the complete latest Expense version and its shares through `EXPENSES.allocations()` and a typed `MULTISET`; no hand-written allocation FK predicate or generated-source edit. The initial offline mock returned an untyped empty result, which jOOQ could not decode as a nested record; correct the rendering test to capture the statement and stop before execution. The corrected test passed and verifies all three generated correlation predicates and latest-revision ordering. The new PostgreSQL E2E regression covers committed versions with the same logical key and revision across groups, changed allocations, missing keys and tombstones; capture exactly one statement for each read. Existing volume, precondition and atomicity tests are retained. The final strict offline `mvn -B -ntp -o -Punit-tests clean verify` passed all 636 unit tests, including module verification and SQL rendering; all Integration/E2E sources compile. The PostgreSQL fixture host is unavailable here, so result decoding, actual statement counts, transaction/rollback behavior and the 13,108-share case remain mandatory real-database checks. Minor C1 test import grouping normalized. No migrations, generated metadata, dependencies or frontend code changed. Final acceptance requires the full database-enabled verify, CI, affected authentication/deployment smoke, independent re-review and P4.2 owner handoff (D6, named interface and statement budgets).

## Phase C3 - Canonical ordering and persistence guarantees

Task owner approved all four P3 follow-up findings on PR #50: share the canonical UUID comparator across accounting and history, verify occupied-revision rejection across journal subjects, clarify snapshot provenance and distinguish confirmed rollback from uncertain commit. Preserve the existing mutation protocol, schema and adapter statements.

**Suggested commit:** `P4.1b-C3: Unify canonical UUID ordering and refine history persistence guarantees`

**Agent checkpoint (2026-12-02):** Continued from the exact reviewed PR #50 head `c225b92a4221c8ff020f75e0e03340459dd46a9d` (tree `db46e09a987357261303002109ae26c96ef2ba95`), preserving the parked P5.4 workspace. Re-read the repository instructions, engineering-quality and documentation skills and review checklist. Shared `UuidComparators.CANONICAL` compares both UUID halves unsigned and is used by `SplitCalculator` and `ExpenseVersion`; two comparator tests cover both sign boundaries and deterministic lexical equivalence, and one ExpenseVersion test verifies allocation order through tombstone construction. Self-review/check finding: the initial unit run exposed the architecture test's exact Finance dependency allowlist; add the approved `shared::identifiers` entry without relaxing other dependencies. The subsequent strict offline `mvn -B -ntp -o -Punit-tests clean verify` passed all 639 unit tests (no failures, errors or skips), including module verification and existing accounting regressions; production/test compilation and packaging succeeded. HIS-T12a seeds a committed lifecycle prefix and checks SQLSTATE 23505 on `change_records_pkey`, unchanged committed root and journal, no partial Expense/allocations, and a valid append at the next revision. The E2E source compiles but cannot execute here because no PostgreSQL server/container runtime is available. The port JavaDoc, specification, risk table and persistence architecture now state the precise coordinate and confirmed-rollback guarantees; no runtime transaction or persistence algorithm change beyond canonical ordering. Maven descriptors still match the supplied manifest; no dependency, migration, generated metadata, IAM or frontend changes. Final database-enabled verify, CI, affected IAM smoke, independent re-review and P4.2 handoff remain required. See the C3 patch manifest and validation logs for exact replay evidence.

## Phase C4 - Journal comparison regression fix

**Agent checkpoint (2026-12-02):** GitLab MR !61 E2E run at `3a2fe24a` reported 251 tests, one failure, no errors or skips. HIS-T12a reached the final journal-prefix comparison after the exact uniqueness, committed rollback, root/journal preservation and next-revision assertions passed. The two journal rows printed identically; jOOQ 3.21.9 `ResultImpl.equals` only compares another `ResultImpl`, whereas `subList` returns a regular list. Normalize the test-only journal helper with `List.copyOf`, retaining full ordered record equality and all assertions. A database-free reproduction with the supplied jOOQ and generated `ChangeRecordsRecord` verified the original mismatch, corrected prefix equality and rejection of different records. Self-review: use standard list equality at the helper boundary instead of weakening individual assertions or changing production code. Strict offline `mvn -B -ntp -o -Punit-tests -DtestParallelism=16 clean verify` passed all 639 unit tests, including test compilation and packaging. Both changed files' predecessor blob hashes match the failing remote head; the local C3 tree predates subsequent remote changes. Full PostgreSQL E2E rerun and final acceptance remain required; no local database execution claimed.

## Coordination

| Topic | Agreement |
| --- | --- |
| P4.2 gate | P4.2 updates from `main` after this merge, injects `UuidV7Generator` (Finance already declares `shared::identifiers` for canonical UUID ordering in C3) instead of requesting a key from `FinancialHistoryStore`, reconciles D6 and statement budgets, replaces its own `SplitStrategy` with `finance.internal.history.SplitStrategy`, and builds its services on `FinancialHistoryStore`. Its correction and removal read `latestExpenseVersion` after `lockExisting` and append after `advanceRevision`; removal uses `tombstoneAt`. |
| P4.2a bounds migration | This task adds no migration. Its tests use amounts of at most `2147483647`, so they stay valid after P4.2's `payment_minor` domains. |
| Test fixtures | P4.1b keeps its committed-state helpers local to its E2E test; P4.2 extends `FinanceTestFixture` without conflicts. |
| Statement budgets | `append` adds one read before its inserts; `latestExpenseVersion` uses one statement (C2); UUID allocation adds no statement (C1). P4.2 reconciles its statement budgets and capture tests at the handoff. |
| P5 | P5.1b adds a Settlement subject to `FinancialChange` and its insert to the adapter; P5.3a adds the lifecycle subject together with its root state update. Neither adds a second journal writer. |

## Risks

| Risk | Mitigation |
| --- | --- |
| Two `SplitStrategy` enums after the P4.2 update | Agreed replacement at the P4.2 gate (its plan note allows it). |
| A caller appends without `advanceRevision` | `append` checks the version against the snapshot and stored root coordinate; it cannot prove snapshot provenance. The caller owns root-lock acquisition and exactly-once revision allocation; the journal primary key `(group_id, revision)` rejects occupied coordinates across subjects. |
| Exception during completion | Only confirmed rollback before commit establishes absence of the attempt and allows reuse of its pending coordinate; failed commit may be uncertain, and post-commit failure does not undo durable changes. No retry or compensation in the store. |
| Large share counts | Chunked inserts; the 4097-share E2E test proves the chunking through captured statements, the 13108-share IT the volume. |

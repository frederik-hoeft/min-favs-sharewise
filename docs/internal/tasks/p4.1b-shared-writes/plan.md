# P4.1b - Shared write persistence: implementation plan

**Status:** Draft for review, together with the [P4.1b specification](specification.md). Checkboxes mark verified and human-approved work, not prepared patches. **Workflow:** [AI development workflow](../../../development/ai-development-workflow.md).

## Baseline and prerequisites

- [x] P4.1a (schema and generated jOOQ metadata) and P3.4 (`advanceRevision`) are merged into `main`.
- [ ] Specification and this plan reviewed in the draft MR; the P4.2 owner confirms that the port meets WRT-01 to WRT-05.
- [ ] Task branch `task/p4.1b-shared-writes` updated from the current `main` before merge.
- [ ] Validation: `./mvnw clean verify` in the dev container against PostgreSQL 18 and a green GitLab pipeline.

The task adds no migration and no generated source. It is delivered in two reviewable steps.

```mermaid
flowchart LR
    A["A: Values, port, adapter + tests"] --> B["B: Docs + review + acceptance"]
```

## Phase A - Values, port, adapter and tests

**Scope:** HIS-V01–V07, HIS-P01–P08, HIS-T01–T13.

- [ ] Package `finance.internal.history`: `SplitStrategy`, `ChangeKind`, `ExpenseVersion` over P3.3's `Allocation` (invariants, canonical share order, `tombstoneAt`), sealed `FinancialChange` with `ExpenseChange`, and the port `FinancialHistoryStore`.
- [ ] Adapter `finance.internal.persistence.JooqFinancialHistoryStore` (`@Repository @Scope("operation")`, `JooqAccess`): `newExpenseKey` via `uuidv7()`, `latestExpenseVersion` as two plain reads, `append` as snapshot check, one read of root revision and key lifecycle, version insert, allocation inserts of at most 4096 rows, journal insert. No transaction control, no revision update.
- [ ] `ExpenseVersionTests` (Unit), `JooqFinancialHistoryStoreIT` (rollback-only segment), `JooqFinancialHistoryStoreE2E` (real commits on a disposable database, committed state observed on independent connections, statement capture).
- [ ] Run `./mvnw clean verify` and `git diff --check`.

**Suggested commit:** `P4.1b-A: Add shared Finance history persistence`

## Phase B - Documentation, review and acceptance

- [ ] [Persistence architecture](../../../architecture/persistence.md): the shared write capability replaces "No application code writes these tables yet"; verification paragraph extended.
- [ ] [Phase 4 foundation](../../integration/phase-4-foundation.md) status: P4.1b implemented.
- [ ] Independent review of the complete MR against the specification and WRT-01 to WRT-05; findings resolved or recorded.
- [ ] P4.2 owner informed; backlog checkbox only after merge.

**Suggested commit:** `P4.1b-B: Document shared Finance history persistence`

## Coordination

| Topic | Agreement |
| --- | --- |
| P4.2 gate | P4.2 updates from `main` after this merge, replaces its own `SplitStrategy` with `finance.internal.history.SplitStrategy`, and builds its services on `FinancialHistoryStore`. Its correction and removal read `latestExpenseVersion` after `lockExisting` and append after `advanceRevision`; removal uses `tombstoneAt`. |
| P4.2a bounds migration | This task adds no migration. Its tests use amounts of at most `2147483647`, so they stay valid after P4.2's `payment_minor` domains. |
| Test fixtures | P4.1b keeps its committed-state helpers local to its E2E test; P4.2 extends `FinanceTestFixture` without conflicts. |
| Statement budgets | `append` adds one read before its inserts; `latestExpenseVersion` uses two reads. P4.2's capture tests count them. |
| P5 | P5.1b adds a Settlement subject to `FinancialChange` and its insert to the adapter; P5.3a adds the lifecycle subject together with its root state update. Neither adds a second journal writer. |

## Risks

| Risk | Mitigation |
| --- | --- |
| Two `SplitStrategy` enums after the P4.2 update | Agreed replacement at the P4.2 gate (its plan note allows it). |
| A caller appends without `advanceRevision` | `append` compares the version with the passed snapshot and with the stored root revision, so a fabricated snapshot is rejected; the unique `(group_id, revision)` key rejects a reused coordinate. |
| Large share counts | Chunked inserts; the 4097-share E2E test proves the chunking through captured statements, the 13108-share IT the volume. |

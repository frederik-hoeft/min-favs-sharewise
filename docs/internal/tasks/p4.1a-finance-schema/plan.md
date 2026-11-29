# P4.1a - Expense, allocation and journal schema: implementation plan

**Status:** Draft for review, together with the [P4.1a specification](specification.md). Checkboxes mark verified and human-approved work, not prepared patches. **Workflow:** [AI development workflow](../../../development/ai-development-workflow.md).

## Baseline and prerequisites

- [ ] P4.0 approved: the [Phase 4 foundation](../../integration/phase-4-foundation.md) and the [authoritative ERD](../../../assets/er-data-model.pdf) are accepted by the team.
- [ ] Specification and this plan reviewed and approved in the draft MR; Q1 (append-only history for the runtime role) decided.
- [ ] Task branch `task/p4.1a-finance-schema` updated from the current `main` before implementation starts and again before merge.
- [ ] Validation for every phase: `./mvnw clean verify` in the dev container against PostgreSQL 18 and a green GitLab pipeline, including `verify-backend-jooq-codegen`. A Maven success without PostgreSQL is not evidence for schema behavior.

The task has one migration, one generated-source update, schema tests and a small documentation update. It is delivered in three reviewable steps. Review fixes stay within the current phase.

```mermaid
flowchart LR
    A["A: Migration + schema E2E"] --> B["B: jOOQ generation"]
    B --> C["C: Docs + review + acceptance"]
```

## Phase A - Migration and schema tests

**Scope:** EXP-S01–S07, EXP-T01–T09, EXP-T11.

- [ ] Add one additive Finance migration `db/migration/finance/V<yyyyMMddHHmm>__finance_expenses_allocations_journal.sql`, versioned after the latest migration on `main` (currently `platform/V202611281010`). Re-check the version immediately before merging; Flyway `outOfOrder` stays disabled and historical migrations stay unchanged.
- [ ] In the migration, in this order:
  1. Create the enums `finance.split_strategy`, `finance.change_subject` and `finance.change_kind`. Revoke `USAGE` from `PUBLIC` and grant it to `sharewise_app`, as P3.1 does for `group_state`.
  2. Create `finance.expenses` with its PK, the named unique key, the FKs to `finance.groups` and `finance.actors`, and the named blank-name check.
  3. Create `finance.allocations` with its PK and both composite FKs.
  4. Create `finance.change_records` with its PK, the FKs and the `MATCH SIMPLE` expense FK, plus both named journal checks. Use exactly the specified SQL, including `new_state IS NOT NULL`.
  5. Run `REVOKE UPDATE, DELETE ON finance.expenses, finance.allocations, finance.change_records FROM sharewise_app` (EXP-S07, subject to Q1).

  Add short comments for the cross-row invariants that the schema deliberately leaves to P4.1b.
- [ ] Add `FinanceExpenseSchemaE2E` next to `FinanceSchemaE2E`, using `PostgresTestDatabase.createMigrated()` per test, independent connections and autocommit for negative cases:
  - **Catalog assertions (EXP-T01):** columns, keys, `MATCH SIMPLE`, named checks, enum values, enum ACLs via `aclexplode`, no cascades, no extra indexes.
  - **Upgrade path:** Flyway `target` set to the last version before the migration, seeded P3 roots/actors, `groups.users` and a `messaging.event_publication` row; then migrate and check that existing data is unchanged.
  - **Behavior:** positive history as `sharewise_app` (EXP-T02), same-group FK negatives (EXP-T03), uniqueness (EXP-T04), domains and boundaries (EXP-T05, EXP-T06), no-cascade deletes (EXP-T08), runtime-role privileges (EXP-T09), documented cross-row gaps (EXP-T11).
  - **Journal checks (EXP-T07):** a table-driven test over all 60 combinations. Each combination gets its own revision and, if `expense_key` is set, a pre-inserted matching expense version. Exactly 6 combinations are accepted. Every rejection is `23514` naming a violated constraint; single-violation combinations name that constraint. `group/update` with both payload columns NULL is rejected.
- [ ] Run `./mvnw clean verify` and `git diff --check`; export one patch for review.

**Suggested commit:** `P4.1a-A: Add Finance expense, allocation and journal schema`

**Phase A notes (2026-11-28):** Migration `finance/V202611281610__finance_expenses_allocations_journal.sql` and `FinanceExpenseSchemaE2E` (11 tests) added. Before delivery, the migration and every SQL statement and expected error code of the test were checked against a local PostgreSQL instance. An independent review against specification, foundation and ERD found no blockers; its fixes were applied (stricter upgrade test asserting the baseline version, exactly one executed migration and Flyway validation; immutable payer and copied shares in the history scenario; seeding as migration role; locale-independent formatting; complete P3 privilege assertions). `./mvnw clean verify` for `FinanceExpenseSchemaE2E` and `FinanceSchemaE2E` green in the dev container (16 tests).

**Gate A:** Green `./mvnw clean verify`; human review of the migration SQL (especially the two journal checks and the privilege revoke) and of the test matrix.

## Phase B - jOOQ generation

**Scope:** EXP-S08, EXP-T10.

- [ ] From `src/backend/sharewise` in the dev container, with the development database migrated, regenerate only the Finance execution:

```bash
./mvnw -Pjooq-codegen \
  -Djooq.codegen.jdbc.url=jdbc:postgresql://postgres:5432/sharewise \
  -Djooq.codegen.jdbc.user=sharewise_migrator \
  org.flywaydb:flyway-maven-plugin:migrate \
  org.jooq:jooq-codegen-maven:generate@finance
```

- [ ] Review the generated diff. It should contain only the new tables, records and enums, plus updated schema-level classes such as `Keys`, `Tables` and `Finance`. Do not hand-edit generated files.
- [ ] Run `./mvnw -Punit-tests clean verify` (compilation and `ApplicationModuleStructureTests`). The ordinary build must not need a database or the codegen profile.
- [ ] Push; the GitLab job `verify-backend-jooq-codegen` must report no difference between checked-in and regenerated sources.

**Suggested commit:** `P4.1a-B: Generate Finance expense and journal jOOQ metadata`

**Phase B notes (2026-11-28):** Finance metadata regenerated with the `finance` execution: new tables, records and enums; updated `Finance`, `Keys`, `Tables`, and the inverse paths in `Actors` and `Groups`. `./mvnw -Punit-tests clean verify` green (529 tests, including `ApplicationModuleStructureTests`). Phases A and B were pushed together so that `verify-backend-jooq-codegen` checks the migration and its generated sources at once.

**Gate B:** Generated sources match the migration (`verify-backend-jooq-codegen` green); module structure unchanged.

## Phase C - Documentation, review and acceptance

- [ ] Update steady-state documentation only for what is implemented:
  - [persistence architecture](../../../architecture/persistence.md): new Finance tables, append-only privileges for the runtime role next to the existing per-context exceptions, and the cross-row invariants owned by the write operation;
  - Phase 4 foundation status note: P4.1a schema implemented, P4.1b pending;
  - [backend testing guide](../../../development/tests.md) only if the new test introduces a reusable pattern.
- [ ] Independent agent review of the complete MR against the specification; resolve or justify findings and record the result here.

**Phase C review (2026-11-29):** An independent review of the complete MR, merged with the current `main` (P2.2e) and checked against the open branches P3.2b and P4.4ab, found no blockers in migration or generated sources. Resolved: the upgrade test now migrates exactly to the P4.1a version, so unrelated later migrations do not affect it, while `LAST_VERSION_BEFORE_P41A` remains a deliberate ordering alarm; `persistence.md` describes only the implemented schema and states that no application code writes these tables yet; wording of the journal checks, group states and the privilege paragraph corrected. Coordination: P3.2b adds `groups/V202611281100` and `platform/V202611281110`, which sort before this migration. Merge P3.2b first, then update this branch from `main`, set `LAST_VERSION_BEFORE_P41A` to the new predecessor and keep both sentences in the conflicting `persistence.md` verification paragraph; the foundation status line also needs merging with P4.4ab.
- [ ] Manual acceptance on a migrated local database (dev container): the three tables and enums exist; as `sharewise_app`, `INSERT` and `SELECT` work, while `UPDATE` and `DELETE` on the history tables are denied. Record the result here.
- [ ] Backlog: check P4.1a only after the final gate.
- [ ] Human merge authorization; update from `main` and re-check the migration version right before merging.

**Suggested commit:** `P4.1a-C: Document Finance expense schema and record acceptance`

**Gate C:** Docs reviewed, independent review without unresolved findings, manual acceptance recorded, pipeline green.

## Risks and notes

- **Migration ordering:** other Phase 3/4 tasks may add migrations in parallel. Re-check the timestamp before every merge from `main`; if it must change, reset local databases that applied the old version.
- **P5 compatibility:** P5 later adds `settlement_key`, an enum value and extended checks to `change_records`. Because the journal checks are positive disjunctions, an unknown new subject fails closed until P5 updates them in its own migration.
- **Append-only privileges:** if Q1 is rejected, drop the revoke step and EXP-T09's denial assertions; everything else is unaffected.
- **Generated sources:** the codegen job compares the whole `src/main/java` tree, so generate from a database migrated with exactly the branch's migrations.

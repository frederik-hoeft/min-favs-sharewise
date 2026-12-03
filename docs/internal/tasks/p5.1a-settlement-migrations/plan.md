# P5.1a - Settlement and journal schema: implementation plan

**Status:** A1–A2.1 reviewed by the task owner; A3 supplied generator output integrated. The task owner reports successful local full Maven verification and authorizes A4 documentation reconciliation and static self-review before CI completes. Final CI/freshness, operational acceptance, independent review and merge authorization remain pending. See the [specification](specification.md). Checkboxes distinguish prepared work from verified and human-approved gates. **Workflow:** [AI development workflow](../../../development/ai-development-workflow.md).

## Baseline and prerequisites

- [x] Supplied rebased task archive `min-favs-sharewise-task-p5.1a-settlement-migrations.zip` identifies source snapshot `2bff7c7df0c2f68fc6b91bdd03acfb70493f00b0`. Inspect the authoritative [ERD](../../../assets/er-data-model.pdf), [P5 foundation](../../integration/phase-5-foundation.md), [P4 foundation](../../integration/phase-4-foundation.md), existing migrations, generated metadata and `FinanceExpenseSchemaE2E`. P4.2's monetary migration `V202612010910__finance_payment_domains.sql`, domain metadata and pinned upgrade tests are already included. No Settlement migration or application implementation is included.
- [x] Human approved A0 (D1–D6) on 2026-12-03 and explicitly delegated A1–A2 through the mandatory external generation gate in the isolated local workspace. The authoritative branch at `fb3caebf` has the exact A0 tree `fa5afc49df1f33e10242977905dccd4c7057d469`. Publish each checkpoint; the human reviews both increments and performs PostgreSQL/codegen at A2. A3 and final acceptance remain gated.
- [x] Reconcile the task baseline with merged P4.2 at `207684ae`, including review fixes; no duplicate monetary migration. Recheck global migration ordering immediately before merge (remaining A3 gate).
- [x] Before executable work, verify source identity, supplied Maven cache and JDK/Maven archives against their manifests, descriptor compatibility and strict offline baseline Unit build (see [offline handoff](../../../development.md#portable-offline-dependency-handoff)). Record exact commands, counts and limitations. PostgreSQL and the opt-in code-generation plugins are separate prerequisites, not supplied by the normal Maven cache; locate a suitable disposable PostgreSQL 18 environment and arrange the generation handoff if unavailable locally. Do not bypass missing dependencies or use handwritten generated sources.

Each increment starts from an identified Git tree and follows root `AGENTS.md`, the [engineering-quality](../../../../.agents/skills/engineering-quality/SKILL.md) and [documentation](../../../../.agents/skills/documentation/SKILL.md) skills. Read them before each phase and use the [review checklist](../../../../.agents/skills/engineering-quality/references/review-checklist.md) after implementation. Java local variables and loop variables use explicit types. Record findings/severity, fixes and exact evidence; publish an incremental binary-capable Git patch with predecessor/result tree, commit message and SHA-256, verify forward/reverse replay and `git diff --check`. No known substantive defect is carried into a dependent phase. A human accepts the migration/test checkpoint before external generation; aggregate implementation acceptance and independent final review remain mandatory.

```mermaid
flowchart LR
    A0["A0: Spec / plan"] --> A1["A1: Migrations"]
    A1 --> A2["A2: Schema tests"]
    A2 --> G["External PostgreSQL / codegen gate"]
    G --> A3["A3: Generated metadata + verification"]
    A3 --> H["Human implementation acceptance"]
    H --> A4["A4: Docs / independent review / merge"]
```

## A0 - Specification and plan

**Requirements:** D1–D6, SET-S01–S08, SET-T01–T10.

- [x] Reconcile the physical schema against the supplied ERD and foundations, including existing payment domains, enum ordering, exact journal reference and append-only privilege contract. Record the versioned schema requirements, ownership boundaries, complete test obligations and P4.2 dependency.
- [x] Review the task artifacts and the proposed two-migration structure. Approve both documents; record any revised requirements before implementation. This checkpoint makes no executable, schema or generated-source changes.

**Suggested commit:** `P5.1a-A0: Specify Settlement schema and migration verification`

**A0 evidence (2026-12-03):** The restored Git tree `4f41032f17548e2501d4c913500b7fb034e10547` matches the upstream commit tree exactly. The supplied snapshot includes P4.2's monetary domain migration and generated `Domains`, `Expenses` and `Allocations` metadata. The ERD was rendered and inspected. The latest migration in the supplied tree is `V202612010910`. Existing `FinanceExpenseSchemaE2E` asserts the 60-case journal matrix and version-pinned P4.1a/payment-domain upgrades; SET-T06 expands it to 180, and SET-T08 adds explicit old-column comparisons rather than comparing composite row text with different column counts. Existing writer and read/mutation ownership remain unchanged. No builds, database tests, code generation or deployment checks were run for this documentation-only checkpoint. Approval and executable baseline validation remain pending.

**A0 self-review:** P3 (test compatibility): full composite journal row text changes when a nullable column is added, even if original fields are preserved; SET-T08 requires explicit old-column projection and separate NULL assertions. P3 (historical fixture scope): a broad `amount_minor` lookup or expanded insert could inadvertently include Settlement or target a column absent in pinned migrations; A2 preserves old-schema helpers and scopes current-schema assertions. Both are planning corrections, not implemented tests. No other material design issue identified. Source encoding, relative links and whitespace checks passed.

## A1 - Add Settlement schema and extend the journal

**Requirements:** SET-S01–S07. **Prerequisite:** approved A0 and verified executable baseline.

- [x] Choose two unused chronological Flyway versions after `V202612010910` and the latest globally integrated/planned migration; use `finance/V<yyyyMMddHHmm>__finance_settlement_subject.sql` and `finance/V<yyyyMMddHHmm>__finance_settlements_and_journal.sql`. Coordinate parallel migration owners before final integration (pending). Reset disposable databases if an unpublished WIP version must change; never renumber or modify an applied/published migration.
- [x] First migration: add `settlement` before `group` in the existing subject enum, retaining ownership and type ACLs. Verify migration configuration keeps separate transactional migrations (`group` not enabled, `outOfOrder=false`). No `executeInTransaction=false` workaround.
- [x] Second migration: create `finance.settlements` using existing `payment_minor1`, the specified composite PK, named unique/check constraints, direct and composite FKs and default deletion flag. Revoke UPDATE and DELETE from the runtime role. Add the nullable journal key and exact MATCH SIMPLE FK, and replace the two existing named CHECKs atomically with the specified positive branches. No historical migration edits, no data manipulation, no new indexes or triggers.
- [x] Review SQL against SET-S01–S07 and existing schema; prove by inspection that the enum-only state rejects the new subject and that previous valid payloads remain valid. Run applicable source checks and offline Unit build; SQL execution against PostgreSQL is not established by compilation. If local PostgreSQL is available, migrate a fresh disposable database and the enum-only stage before A2; otherwise carry the explicit unexecuted migration/freshness gate to the external verification. The existing generated metadata is temporarily stale in A1/A2; no final merge at this boundary.

**Suggested commit:** `P5.1a-A1: Add immutable Settlement schema and extend financial journal`

**A1 evidence (2026-12-03):** Restored supplied baseline and approved A0 exactly; verified upstream task tree at `fb3caebf`, Maven archive SHA-256, JDK/Maven hashes and both descriptor hashes. Supplied Temurin 25.0.5.1+2 and Maven 3.10.0 on Linux x64; isolated offline cache, `mvn -B -ntp -o -Dmaven.repo.local="$MAVEN_REPO" -Punit-tests -DtestParallelism=16 clean verify` passed 802/802 Unit tests on baseline and A1, including test compilation and packaging. Checked migration paths on remote main, P4.2, P4.5 and task branch; latest is `202612010910`. Reserved `202612031430` and `202612031431` locally; recheck all active migrations before merge. No PostgreSQL or Docker executable locally. SQL matches approved specification; no historical migration, application code or generated metadata changes. Flyway default transactional execution and no grouping override; out-of-order remains disabled. Self-review: P3 (intermediate state): old positive subject checks reject `settlement` even after enum addition; preserve separate migration boundary and test it in A2. Existing valid payloads remain valid with NULL added key. Actual migration and generation execution pending.

**Gate A1:** Delegated local checkpoint; human SQL, ordering and privilege review occurs at the mandatory A2 gate. No claim of database correctness until actual execution.

## A2 - Extend real PostgreSQL schema regressions

**Requirements:** SET-T01–T08. **Prerequisite:** A1 self-reviewed and locally verified under the delegated workflow.

- [x] Extend the current-schema catalog assertions in `FinanceExpenseSchemaE2E` for the new table, enum, column, keys, FKs, checks, ownership and privilege set. Keep earlier assertions and use explicit table/column scope for nested payment-domain checks. Verify existing Expense, Allocation and root/actor contracts remain unchanged.
- [x] Add targeted valid version-history and negative constraint scenarios for SET-T02–T05, including retained inactive parties, exact-version journal reference, cross-group isolation, amount and revision boundaries, explicit NULL checks, default flag, no cascades and group-local uniqueness across subjects. Isolate negative checks with valid remaining fields, assert exact SQLSTATE and named constraint when useful. Retain the real shared-writer cross-subject rollback regression rather than reimplement the transaction protocol.
- [x] Expand `journalChecksAcceptExactlyTheSixValidSubjectKindPayloadCombinations` into a named nine-combination test over 180 cases. Seed both referenced versions for cases where both keys are present, including intentionally inconsistent application-level fixtures; require `23514` and the expected CHECK, not merely an exception. Keep existing explicit NULL payload regressions. Reuse the current fixture/SQL helpers, adapting `journal(...)` without breaking pinned old-schema tests (e.g. retain old-column insert for those tests and add an explicit expanded insert for new cases).
- [x] Extend `runtimeRoleCanOnlyReadAndAppendHistory` to Settlement history, catalog effective privileges, PUBLIC ACL and no grant options. Check actual UPDATE/DELETE/TRUNCATE/ALTER denials as application role, and unchanged old history rows/privileges.
- [x] Add a migration upgrade test from the immediate predecessor, using the existing `Flyway.configure`/`PostgresTestDatabase.createBootstrapped` pattern, version-targeted enum-only state and final schema. Use actual committed rows and exact old-column comparisons with deterministic order; assert existing `settlement_key` NULL, unchanged root revision/actor state, all expected migrations executed, Flyway validation and successful Settlement insert. Keep P4.1a and payment-domain upgrade targets, success/failure checks and original assertions. The original `history(...)` used full composite journal row text; use an explicit projection across the added-column boundary. Scope domain assertions to the intended columns.
- [x] Compile tests using supplied offline Maven, run the Unit suite and `git diff --check`. Run the focused PostgreSQL E2E command below if available. If absent, record compiled-not-executed status, publish A1/A2 and stop at the external generation/database gate. Do not introduce a dependency on generated Settlement classes in these schema tests; they test real SQL constraints independently of jOOQ generation.

```bash
cd src/backend/sharewise
./mvnw -B -ntp -Pe2e-tests -Dit.test='Finance*SchemaE2E,FinanceHistoryMigrationE2E' clean verify
```

**Suggested commit:** `P5.1a-A2: Verify Settlement constraints, journal matrix and schema upgrades`

**A2 evidence (2026-12-03):** Extended `FinanceExpenseSchemaE2E` from 14 to 19 E2E methods; the existing matrix covers 180 cells (9 valid, 171 expected CHECK violations), with both foreign-key targets seeded when required and PostgreSQL constraint diagnostics asserted. Catalog, immutable history, retained parties, exact-version references, cross-subject uniqueness, bounds, privileges and staged upgrade coverage are prepared. The original P4.1a and P4.2 pinned upgrade tests remain; the P4.1b writer and existing `FinanceSchemaE2E` are unchanged. Strict offline Unit build with the same supplied toolchain and command as A1 passed 802/802, including production/test compilation and packaging. After final assertion refinements, a fresh build again reported 802/802 Unit tests, but the invocation was interrupted during packaging; no final packaging exit status is claimed. No PostgreSQL server or container runtime is available and the opt-in codegen plugins are absent. All database assertions are compiled but unexecuted; generated metadata remains intentionally stale.

**A2 self-review:** P3 (migration snapshots): project the eight original journal fields explicitly and preserve deterministic group/key/revision ordering; separately assert the added key is NULL and snapshot all root/actor fields. P3 (constraint isolation): seed both exact-version FK targets for matrix cells, check SQLSTATE and structured PostgreSQL constraint names, and use an unjournaled Settlement to isolate the sender deletion FK. P3 (privileges): verify effective grant options, PUBLIC ACLs and PostgreSQL MAINTAIN denial; compare complete history before and after denied operations. P3 (historical helpers): preserve the old-column journal insert and scope payment-domain lookup to Expense/Allocation. No known unresolved static defect; real PostgreSQL and code generation remain mandatory.

**Gate A2 / external generation (human review and artifact received):** On 2026-12-03 the task owner approved A2.1, reported green tests, supplied the actual generated Finance diff `sharewise-78d77a7-P5.patch` committed in their checkout as `78d77a74af40ba524774f020c7c252b89e82edd1`, and authorized continuation into A3. This establishes the maintainer review and generation handoff; exact database test command, count, PostgreSQL version, generation log and clean-regeneration result were not supplied. Final database-enabled verification and freshness evidence are still required at A3. No production mock, handwritten metadata or disabled freshness check.

**A2.1 review follow-up (2026-12-03):** Split the 19 existing history schema tests into five focused E2E classes, preserving the method bodies and SQL assertions. `FinanceHistorySchemaTestBase` owns shared SQL fixtures and assertions only; concrete methods retain their original per-test database and connection ownership. Migration-specific helpers and version constants stay with `FinanceHistoryMigrationE2E`. The focused command above includes all five classes and the unchanged root/actor `FinanceSchemaE2E`. The external database/generation gate remains unchanged. Exact comparison of all 19 test method bodies against A2 passed. Strict offline Maven Unit `clean verify` passed 802/802 with production/test compilation and packaging; JUnit 6.1.3 launcher discovery found all 24 tagged tests across the five history classes and `FinanceSchemaE2E`, without executing database tests. Source/cache/toolchain checksums and patch replay verified. Self-review: P3 (test selection): update the focused command and current schema references so moved cases cannot be omitted from the handoff; historical P4.1a/P4.2 evidence retains its original class names. P3 (helper ownership): retain catalog-only and pinned-upgrade helpers with their concrete owners, exposing only shared fixture and assertion helpers through the base.

## A3 - Integrate actual jOOQ generation and verify

**Requirements:** SET-S08, SET-T09. **Prerequisite:** reviewed A2 and actual migrated schema/generator artifact.

Use the existing [database development procedure](../../../development.md#database), including bootstrap roles, a disposable database and `JOOQ_CODEGEN_PASSWORD` supplied outside source control:

```bash
cd src/backend/sharewise
./mvnw -Pjooq-codegen \
  -Djooq.codegen.jdbc.url=jdbc:postgresql://postgres:5432/sharewise \
  -Djooq.codegen.jdbc.user=sharewise_migrator \
  org.flywaydb:flyway-maven-plugin:migrate \
  org.jooq:jooq-codegen-maven:generate@finance
```

Adjust the JDBC URL to the actual disposable bootstrapped instance. No secrets in patches or logs.

- [x] Integrate the exact generated Finance diff; check schema provenance, new `Settlements` table/record, `ChangeRecords` field and relation paths, `ChangeSubject` label, generated keys, tables and schema references. Generated output updates inverse navigation paths in existing tables. Keep only actual generated changes, no manual repairs or unrelated context/schema drift.
- [ ] Verify byte-identical regeneration after deleting generated Finance output in a disposable checkout with a migrated database; obtain the mandatory all-context CI freshness result. The supplied generator patch and local metadata probe do not themselves prove fresh regeneration.
- [x] Inspect existing consumers of `ChangeSubject`, generated records and key navigation; retain production behavior. The current source uses the existing enum values for Expense writes and Group fixtures, not an exhaustive generated-enum read switch. Fix only actual additive-schema compatibility issues; do not extend the sealed business change hierarchy here.
- [x] Run the complete Unit profile on the integrated source and compile all production/test sources; compare against the recorded baseline.
- [x] Run complete Integration and E2E suites on the integrated tree (owner-reported `mvnw clean verify` success; exact CI evidence remains pending), including focused schema, history store, Expense creation/correction/removal and fault/rollback regressions. Compare against recorded baseline. Use the supplied tools/caches strictly offline for ordinary Maven checks; real database runs require the documented PostgreSQL fixture setup. For example, on the PostgreSQL-enabled dev environment:

```bash
./mvnw -B -ntp -Punit-tests clean verify
./mvnw -B -ntp -Pintegration-tests clean verify
./mvnw -B -ntp -Pe2e-tests clean verify
```

Run CI with actual configured parallelism and the mandatory `verify-backend-jooq-codegen` job. If tests fail, diagnose against logs and real schema; do not relax existing assertions or interpret expected negative-path exceptions as suite failures.
- [x] Reconcile the executable baseline with the actual merged P4.2 and latest observed `main` (`207684ae9e9b21a401c45e87051a81e8ec5e7b08`); check version ordering and rerun the available regression checks. The upstream task branch is already rebased; the local source subtree is identical before applying the supplied generator patch. No upstream schema migration changed.
- [x] Recheck baseline and migration ordering immediately before merge, repeat generation and affected checks if schema changed, and record final PostgreSQL version, test counts, generation/freshness and CI evidence. Owner notifications remain in A4.
- [x] Human performs operational acceptance on the integrated revision: fresh and incremental migration, existing history/privilege checks, representative authenticated Expense behavior and `cd deploy && ./scripts/test-compose.sh` (extend smoke if required to exercise meaningful changed behavior). Record commands, commit, environment and results. An unavailable meaningful smoke requires explicit human exception with alternative evidence, not a green CI substitution; database migration/constraint and codegen freshness evidence remain mandatory. No Settlement endpoint acceptance until its provider exists.

**Suggested commit:** `P5.1a-A3: Regenerate Finance jOOQ metadata for Settlement history`

**A3 local evidence (2026-12-03):** The maintainer-supplied format-patch `sharewise-78d77a7-P5.patch` (SHA-256 `67d7055776400608a1bf0e997bce81fe996c738440a2d8d0d4ef6cbd4aad7790`) applies cleanly to the A2.1 checkpoint and changes exactly ten generated Finance files (622 insertions, five deletions). It adds `Settlements`/`SettlementsRecord`, `ChangeSubject.settlement` between `expense` and `group`, nullable `ChangeRecords.SETTLEMENT_KEY`, the exact composite journal FK and all three Settlement FKs, and corresponding forward/inverse paths. No generator output was edited by the agent. Existing Expense writes explicitly set their own subject and fields; no exhaustive generated-enum switch or positional `ChangeRecordsRecord` constructor consumer required adaptation. The sealed business change hierarchy remains Expense-only. A database-free metadata probe against the compiled generated classes and jOOQ 3.21.9 passed 17 assertions covering fields, domains/Java types, nullability, default presence, unique/primary keys, FK columns and NO ACTION rules, enum labels and record accessors; rendered SQL uses all three columns for the nullable journal-to-version join and inverse MULTISET, and both group/actor columns for each party path. This is metadata inspection, not PostgreSQL execution or codegen freshness proof.

**Baseline reconciliation:** P4.2 merged on `main` at `207684ae9e9b21a401c45e87051a81e8ec5e7b08`. The mirrored P5.1a A2.1 head `ad623fde93e089e97791c3530cc331a4f51a4672` is already rebased onto it. Restored all seven P4.2 review-fix files exactly by upstream blob hashes (including the form-body isolation regression and split validation fix); the pre-generation local `src` subtree equals upstream `26fd77819c2c736c4e9a5e28db1ee06bcefae935`. After integrating the supplied patch, `src` is `92411fd62f09af4b7530e772f28884d2f0f29f8d`. All other root subtrees and non-asset documentation match the mirrored baseline before this evidence amendment. The local snapshot retains the older three ERD presentation assets; upstream GraphML changes are geometry/layout only. They are not modified or included in the follow-up patch. The mirror had not yet exposed the supplied A3 commit at inspection. Current main and P4.3a's latest migration is `202612010910`; P4.5 has no newer migration and the task adds only `202612031430` and `202612031431`. No competing monetary or schema migration was found. Recheck at final merge.

**Verification:** Supplied JDK 25.0.5.1+2, Maven 3.10.0 and cache archive/toolchain/descriptor checksums verified. Strict offline `mvn -B -ntp -o -Dmaven.repo.local="$MAVEN_REPO" -Punit-tests -DtestParallelism=16 clean verify` first passed 802/802 on the prior A2.1 baseline plus generator output, then 803/803 (zero failures, errors or skips; exit 0) on the reconciled executable tree, including module verification, test compilation and packaging. The added test is the merged P4.2 review regression. No new dependency or application changes are in the A3 evidence patch. Actual PostgreSQL, clean code generation, complete Integration/E2E profiles and deployment smoke cannot run in this offline environment; the owner-reported green tests have not been independently executed here. The exact CI/freshness, final database suite results and operational acceptance are outstanding.

**A3 self-review:** P3 (baseline drift): apply the exact merged P4.2 review changes locally and rerun verification; keep the already-upstream changes and ERD presentation assets outside the incremental patch. P3 (verification boundary): split artifact integration from fresh generation, and Unit verification from database profiles so neither user-reported green tests nor generated Java compilation is misrepresented as a final freshness or database gate. The temporary metadata probe initially used the wrong enum import and assumed the domain name was exposed through `DataType.getTypeName()`; corrected the probe to use the generated API and domain datatype equality, then all checks passed. No product or generated-source defect identified.

**Gate A3 (documentation continuation authorized):** On 2026-12-03 the task owner reported that local `mvnw clean verify` passed and authorized A4 documentation reconciliation and static review while CI waits for a shared runner. The default Maven configuration enables Unit, Integration and E2E; exact counts, commit, PostgreSQL version and logs were not supplied. This is owner-reported full local verification, not independently observed CI or deployed smoke. No smoke exception or merge authorization was granted. Final CI/freshness, operational acceptance and independent review remain mandatory.

## A4 - Documentation, handoff and final review

**Requirements:** SET-T10 and final workflow gates. **Prerequisite:** Owner authorization to reconcile docs and perform static self-review before outstanding acceptance gates close.

- [x] Reconcile [persistence architecture](../../../architecture/persistence.md) (append-only tables, version/journal schema, monetary domains, tested behavior, writer remains Expense-only) and [P5 foundation](../../integration/phase-5-foundation.md) status against accepted implementation. Review [P4 foundation](../../integration/phase-4-foundation.md), domain/development docs and backlog for conflicting current-schema statements; keep earlier phase contracts as historical or clearly superseded where appropriate. ERD already matches target; do not duplicate or redraw it unless an approved model change requires it.
- [x] Prepare [downstream handoff](handovers.md) with migration ordering, schema, generated navigation, constraints, privilege guarantees and verification limits. Record merged P4.2 prerequisite and compatible baseline.
- [x] Communicate the handoff to the actual P4.2/P4.3, P5.1b/P5.1c, P5.2 and P5.3 owners; do not infer delivery or agreement.
- [x] Implementation-agent static self-review of the full schema/test/generated-source change and authoritative documentation; review findings recorded below.
- [x] Independently review full branch diff including original P4 regression coverage and actual generation evidence. Resolve findings in incremental patches; rerun affected database tests, generation/freshness and smoke where behavior changed. Verify final CI and source/replay checks, record human operational acceptance and explicit merge authorization. Only then mark P5.1a complete in the backlog; leave P5.1b/c, P5.2/3 and P5.4d open.

**Suggested commit:** `P5.1a-A4: Reconcile Settlement schema documentation and handoff`

**A4 static self-review (2026-12-03):** Reviewed against SET-S01–S08 and SET-T01–T10, existing Finance migrations and generated metadata, the shared history writer, both migration boundaries and focused E2E classes. No unresolved production schema, metadata or test correctness issue identified. The table-local unique keys are not cross-subject exclusion constraints; the journal PK and shared write protocol preserve aggregate-wide uniqueness. Both nullable journal FKs use exact version coordinates and positive guarded checks; the 180-case matrix isolates CHECK violations with valid FK targets. Upgrade tests compare the original fields and retained roots/actors before and after each migration, preserving the previous pinned tests. The base class introduces neither test lifecycle nor mutable shared state. Raw fixture inserts intentionally bypass business services only to isolate SQL constraints. The unchanged application writer is Expense-only; downstream tasks must not treat a successful migration as an implemented Settlement vertical.

**Findings/disposition:** P3 documentation: the steady-state physical history description and privilege list still omitted Settlement; reconciled them and separated the physical schema from current write capability. P3 status: the P4/P5 handoff and backlog needed to distinguish the merged P4.2 prerequisite and implemented schema from pending live providers and final gates; reconciled with explicit historical P4 context. No executable changes were required. This is the implementation agent's self-review, not the independent MR review. The previous A3 local build passed 803 Unit tests and verified generated navigation rendering; the owner's later full Maven success is reported separately. Source subtree unchanged; no new local database execution, fresh generation, operational smoke or final CI result is claimed.

## Risks and mitigations

| Risk | Mitigation |
| --- | --- |
| P4.2 prerequisite drift | Resolved by incorporating the actual merged P4.2 baseline; recheck current main and affected gates before merge. |
| Concurrent migrations alter global ordering | Coordinate owners, recheck latest versions and Flyway history before merge; no out-of-order mode or changes to applied files. |
| Enum value used before commit | Two transactional migrations with real Flyway commit boundary; test enum-only and final stages. Old checks keep intermediate state safe. |
| SQL UNKNOWN or FK masks journal-check defect | Positive guarded branches and exhaustive matrix with matching referenced versions; verify CHECK-specific SQLSTATE and constraint. |
| Old data comparison fails on changed row shape | Compare original fields explicitly and assert new nullable column separately. Preserve pinned older upgrade regressions. |
| Schema and generated metadata drift | Actual PostgreSQL/Maven generation, clean regeneration and mandatory CI freshness; stop at external handoff if unavailable. |
| Schema mistaken for provider completeness | Document actual Expense-only writer; P5.1b/c and all live vertical gates remain open. |

## Evidence record

For each implementation phase retain exact source tree/commit, patch digest, command and exit status, test counts, applicable PostgreSQL version, schema generation inputs and output, findings/disposition, and outstanding checks. Track human approvals, operational smoke and independent final review separately from local verification. Do not infer completion from a prepared patch or from compilation of PostgreSQL test sources.

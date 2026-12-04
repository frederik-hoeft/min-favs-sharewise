# P5.1b/c - Implementation plan

**Status:** Maintainer-approved; Phases A-F agent-verified with database and deployed execution deferred to Gate G. Maintainer approved the G2 review refinements and authorized Phase H while CI is pending; aggregate implementation acceptance remains open. Follows the [specification](specification.md) and [AI development workflow](../../../development/ai-development-workflow.md). Both tasks share one branch and one release boundary, with independently reviewable checkpoints.

## Baseline and authorization

The supplied `min-favs-sharewise-main-1204-post-p4.3a.zip` represents upstream revision `8659c6ce2833105abaff47789bc7e206d2becfe1` (ZIP comment). The reconstructed local baseline is `6bd5fbbea328912ce5612d664d2be08e6a926f52`, tree `4a5bdda11d57c0ed650bc72fe3bf246d8fe2df8c`, on `main`; task branch `task/p5.1bc-settlement-operations`. The local Git history is not upstream history. Preserve `main` and verify tree identity when integrating or recovering.

The maintainer approved the specification, plan, proposed decisions and PostgreSQL verification deferral, and explicitly authorized autonomous execution with downloadable incremental patches before upstream application. Record this local-publication exception for Phases A-F only; aggregate acceptance, documentation reconciliation, independent review and merge retain their human gates. The maintainer additionally requires deployed Settlement smoke coverage through the actual frontend HTTP client, edge and database, and a concise finding/fix report and commit message with each checkpoint.

- [x] Establish supplied baseline with P5.1a and P4.3a present; read `AGENTS.md`, applicable skills, integration contracts and existing provider paths.
- [x] Verify both selective cache archives, all three supplied toolchain archives and all four dependency descriptors against supplied hashes; use isolated tooling/cache copies.
- [x] Record available baseline validation (below).
- [x] Human approves specification D1-D6, requirements and test design, especially shared mutation/failure boundaries and D3 rejection precedence.
- [x] Human approves this plan, autonomous scope and gates, and authorizes continued local execution from committed and published patches before upstream application (isolated workspace exception).
- [ ] Coordinate with P4.5 on common failure/mapping ownership and direct use of P2.5 capabilities; P5.2 on shared effective selection; P5.4 on exact DTO/error fixtures. No dependency on an unimplemented admission facade, balance provider or lifecycle command. If coordination reveals a shared contract change, stop for review before affected work.

### Baseline evidence and environment

The onboarding run used supplied Java/javac 25.0.5.1+2, Maven 3.10.0, Node 24.23.0 and npm 11.21.3 on Linux x86-64, with no system SDK/cache substitution. Offline Maven `-B -ntp -o -Dmaven.repo.local=$MAVEN_REPO -Punit-tests -DtestParallelism=16 verify` passed (861 tests, packaging and Modulith verification); the earlier clean invocation was interrupted by the execution timeout and verification was rerun. Offline `npm ci --offline --include=optional --no-audit --no-fund` succeeded (448 packages). Frontend sources are unchanged from the earlier baseline; the frontend test rerun on this snapshot was interrupted, not a passing fresh suite. No PostgreSQL or container runtime was available. Real Integration/E2E, jOOQ freshness, deployed smoke, browser acceptance and upstream CI are outstanding. Package resolution is explicitly offline; OS-level network isolation has not independently been enforced.

Use the existing workspace activation script (`tooling/activate.sh`, outside the source tree). If the environment resets, reconstruct from the source ZIP and exact published patches, verify the recorded trees and dependency manifests, and rerun affected baseline checks. Do not recover from summaries or silently overlay a different snapshot.

## Execution and checkpoint protocol

```mermaid
flowchart TD
    P[Human specification and plan approval] --> A[A: Shared monetary workflow]
    A --> B[B: Settlement history persistence]
    B --> C[C: Settlement mutation operations and API]
    C --> D[D: Settlement effective-state reads]
    D --> E[E: Shared journal and history]
    E --> F[F: Integrated provider verification]
    F --> G[Human aggregate implementation acceptance]
    G --> H[H: Authoritative documentation reconciliation]
    F -. Maintainer-authorized early reconciliation .-> H
    H --> I[Independent review and human final merge gate]
    G --> I
```

The phases are ordered for a coherent buildable branch. Phases C/D are local implementation checkpoints, not releasable providers: the general journal intentionally remains fail-closed until E. Do not deploy or merge intermediate writes. Autonomous execution, once approved, delegates routine phase closure, not decisions about material scope, behavior, persistence contracts or acceptance. The human may intervene at any checkpoint. At the start of every phase reread the complete [engineering-quality skill](../../../../.agents/skills/engineering-quality/SKILL.md) and applicable instructions; use the [documentation skill](../../../../.agents/skills/documentation/SKILL.md) for documentation. Use explicit Java local types; keep generated sources, tools, caches and unrelated changes out of patches.

Each phase includes its tests, focused available verification, full phase and affected-call-path self-review against the [review checklist](../../../../.agents/skills/engineering-quality/references/review-checklist.md), correction and revalidation. Update this plan with exact commands/results, findings (severity, title, disposition and regression evidence), decisions, limitations and outstanding gates. No known substantive defect or unsatisfied dependency may be carried into dependent work. Distinguish locally agent-verified checkpoints from human acceptance and unexecuted tests. For each phase commit one coherent increment and publish a binary-capable incremental patch with intended commit message, predecessor/resulting Git tree IDs and SHA-256 digest; verify replay in a disposable index/checkout. Maintain an ordered manifest and publish the patch and phase report before continuing, within the active execution turn where supported. No work continues in the background. See the [patch exchange and recovery guide](../../../development/chatgpt-development-workflow.md#autonomous-patch-exchange-and-recovery).

### Verification strategy

From `src/backend/sharewise`, run targeted tests using supplied Maven, `-B -ntp -o "-Dmaven.repo.local=$MAVEN_REPO"`, `-Punit-tests -Dtest=... test` as appropriate, plus `-Punit-tests -DtestParallelism=16 verify` at each substantial checkpoint (clean verification at aggregate acceptance). Compile database-backed tests even when their execution is unavailable. Use source encoding, executable-mode and `git diff --check` checks. Exercise configured parallelism and isolate shared fixtures. Run focused PostgreSQL Integration/E2E when a suitable database becomes available (`-Pintegration-tests -Dit.test=... verify` / `-Pe2e-tests -Dit.test=... verify`); record exact missing service if not available. For frontend contract regressions use offline npm restore, lint, application/test typechecks, Vitest and production/static-export checks as relevant; no frontend implementation anticipated.

Real database verification may be deferred to the explicit aggregate gate because the schema and generated metadata are already supplied and no phase requires a new external artifact. The maintainer approved this scheduling decision and will run the full Maven suite at Gate G; this is not a waiver. If migration, code generation or a missing prerequisite becomes necessary, stop before dependent work, publish the reviewed prerequisite increment and obtain the maintainer's generated artifact/approval in a distinct checkpoint. Never hand-edit generated files, relax checks or alter dependencies to make offline work pass.

## Phase A - Consolidate the monetary mutation workflow (P5.1b)

**Covers:** D1-D4; ST-I01-I04, I07; Expense regressions from ST-T01/04/07/11/12.

- [x] Extract the common operation-scoped monetary workflow from `ExpenseMutationProtocol`; retain direct member authorization, validation order, transaction/root lock/readiness, pending change, allocation and committed acknowledgment. Keep lifecycle, authority, actor selection and change-specific invariants in subject decisions. Migrate all three Expense operations; remove obsolete duplicate paths.
- [x] Introduce the shared typed monetary failure composition and reuse the existing Finance HTTP mapping without changing Expense statuses, field errors or precedence. Preserve payer assertion. No forwarding admission component or synchronous authority call.
- [x] Use narrow actor state projections; reuse locked caller facts and investigate combined creation lookup. Preserve participant rejection precedence and retained-participant semantics; do not broaden actor-store contracts for events.
- [x] Extend/regress Unit orchestration and HTTP tests, and add/adjust real PostgreSQL actor-query and rejection-order statement captures. Verify no pre-admission persistence or unexpected transaction nesting; preserve rollback/uncertain completion. Record measured or deferred SQL evidence.

**Suggested commit:** `P5.1b-A: Consolidate monetary mutation orchestration`

## Phase B - Extend immutable history persistence (P5.1b)

**Covers:** D4, ST-I02-I04; ST-T05/07/11.

- [x] Add validated Settlement version and typed change; extend sealed dispatch and `FinancialHistoryStore.latestSettlementVersion`, returning complete latest version including tombstone under the existing caller-owned segment contract.
- [x] Extend the existing jOOQ history adapter for full Settlement row plus exact journal reference. Generalize independent key lifecycle/root-coordinate guard, projecting latest revision and deletion together where justified. Preserve exception translation, no second allocator/writer, and old Expense append behavior.
- [x] Update recording test stores and typed change/guard tests. Add real PostgreSQL tests for insert/read, cross-group FKs, independent lifecycle guard, occupied revision across subjects, invalid coordinates, partial insert rollback and complete tombstones; capture actual statements. Preserve schema/privilege and version-pinned migration tests.

**Suggested commit:** `P5.1b-B: Extend shared history persistence for Settlements`

## Phase C - Settlement mutations and HTTP contract (P5.1b)

**Covers:** ST-W01-W03, D1-D4, ST-I01-I04; ST-T01-T07, T11-T12 at mutation boundary.

- [x] Implement operation DTOs, reuse validation/amount/revision codecs and subject-specific create/correct/remove decisions on the shared workflow. Open/closed permitted; archived rejects. Both active parties can author; inactive counterparty permitted; no party reassignment, key resurrection or balance check. Use D3 failure precedence and narrow locked actor facts.
- [x] Implement POST/PUT/DELETE through existing dispatcher, acknowledgment, shared challenges and typed problem mappings; preserve no-store, exact wire inputs/outputs and P5.4 fixtures. No actor reconciliation or authoritative remote lookup.
- [x] Test malformed inputs, overlaps of expected failures, no unauthorized access, recipient authority, stale/latest entity revision, immutable history, no effects on rejection and commit failure behavior. Add committed provider HTTP and statement capture cases; run Expense regressions.
- [x] Record explicit intermediate restriction: Settlement write endpoints are not releasable until E completes the general journal.

**Suggested commit:** `P5.1b-C: Implement Settlement mutation operations and routes`

## Phase D - Settlement list and detail (P5.1c)

**Covers:** ST-R01-R02, D5, ST-I05-I06; ST-T01/02/08/10/11/12.

- [x] Generalize `EffectiveVersions` using typed shared relational selection, retain Expense entry point and expose Settlement entry point for P5.2. Verify selection before tombstone filtering and group/bound correlation; no generic repository or schema change.
- [x] Add immutable Settlement read projections and extend `FinancialReadStore`/adapter using `SnapshotQuery`, exact `ChangeProvenance` and `ActorSets`. One SQL statement per invocation, current actor status, correct historical lifecycle, sorted list and deduplicated actors.
- [x] Reuse `FinancialReadProtocol`, typed Settlement not-found, bound decoder and response mapping for list/detail GET routes. Keep admission independent of caller actor. No second read protocol.
- [x] Test every historical bound, deletion absence, wrong-group isolation, current actors/author, zero and future bounds, no local actor requirement, exact provenance, one-statement behavior and existing Expense selection. Coordinate selection handoff with P5.2.

**Suggested commit:** `P5.1c-D: Project effective Settlements`

## Phase E - Extend the shared journal (P5.1c)

**Covers:** ST-R03-R04, D6, ST-I05-I07; ST-T01/08/09/11/12.

- [x] Extend sealed journal model, shared query, exact Settlement version join and exhaustive subject mapping, including deletion payloads. Replace explicit unsupported-Settlement failure while retaining fail-closed handling of inconsistent data and complete group prefix.
- [x] Extend existing store/operation with DB-side Settlement subject/key restriction and specialized history GET. Use same snapshot, envelope, mapping and not-found semantics; preserve Expense history and group lifecycle variants.
- [x] Test mixed full and restricted prefixes including coincident logical IDs across subjects/groups, before creation, at/after deletion, exact old payloads, gaps/corruption and one-statement counts. Verify P5.4 wire conformance. All six new routes and the extended journal are now present; release still awaits acceptance.

**Suggested commit:** `P5.1c-E: Extend financial journal with Settlement history`

## Phase F - Integrated provider verification

**Covers:** ST-I01-I07, ST-T01-T12; complete branch against specification.

- [x] Drive the mixed-subject committed scenario through real provider operations/HTTP, exact acknowledgment and fresh reads after each write, and check historical reads independently of prior acknowledgment. Verify no protected access on denial and compatibility with existing frontend client/codec fixtures.
- [x] Extend the deployed Compose smoke (`deploy/scripts/test-compose.sh`, existing `frontend-e2e` Node runner and HTTPS transport) with real frontend Finance client requests through the edge and Settlement APIs backed by PostgreSQL: create, recipient correction, stale revision denial, effective and historical reads, mixed journal, removal and authorization challenge/replay. Reuse shared fixtures and split cohesive frontend/test fixtures as necessary rather than growing monolithic files. Do not require unavailable balance/lifecycle endpoints or bypass the actual client. Execute when Compose is available; otherwise compile/type-check the runner and defer execution to Gate G.
- [x] Complete deterministic PostgreSQL concurrency tests: competing entity versions, correction/removal, unrelated keys, mixed Expense/Settlement writes, post-lock actor state freshness and consistent read snapshot while a writer commits. Exercise failure injection after allocation/version/journal and uncertain completion without automatic replay. Assert head, rows and author/reference integrity from independent transactions.
- [x] Add statement-capture assertions for Expense and Settlement create/correct/remove and relevant rejections, and one-statement reads. Source-derived targets for representative small allocations: Expense 7/8/8 (an additional query for newly required participants, and bounded insert batches for larger splits), Settlement 6/7/7. Actual counts, representative large-data measurements and query plans remain to be verified at G; preserve correctness-critical boundaries.
- [x] Run strongest available full offline verification and review entire branch against the approved design; compile unexecuted IT/E2E tests, record all blocked checks precisely. Review API fixtures, module boundaries, schema/grants and accidental changes. Publish incremental checkpoint and aggregate patch/manifest.

**Suggested commit:** `P5.1bc-F: Verify integrated Settlement provider invariants`

## Gate G - Aggregate implementation acceptance (mandatory human stop)

- [ ] Apply reviewed checkpoints in order on authoritative task branch; verify tree IDs and actual integrated revision. Resolve conflicts with P4.5/P5.2 and review any material changes before proceeding.
- [ ] Human reviews aggregate diff and runs full backend Unit, PostgreSQL Integration/E2E (`./mvnw -B -ntp -DtestParallelism=16 clean verify` or documented equivalent), mandatory jOOQ freshness and green CI, including frontend contract/regression checks. Run measured statement capture, including representative large-data reads and query plans for the shared selection, and record actual results and deviations from targets. Return evidence for unavailable local tests and any findings; do not claim a simulated test proves PostgreSQL behavior.
- [ ] Human runs representative production-style Compose smoke (`cd deploy && ./scripts/test-compose.sh`) with real Finance ingress, plus manual multi-account provider workflow: active party create, recipient correct, stale/outsider denial, inactive counterparty, removal, exact current/historical list/detail and mixed journal. Use committed provider HTTP workflow when the full workspace depends on not-yet-landed balances/lifecycle; record what is and is not exercised. Seed lifecycle cases in disposable PostgreSQL tests; do not invent lifecycle routes. Coordinate P4.5/P5.4d for broader browser/deployed acceptance, which remains outstanding until their prerequisites land. If meaningful deployment smoke is unavailable, obtain explicit human-approved documented exception with alternative evidence and deferred verification per workflow, never infer a pass.
- [ ] Address findings via focused follow-up increments and rerun relevant checks. Maintainer review authorizes renaming the unified writer to `FinancialLedgerStore` and replacing the broad `FinancialReadStore` with distinct Expense, Settlement, actor and journal reader ports and adapters; preserve the single-statement contract and shared relational primitives. Record human acceptance of implementation behavior before final acceptance. The maintainer explicitly authorizes documentation reconciliation while the CI rerun is pending; this does not close Gate G or waive outstanding evidence. Stop for unresolved substantive issues.

## Phase H - Authoritative documentation reconciliation

- [x] With explicit maintainer authorization to proceed while Gate G remains open, reread documentation skill and reconcile actual implemented contracts in affected architecture/persistence, Finance domain/stack/API documentation and integration handoff status. Correct outdated P5 provenance sentence assigning Expense DTO migration to P5.1c, and distinguish implemented scoped admission from remaining P4.5 live integration. Reconcile P5.2/P5.3 handoffs without marking those tasks complete. Do not duplicate task-specific implementation details or claim unverified deployment behavior.
- [x] Verify relative links, source encoding, diff and documentation consistency. Publish reviewed documentation checkpoint; reconcile again if subsequent behavior changes.

**Suggested commit:** `P5.1bc-H: Reconcile Settlement provider documentation`

## Gate I - Independent review and final merge authorization (mandatory human stop)

- [ ] Obtain independent review on the same integrated revision, resolve or explicitly justify findings with incremental patches, repeat affected tests and manual/smoke checks if behavior changes. Human reviews entire task and evidence, including documented exceptions if any.
- [ ] Once all required checks and human acceptance are recorded, mark only P5.1b/c complete in the backlog as a final pre-merge commit. Publish final patch/manifest. Human authorizes merge into authoritative repository; only then update the local approved baseline. No autonomous merge or backlog completion. Full P5 MVP acceptance remains distinct (P5.2/P5.3/P5.4d).

## Checkpoint records

Each completed phase appends a record with status (agent-verified vs human-accepted), predecessor/result tree, commit/patch and digest (in the published manifest), covered requirements, commands and outcomes, self-review findings/dispositions, decisions and outstanding verification. This avoids treating checkboxes as evidence of tests not run.

| Checkpoint | Status | Evidence / outstanding |
| --- | --- | --- |
| Planning | Draft, agent-reviewed | Onboarding evidence above. Static review found that P4.2 distinguishes structural HTTP decoding from semantic command validation; D3 and ST-T02 explicitly retain that distinction. Backlog dependency rows distinguish P2.5 admission from P4.5 live acceptance. Local links/anchors, Markdown whitespace, encoding, script modes and staged diff checked; replay verified before publication. No executable changes or new application test claims. Maintainer approval and local-publication exception recorded above; Phase F deployed-client smoke scope added. |
| A | Agent-verified | Shared monetary protocol, sealed `MonetaryFailure`, committed coordinate and subject-owned author invariant; Expense rules retain precedence. Review findings: separate caller/participant creation reads consolidated; correction no longer rereads the already-validated payer; test imports corrected after compile failure. PostgreSQL statement-capture regression added, not executed. Full offline `mvn -B -ntp -o -Dmaven.repo.local=$MAVEN_REPO -Punit-tests -DtestParallelism=16 verify` passed (863 Unit tests; all tests compile, module checks and packaging pass). Earlier execution interrupted; final rerun succeeded. PostgreSQL and Compose deferred to G. |
| B | Agent-verified | Settlement version/change and latest lookup; shared append lifecycle guard and exact journal insert. Review: consolidated independent latest revision/deletion probes into one derived row; retained separate root-head guard; fixed lock precondition in read test; added SQL-render regression and DB append/rollback/statement tests. Offline Unit verify passed (866 tests); additional focused history query suite passed (2 tests including new SQL-render assertion; all tests compile). PostgreSQL execution deferred. |
| C | Agent-verified | Settlement mutations, strict input and HTTP mapping. Review: moved canonical UUID and expected revision decoding to shared owners, reused active-caller predicate and acknowledgment mapping, added direct-call zero-revision rejection and no-effect regressions; added real HTTP/SQL capture tests for six/seven statements. Full offline Unit verify (876 tests) passed, focused 25 tests passed and final full verify passed; Integration/E2E compile, not executed. Writes are not releasable until E. |
| D | Agent-verified | Shared typed effective-version predicate for both subjects, exact subject/key/revision provenance, Settlement list/detail with one-statement snapshots, current actors and scoped authorization. Review: retained the anti-join including tombstones, added subject constraint to provenance and expanded statement-capture assertions to every historical bound (no write lock). Full offline Unit verify passed (887 tests); focused rerun passed (45 tests) after final test adjustments. PostgreSQL tests compile, execution and P5.2 coordination deferred to G. |
| E | Agent-verified | Settlement journal variant and restricted history extend the single journal projection and wire mapper. Review: explicit subject restriction prevents same-key cross-subject confusion; shared deletion-state validation rejects absent/inconsistent flags; tests replace obsolete unsupported-subject expectations with exact mixed prefixes, tombstone payloads and corrupt-row rejection. Full offline Unit verify: 892 tests; all Integration/E2E compile, PostgreSQL execution deferred. |
| F | Agent-verified; real database and Compose execution pending | Added deterministic root-lock queue tests for competing versions, correction/removal, independent roots, mixed subjects, fresh actor facts and uncommitted snapshot visibility; real HTTP rollback injection at root advance, Settlement insert, journal and commit, plus statement-capture budgets and read denials. Added deployed Node scenario using actual Finance client and HTTPS transport, real Group operations and asynchronously projected actors, exact mixed history and lost committed DELETE response reconciliation. Review: extracted common deployed account fixture, bounded read-only readiness polling instead of retrying mutations, armed loss on the exact successful DELETE rather than assuming a stale rejection warms route affinity, extended representative Expense statement budgets and both-subject regression coverage, fixed TypeScript bigint literals to match target. Offline backend Unit verify passed (892 tests; packaging, Modulith and IT/E2E compilation); final test-only edits recompiled. Frontend 741 Unit tests (39 files), app/test typechecks, lint (four pre-existing warnings, no errors), production build and static export HTTP checks passed; final test-only edits typechecked/linted and deployed test discovery confirmed. `bash -n deploy/scripts/test-compose.sh` and diff/replay checks passed. No PostgreSQL or Docker available: actual counts, larger-data measurements, representative query plans, jOOQ freshness, Integration/E2E, deployed smoke and manual/CI evidence remain outstanding at G. No new dependencies, migrations or generated code. P4.5/P5.2 coordination remains open. |
| G | Open | Maintainer reported deployed smoke green on the aggregate implementation; CI reported 310/311 backend E2E and 740/741 frontend tests passed. G corrects test pool exhaustion and asynchronous focus synchronization without production changes. G2 review approved; CI rerun pending. Full aggregate acceptance, remaining measured database/query-plan evidence and final acceptance remain open. |
| G2 | Agent-verified; maintainer review approved, CI pending | Maintainer-approved responsibility refinement: renamed the unchanged unified writer to `FinancialLedgerStore` and separated Expense, Settlement, actor and journal reader ports/adapters. Reused the existing query primitives and extracted the common retained-actor projection rather than adding an inheritance hierarchy without shared state or orchestration. Review confirmed all moved SQL and mapping bodies are unchanged; migrated operation injection, recording ports and statement-capture tests, and retained the shared snapshot contract on `SnapshotRead`. Offline `mvn -B -ntp -o -Dmaven.repo.local=$MAVEN_REPO -Punit-tests -DtestParallelism=16 clean verify` passed (892 Unit tests, Modulith, IT/E2E compilation, packaging). PostgreSQL and Compose rerun pending; no frontend changes in this increment. |
| H | Agent-verified; maintainer authorized early reconciliation | Reconciled README, architecture, persistence, security, stack overview, domain model and Phase 4/5 integration handoffs with the implemented ledger, monetary protocol and dedicated readers. Corrected stale Expense DTO ownership, obsolete unsupported-Settlement status and P4.5 dependency descriptions; distinguished implementation from acceptance. Documentation-only; relative links/anchors in edited references, UTF-8/LF, whitespace and patch replay checked. No application test rerun; G2 evidence remains applicable. Reconcile again if CI findings change behavior. |
| I | Pending | Independent review, outstanding aggregate evidence and final human authorization; no backlog completion or merge. |

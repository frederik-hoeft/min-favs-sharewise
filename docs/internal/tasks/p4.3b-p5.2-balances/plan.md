# P4.3b / P5.2 - Implementation plan

**Status:** Maintainer-approved (2026-12-05); autonomous implementation authorized for A-D. Follows the [specification](specification.md) and [AI development workflow](../../../development/ai-development-workflow.md). One branch, one balance provider and one acceptance boundary for both tasks. Stop at Gate E for aggregate human acceptance before Phase F.

## Baseline and approvals

The maintainer supplied `min-favs-sharewise-task-p4.3b-5.2-balances.zip` as the authoritative task baseline, including planning checkpoint 00. Its complete tracked tree matches `61615816cad2d9d3d19f417cff06311575f6f713`; the previous reconstruction uncertainty is resolved. Upstream main reference: `400f265fc6913ebd9cde67f86155ef6e93211be8` (merged P5.1b/c). Local branch: `task/p4.3b-p5.2-balances`; the supplied tree remains tagged `supplied-planning-baseline` locally. The maintainer approved the specification and plan, requested autonomous implementation and the full frontend-client/edge/backend/PostgreSQL smoke with intermediate Settlement effects, and supplied the exact branch archive for the established patch-based workflow. Continue locally after each committed, replay-verified and published checkpoint, without upstream application between phases. The approved plan schedules unavailable PostgreSQL, Compose, generated-metadata freshness and measured execution-plan checks at Gate E; they are not waived. No production code is changed until the unchanged baseline checks below pass.

- [x] Read repository instructions, engineering-quality and documentation skills, review checklist, development workflow and relevant Finance integration, architecture, query/DTO/client and test contracts; agree task direction, query composition, measurement-first optimization and practical exact-arithmetic test strategy.
- [x] Approve the specification (D1-D5, BAL-R01-R09, BAL-T01-T12), then this implementation plan; commit and publish the approved artifacts before dependent implementation.
- [x] Verify complete merged baseline and supplied handoff archive checksums, SDK manifest and dependency descriptor hashes. Restore isolated Java/Maven and Node/npm tooling and caches with the established offline workflow; record actual tool versions and baseline backend/frontend checks. Do not use network dependency resolution or substitute unrelated system caches.
- [x] Agree whether to use the autonomous extension and, for local patches, explicitly authorize continuing after committed and replay-verified published checkpoints before upstream application. Record this authorization and any deferral of unavailable PostgreSQL/Compose checks; approval of a prior task is not authorization for this one.
- [ ] Confirm the P5.3b handoff (same reader at explicit locked revision) and coordinate the exact provider DTO and integration ownership with P4.4c/P4.5/P5.4d. No blocking new admission infrastructure or lifecycle implementation.

## Execution and verification protocol

Before implementing and again before self-review of each phase reread the complete [engineering-quality skill](../../../../.agents/skills/engineering-quality/SKILL.md) and applicable instructions; use the [documentation skill](../../../../.agents/skills/documentation/SKILL.md) for documentation. Use explicit Java local types and the repository's [test architecture](../../../architecture/tests.md) and [test guide](../../../development/tests.md). Keep generated metadata, toolchains, dependencies and build outputs outside patches. Review the phase and affected call graph against the [review checklist](../../../../.agents/skills/engineering-quality/references/review-checklist.md); fix findings, revalidate and record exact outcomes and residual limitations. No material unresolved defect may be carried into dependent work. A material contract change returns to the specification gate.

For an approved autonomous workflow, routine checkpoints are agent-verified, not human acceptance. Commit focused increments and publish a binary-capable replay-verified patch with the requested `P<task id>-<phase id>: <message>` commit title, predecessor/result Git tree IDs, SHA-256, ordered manifest and concise finding/fix report before proceeding. Follow the [patch recovery guide](../../../development/chatgpt-development-workflow.md#autonomous-patch-exchange-and-recovery). Do not begin dependent implementation while required artifacts or approvals are missing. No background execution.

From `src/backend/sharewise`, run focused tests and offline `mvn -B -ntp -o -Dmaven.repo.local=$MAVEN_REPO -Punit-tests -DtestParallelism=16 verify` at substantial checkpoints, plus clean verification at aggregate acceptance. Compile Integration/E2E tests even if their execution is unavailable. Use real PostgreSQL tests (`-Pintegration-tests` and `-Pe2e-tests`, targeted with `-Dit.test=...` when useful) and verify generated metadata freshness in the supported environment. Do not weaken assertions, change pool limits globally, or claim PostgreSQL guarantees from SQL rendering. For frontend/deployed runner work restore via `npm ci --offline --include=optional --no-audit --no-fund`, run relevant lint, application/test typechecks, Vitest, production build and static export; inspect actual script names and applicable frontend instructions. Validate `deploy/scripts/test-compose.sh` and run the real Compose smoke when available. Any unavailable execution must be explicitly scheduled at the human gate, not considered passing. For measured SQL compare representative current/historical plans and exact results; if a material optimization is needed before acceptance, publish a focused reviewable increment and repeat affected evidence.

## Phase A - Projection contract and exact numeric mapping

**Covers:** D1, D3-D4, BAL-R04-R05/R07-R08, BAL-T01/T06. **Prerequisites:** approved specification/plan and verified baseline.

- [x] Define the immutable balance projection and dedicated `BalanceReader` contract reusing `SnapshotRead` and `RevisionBound`. Keep exact Money and deterministic actor identity/status; establish final-projection invariant validation without moving source aggregation into Java. Make locked-head use and unexpected invalid-resolution failure explicit for P5.3b.
- [x] Implement or reuse focused exact numeric mapping where it belongs (jOOQ types remain inside persistence). Unit-test empty/zero final projection, immutable unique actor positions, invalid sums/remaining, exact beyond-int64 and fractional/null violation candidates; avoid another monetary abstraction or unbounded fixture.
- [x] Review boundaries, compile and run focused/full available checks. **Completion gate:** pure model and port independently verified, no executable HTTP route yet, no schema changes or second balance formula.

**Suggested commit:** `P4.3b-P5.2-A: Establish exact balance projection contract`

## Phase B - Compose the relational balance query

**Covers:** D2-D5, BAL-R03-R06/R08-R09, BAL-T01-T06/T10. **Prerequisite:** A.

- [x] Implement operation-scoped `JooqBalanceReader` using the shared snapshot and effective-version expressions; compute all signed contribution and total/remaining aggregates in one PostgreSQL statement. Join allocations by exact version, preserve multiplicity/zero contributions and choose actors in SQL. Return only final projection; do not call entity readers or materialize intermediate entities. Preserve ready/bound restriction and repository exception translation.
- [x] Evaluate straightforward CTE/lateral/derived-relation reuse where jOOQ expresses it cleanly. Avoid speculative large refactors or explicit materialization policy; retain the shared historical predicate and existing readers' behavior. Capture rendered SQL for review; execute real PostgreSQL projection tests and realistic statement/plan checks when available, recording unexecuted cases explicitly otherwise.
- [x] Add PostgreSQL tests for zero, mixed sequence, distinct repeated contributions, exact stored allocations, current statuses, former actors, bound/lifecycle, cross-group and cross-subject isolation and numeric sums. Use modest valid fixtures and focused synthetic numeric/mapper tests for theoretical overflow. Preserve the existing reader regressions and assert one statement without locks.
- [x] **Completion gate:** correct complete (not Expense-only) projection, regression review, available tests pass and unexecuted DB evidence separately identified. No complex optimization without measured need.

**Suggested commit:** `P4.3b-P5.2-B: Aggregate effective monetary contributions in PostgreSQL`

## Phase C - Authorized balance operation and wire endpoint

**Covers:** D1-D4, BAL-R01-R02/R05-R06/R08, BAL-T01/T06-T07. **Prerequisite:** B.

- [ ] Reuse `FinancialReadProtocol`, `GroupReadQuery`, request and response mapping, snapshot and actor vocabulary; wire `GET /balances` through the group namespace and operation dispatcher. Read identity from the admitted caller; no active/replicated actor requirement or separate authorization component. Emit canonical Money strings, flat `BalanceView`, exact status and noncacheable success, with unchanged read failure mappings.
- [ ] Add operation, DTO and controller regressions, including handcrafted huge Money wire values and malformed structural input. Extend `FinanceReadRoute` and the existing real-HTTP matrix rather than duplicate it; preserve I2 ingress distinctions (no credentials versus unbound supplementary credential, exact `rejectedIndex`), protected SQL denial and root/readiness/bound precedence. Review route consumers that assume entity/history shapes before adding balance observations.
- [ ] **Completion gate:** API matches existing frontend client/codec and shared contracts, no production frontend fallback or duplicated calculation; available full backend checks pass and real HTTP tests compile/run as supported.

**Suggested commit:** `P4.3b-P5.2-C: Expose revision-aware group balances`

## Phase D - Integrated consistency, archival handoff and deployment verification

**Covers:** BAL-R01-R09, BAL-T01-T12, D5. **Prerequisite:** C.

- [ ] Extend the existing concurrent mixed-subject read consistency harness with balances. Use acknowledgement-floor and exact historical-response comparison, stable membership and actual overlap; preserve deletion and cross-group assertions. Verify expected balance changes, not merely snapshot coordinates. Respect the three-connection disposable fixture budget and existing deterministic barriers.
- [ ] Exercise the same reader under the held Finance root lock in a caller-owned write segment, including explicit locked coordinate, read-your-writes, rollback, zero/nonzero positions including inactive actors, and a competing writer. Verify no independent segment/commit and no fallback when the result is invalid. No lifecycle routes or extra archival calculator.
- [ ] Capture actual protected SQL counts and PostgreSQL query plans for both head and historical bounds on representative histories, report row counts, timings/buffers and relevant plan nodes. Assess repeated effective-set work and only optimize complex cases with before/after evidence and equal results. No schema/index change without separately reviewed justification. If unavailable, record exact commands/fixture strategy for Gate E and source-derived one-statement target, not measured success.
- [ ] Extend `src/frontend/tests/deployed/settlement.e2e.ts` using the existing Compose HTTPS Node runner and `FinanceApi.getBalances`; assert exact positions, totals and bounds at revision zero and each committed stage, including deletion and earlier-bound reads. Preserve cold credential challenge and lost-response scenario. Keep shared fixture reuse, split cohesive scenarios if needed, and exercise an actual settling repayment (existing smoke transfers may deliberately overpay or reverse positions). No production frontend feature changes unless a real compatibility issue is identified and reviewed.
- [ ] Full available offline backend/frontend checks, static export, deployed runner typecheck/discovery, shell syntax and branch-wide self-review. Publish incremental checkpoint and aggregate patch/manifest. **Completion gate:** all available checks pass, full integration/E2E and smoke execution either recorded or explicitly deferred for human verification, no unresolved material defect.

**Suggested commit:** `P4.3b-P5.2-D: Verify balance consistency and archival handoff`

## Gate E - Aggregate human acceptance (mandatory)

- [ ] Maintainer applies/reviews the complete branch against actual integrated `main`, checks CI and runs full backend `./mvnw -B -ntp -DtestParallelism=16 clean verify` (or documented equivalent including Unit, Integration, E2E and mandatory jOOQ freshness). Confirm frontend contract/regression, lint/typecheck/build/static export and all newly added database cases. Record exact outcomes and tested revision.
- [ ] Execute representative PostgreSQL capture and `EXPLAIN (ANALYZE, BUFFERS)` evidence if unavailable earlier; evaluate the measured performance rather than mandate an arbitrary time budget. Preserve one-statement/no-lock semantics and exact accounting. Resolve significant findings and repeat affected tests.
- [ ] Execute `cd deploy && ./scripts/test-compose.sh` and BAL-T12 manual multi-account workflow against the actual ingress and providers. Record current/historical balances, former-member repayment and absent-caller behavior where feasible; separate any unimplemented lifecycle or broader P5.4d obligations. No automatic waiver for an unavailable check; any permitted smoke exception needs explicit justification and approval under the workflow.
- [ ] Human accepts aggregate implementation. Stop before documentation reconciliation unless the human explicitly authorizes otherwise; no autonomous backlog completion or merge.

## Phase F - Reconcile authoritative documentation

- [ ] After Gate E, update affected persistence/Finance architecture, domain model, stack and integration docs to describe implemented exact balance reads, actor semantics, query/transaction guarantees and the P5.3b in-segment capability; distinguish downstream lifecycle and integrated acceptance. Do not duplicate specifications or claim unsupported checks.
- [ ] Reread documentation skill, verify references/anchors, Markdown conventions, scope and consistency; publish reviewed documentation checkpoint. Reconcile again if subsequent behavior changes.

**Suggested commit:** `P4.3b-P5.2-F: Reconcile balance provider documentation`

## Gate G - Independent review and final merge authorization (mandatory)

- [ ] Obtain independent review on the actual integrated revision; resolve or explicitly justify findings with incremental patches, repeat affected checks and human acceptance where behavior changes. Review P5.3b handoff and performance evidence.
- [ ] After all required gates, record human final acceptance and mark P4.3b/P5.2 (and completed P4.3 parent) in the backlog in a final pre-merge checkpoint. Do not close P4.4c/P4.5/P5.3/P5.4d. Publish final patch/manifest; only the human authorizes merge and subsequent baseline update.

## Checkpoint records

Each completed phase records covered requirements, local agent verification versus human approval, exact commands and results, findings with severity and one-sentence fix/disposition, actual/deferred PostgreSQL evidence, predecessor/result trees and published patch digest. The planning checkpoint changes only task documentation and backlog links; no application behavior or completion state changes. The approval checkpoint records baseline verification and implementation authorization.

| Checkpoint | Status and verification |
| --- | --- |
| 00a | Maintainer-approved. Fresh supplied archive tree matches 00; both cache archive digests, all three SDK archive hashes and four dependency descriptor hashes matched. Java 25.0.5.1+2, Maven 3.10.0, Node 24.23.0, npm 11.21.3. Unchanged backend `mvn -B -ntp -o -Punit-tests -DtestParallelism=16 clean verify` passed 892 Unit tests, Integration/E2E compilation, Modulith and packaging. Unchanged frontend `npm ci --offline --include=optional --no-audit --no-fund`, lint (four pre-existing warnings), typecheck, test:typecheck, Vitest (741 tests), build and test:static-export passed. PostgreSQL and container runtime unavailable; real database/Compose checks and freshness deferred to Gate E per approved plan. No production changes. |
| A | Agent-verified. Added immutable, canonical-order `Balances`/`BalancePosition`, `BalanceReader` and exact persisted numeric conversion; final projection checks uniqueness, nonnegative totals, conservation and remaining, with pure all-zero predicate. Self-review (P3): shared snapshot Javadocs implied committed-only data inside write segments; clarified caller-visible coordinates and read-your-writes without behavioral changes. Focused five tests passed; offline full `mvn -B -ntp -o -Punit-tests -DtestParallelism=16 verify` passed 897 Unit tests on retry after interrupted first run, Integration/E2E compilation, Modulith and packaging. No runtime database verification yet. |
| B | Agent-verified within offline environment. The operation-scoped adapter composes the existing snapshot/effective selectors with correlated typed CTEs for effective expenses, settlements, UNION ALL contributions and net positions, and returns a single nested final projection. No changes to shared query primitives or materialization hints. SQL-rendering regression passed for head and bound; statement contains one definition per effective subject, full allocation key and numeric casts. Added PostgreSQL Integration fixtures for exact mixed revisions, tombstones, zero-share/former/absent actors, status changes, repeated contributions, wide valid aggregates and group/subject isolation. Self-review (P3): Integration test lacked the explicit category tag required by repository selection conventions; added it and reran full verification. Full offline `mvn -B -ntp -o -Punit-tests -DtestParallelism=16 verify` passed 898 Unit tests, Integration/E2E compilation, Modulith and packaging. SQL execution/counts/plans remain Gate E evidence. |

# P3.4 - Transactional financial revision allocation: implementation plan

**Status:** Specification and plan approved on 2026-11-30; Phases A and B implemented. Task owner accepted Phase A and reported green CI on 2026-11-30, authorizing Phase B. Independent review, compatibility with the newly merged P3.2b, deployment smoke evidence or an explicit exception, and final merge authorization remain open. Follow the [specification](specification.md) and [AI development workflow](../../../development/ai-development-workflow.md). Human-gated implementation is the default.

## Preparation

- [x] Reconstruct and verify the source tree against `main` (`580d0f36ada84f7add213061f3c5e3a414fca404`, tree `7e20204aa95ef01ba11c9bbb593f385c81fd19f6`); create local branch `task/p3.4-financial-revision`. P3.3 is included. Inspect the pending P4.1a and P3.2b branches for overlap; no competing allocator found.
- [x] Obtain human approval of specification and plan. Recheck the authoritative branch before implementation and reconcile intervening merges, without expanding other tasks' scope.
- [x] Read repository instructions and engineering-quality skill; restore verified offline Maven/JDK handoff and validate unchanged dependency descriptors, toolchain and backend Unit/module baseline. Run applicable baseline PostgreSQL Integration/E2E when a real configured PostgreSQL endpoint is available. Record exact commands, counts and limitations; no mock substitute for database tests.

## Phase A - Revision value and transactional store capability

**Commit:** `P3.4-A: Implement transactional financial revision advancement`

- [x] Add checked `FinancialRevision.next()` and use the revision value type in `FinancialGroup`; update the jOOQ row mapping and all affected consumers/test fixtures. Preserve the existing codec, schema and source-revision semantics.
- [x] Extend `FinancialGroupStore` and its operation-scoped jOOQ adapter with `advanceRevision(locked)`. Require the existing caller-owned segment and root-lock protocol. Reject provisioning, calculate the checked successor, perform one guarded update with returned snapshot, propagate mismatches and persistence failures. No independent transaction, implicit provisioning, lock handle or service wrapper (REV-01–06).
- [x] Adapt existing recording stores and mocks as needed without adding another production allocator. Keep membership and activation behavior unchanged.
- [x] Implement REV-T01–08 using the existing Finance Unit, Integration and E2E fixtures. Assert durable rollback and concurrent ordering with independent physical connections and observed lock waits; use bounded waits and isolated fixtures. Test overflow, stale snapshot, segment guard and independent groups. Preserve all prior projection/activation tests.
- [x] Complete backend verification from `src/backend/sharewise` (local Unit passed; full CI green as reported by the task owner, not independently reproduced): `./mvnw -B -ntp -Punit-tests clean verify`, `./mvnw -B -ntp -Pintegration-tests clean verify`, `./mvnw -B -ntp -Pe2e-tests clean verify`; use the isolated Maven cache and offline mode where appropriate. Run affected focused tests during development; verify supported concurrency settings in the real database environment. No frontend or generated metadata changes expected.
- [x] Apply engineering-quality review checklist, resolve findings, verify patch replay and publish incremental patch with source-tree IDs, digest, commit message and actual verification evidence.

### Human gate 1 - Implementation acceptance

- [x] Human reviews the complete implementation and tests (LGTM and green CI reported on 2026-11-30). Obtain real PostgreSQL Integration/E2E evidence, including physical commit/rollback, concurrent allocation and projection serialization. If hosted execution cannot reach PostgreSQL, the owner runs the required checks against the same revision; unavailable checks are not passes.
- [ ] Human performs infrastructure acceptance using the relevant PostgreSQL E2E scenario(s); no UI workflow exists. Run local deployed smoke (`cd deploy && ./scripts/test-compose.sh`) or record an explicitly approved justified exception per workflow section 6. General smoke does not exercise this allocator in an actual financial business operation; P4/P5 retain that acceptance obligation. The owner explicitly authorized Phase B after green CI and implementation acceptance; retain separate deployed smoke/manual scenario evidence or an explicit exception for final acceptance.

## Phase B - Documentation reconciliation

**Commit:** `P3.4-B: Reconcile financial revision coordination documentation`

- [x] Apply documentation skill; update the Finance root-lock section of `docs/architecture/persistence.md` with the implemented capability, transaction ownership and failure semantics. Reconcile Phase 3/4 handoff and domain model only where needed, respecting other tasks' concurrent documentation changes. Record actual verification evidence in this plan and retain P4/P5 journal atomicity obligations. Keep P3.4 unchecked.
- [x] Self-review actual contract and implementation, validate links and Git whitespace, verify patch replay and publish documentation checkpoint.

### Human gate 2 - Independent review and merge

- [ ] Obtain independent review of the complete current MR, resolve findings or explicitly justify them, and repeat affected verification/acceptance. Confirm compatibility with merged P4.1a/P3.2b changes and the latest target branch.
- [ ] Obtain final human authorization after reviewing CI, PostgreSQL, smoke/manual acceptance evidence, documentation and residual risks. Only then mark P3.4 complete in a final backlog commit. Do not merge or push on the owner's behalf without explicit authorization.

## Checkpoint evidence

Record predecessor/resulting trees, ordered patch digest, toolchain versions, commands, actual test counts, failures/limitations, findings and resolutions per implementation checkpoint. The initial spec/plan commit has no executable change; validate source-tree identity, document references, scope and exact replay. Do not imply that any allocator tests have already passed.


### Checkpoint A — Revision value and transactional store capability

- Task owner approved the specification/plan and authorized Phase A. Verified the mirror `main` at `580d0f36ada84f7add213061f3c5e3a414fca404` and exact approved specification tree `3ae36e59f427fc6b19dd5a22d26119c596a51dd2`. Maven archive, both vendor archives and unchanged Maven dependency descriptor SHA-256 checks passed. JDK 25.0.5.1+2, Maven 3.10.0. Unchanged offline backend baseline: `mvn -B -ntp -o -Dmaven.repo.local=<isolated-cache> -DtestParallelism=2 -Punit-tests clean verify`, 602 tests passed.
- Added `FinancialRevision.next()`, typed the root snapshot, and implemented `FinancialGroupStore.advanceRevision` in the existing operation-scoped jOOQ adapter. The caller retains the active segment and root-lock obligations. One guarded UPDATE compares identity, state and revision; the adapter maps the returned row without starting or committing a segment. No migration, generated source, API, frontend or dependency change.
- Implemented all eight REV-T scenarios: two Unit methods, two PostgreSQL Integration methods and six PostgreSQL E2E methods. Existing activation/projection regressions remain intact. The recording projection store deliberately throws an assertion on unexpected revision allocation; no second allocator or simulated database concurrency was added. The existing PostgreSQL lock observation helpers and bounded statement configurations are reused.
- Self-review consolidated the three root row mappings and verified the successful integration-test call uses the actual returned current snapshot. Checked overflow before UPDATE, guards against absent/mismatched roots, unchanged lifecycle/actor data, no implicit provisioning, explicit transaction ownership, independent groups and worker/segment cleanup. State eligibility beyond provisioning belongs to the caller. The predicate does not prove root-lock ownership, as specified. No further actionable static findings.
- Final offline `-Punit-tests clean verify` at two workers: **604 tests passed**, including module structure verification (11 tests); all Integration and E2E sources compiled. The new database scenarios have not executed against PostgreSQL. Focused `-Pintegration-tests -Dit.test=JooqFinancialGroupStoreIT#advancementChangesOnlyTheRevisionOfAnInitializedRoot verify` and `-Pe2e-tests -Dit.test=JooqFinancialGroupStoreE2E#revisionMaximumCommitsAndOverflowLeavesItUnchanged verify` each failed during fixture setup: `UnknownHostException: postgres` for `jdbc:postgresql://postgres:5432/postgres`. No configured replacement endpoint or Docker executable is available. These are infrastructure failures, not verified passes or evidence of product defects. The complete Integration/E2E profiles and deployed Compose smoke remain pending at human gate 1. No frontend tests run for this backend-only change.
- Exact patch replay and source-tree digest recorded in the external manifest. Phase B, final independent review and merge authorization remain open; P3.4 is unchecked.

### Checkpoint B — Documentation reconciliation

- On 2026-11-30 the task owner reported LGTM and green CI and explicitly requested Phase B. The accepted feature branch `task/p3.4-financial-revisions` at `dc91c0b84770f56c48855b97e5e850d25e7c0880` matches the published Phase A tree `00ec1d5d646312307afe6b849ea3b3027fa359f8`; both published P3.4 patch digests and exact tree replay were verified. The branch CI configuration includes PostgreSQL Integration and E2E profiles as required gates. CI success is owner-reported; individual CI job reports and counts have not been independently inspected. Local Phase A Unit evidence (604 tests) and the original PostgreSQL environment limitation remain historical evidence. No deployed smoke result or explicit smoke exception was supplied for P3.4.
- Reconciled the persistence architecture, Phase 3/4 handoff, conceptual model and task status. The documentation distinguishes pending revision advancement from the complete business-write/journal invariant and confirmed rollback from uncertain commit. No production, test, API, migration or dependency changes; no executable tests rerun for this documentation-only checkpoint.
- Merge coordination: `main` advanced to `79f1f9c917e5ee4ca9b84e9d8a14675fb978131e` with P3.2b. Its added tests `GroupDeliveryFixture`, `GroupEventListenerE2E` and `GroupFinanceDeliveryE2E` construct `FinancialGroup` with a raw zero revision. When integrating main, update those calls to `new FinancialRevision(0)` and the corresponding imports, preserve P3.2b documentation and backlog changes, then rerun the affected suites and full CI. This checkpoint deliberately targets the accepted Phase A branch without merging main; the merge compatibility fix is not included. P4.1a remains separate.
- Self-review checked the implemented port, adapter, lifecycle and transaction ownership against the approved requirements and downstream contracts; the only additional actionable finding is the merge compatibility issue above. Relative links/anchors, whitespace and exact patch replay checked. Final independent review and merge authorization remain pending; P3.4 remains unchecked.

### Merge compatibility follow-up — P3.2b test fixtures

- Verified the supplied merged feature archive against PR #45 head `542fb8c6380e079c89d7548cd172acca09577f19`, tree `bcef0dfa4d01996d3a3c83db5945fd01a57d109a`. Resolved the three constructor incompatibilities identified at checkpoint B by passing `new FinancialRevision(0)` in the newly integrated Group delivery tests/fixture. No production changes or assertion semantics changed.
- Offline Maven archive, toolchain and dependency descriptor checksums passed. Merged-tree `mvn -B -ntp -o -Dmaven.repo.local=<isolated-cache> -DtestParallelism=2 -Punit-tests clean verify` passed: 370 production and 259 test sources compiled, 623 Unit tests passed (including 12 module structure tests), and the executable JAR was packaged. PostgreSQL Integration/E2E execution and deployed smoke remain unavailable locally; post-merge CI and final acceptance remain outstanding.
- Self-review checked all root-constructor and revision accessor usages; no further primitive revision constructor calls or actionable compatibility findings. Exact patch replay verified.

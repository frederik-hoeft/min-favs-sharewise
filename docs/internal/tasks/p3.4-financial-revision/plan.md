# P3.4 - Transactional financial revision allocation: implementation plan

**Status:** Proposed; specification and implementation approval pending. Follow the [specification](specification.md) and [AI development workflow](../../../development/ai-development-workflow.md). Human-gated implementation is the default; autonomous execution requires explicit task-owner authorization. This checkpoint contains documentation only.

## Preparation

- [x] Reconstruct and verify the source tree against `main` (`580d0f36ada84f7add213061f3c5e3a414fca404`, tree `7e20204aa95ef01ba11c9bbb593f385c81fd19f6`); create local branch `task/p3.4-financial-revision`. P3.3 is included. Inspect the pending P4.1a and P3.2b branches for overlap; no competing allocator found.
- [ ] Obtain human approval of specification and plan. Recheck the authoritative branch before implementation and reconcile intervening merges, without expanding other tasks' scope.
- [ ] Read repository instructions and engineering-quality skill; restore verified offline Maven/JDK handoff and validate unchanged dependency descriptors, toolchain and backend Unit/module baseline. Run applicable baseline PostgreSQL Integration/E2E when a real configured PostgreSQL endpoint is available. Record exact commands, counts and limitations; no mock substitute for database tests.

## Phase A - Revision value and transactional store capability

**Commit:** `P3.4-A: Implement transactional financial revision advancement`

- [ ] Add checked `FinancialRevision.next()` and use the revision value type in `FinancialGroup`; update the jOOQ row mapping and all affected consumers/test fixtures. Preserve the existing codec, schema and source-revision semantics.
- [ ] Extend `FinancialGroupStore` and its operation-scoped jOOQ adapter with `advanceRevision(locked)`. Require the existing caller-owned segment and root-lock protocol. Reject provisioning, calculate the checked successor, perform one guarded update with returned snapshot, propagate mismatches and persistence failures. No independent transaction, implicit provisioning, lock handle or service wrapper (REV-01–06).
- [ ] Adapt existing recording stores and mocks as needed without adding another production allocator. Keep membership and activation behavior unchanged.
- [ ] Implement REV-T01–08 using the existing Finance Unit, Integration and E2E fixtures. Assert durable rollback and concurrent ordering with independent physical connections and observed lock waits; use bounded waits and isolated fixtures. Test overflow, stale snapshot, segment guard and independent groups. Preserve all prior projection/activation tests.
- [ ] Run backend verification from `src/backend/sharewise`: `./mvnw -B -ntp -Punit-tests clean verify`, `./mvnw -B -ntp -Pintegration-tests clean verify`, `./mvnw -B -ntp -Pe2e-tests clean verify`; use the isolated Maven cache and offline mode where appropriate. Run affected focused tests during development; verify supported concurrency settings in the real database environment. No frontend or generated metadata changes expected.
- [ ] Apply engineering-quality review checklist, resolve findings, verify patch replay and publish incremental patch with source-tree IDs, digest, commit message and actual verification evidence.

### Human gate 1 - Implementation acceptance

- [ ] Human reviews the complete implementation and tests. Obtain real PostgreSQL Integration/E2E evidence, including physical commit/rollback, concurrent allocation and projection serialization. If hosted execution cannot reach PostgreSQL, the owner runs the required checks against the same revision; unavailable checks are not passes.
- [ ] Human performs infrastructure acceptance using the relevant PostgreSQL E2E scenario(s); no UI workflow exists. Run local deployed smoke (`cd deploy && ./scripts/test-compose.sh`) or record an explicitly approved justified exception per workflow section 6. General smoke does not exercise this allocator in an actual financial business operation; P4/P5 retain that acceptance obligation. Obtain acceptance before steady-state documentation reconciliation.

## Phase B - Documentation reconciliation

**Commit:** `P3.4-B: Reconcile financial revision coordination documentation`

- [ ] Apply documentation skill; update the Finance root-lock section of `docs/architecture/persistence.md` with the implemented capability, transaction ownership and failure semantics. Reconcile Phase 3/4 handoff and domain model only where needed, respecting other tasks' concurrent documentation changes. Record actual verification evidence in this plan and retain P4/P5 journal atomicity obligations. Keep P3.4 unchecked.
- [ ] Self-review actual contract and implementation, validate links and Git whitespace, verify patch replay and publish documentation checkpoint.

### Human gate 2 - Independent review and merge

- [ ] Obtain independent review of the complete current MR, resolve findings or explicitly justify them, and repeat affected verification/acceptance. Confirm compatibility with merged P4.1a/P3.2b changes and the latest target branch.
- [ ] Obtain final human authorization after reviewing CI, PostgreSQL, smoke/manual acceptance evidence, documentation and residual risks. Only then mark P3.4 complete in a final backlog commit. Do not merge or push on the owner's behalf without explicit authorization.

## Checkpoint evidence

Record predecessor/resulting trees, ordered patch digest, toolchain versions, commands, actual test counts, failures/limitations, findings and resolutions per implementation checkpoint. The initial spec/plan commit has no executable change; validate source-tree identity, document references, scope and exact replay. Do not imply that any allocator tests have already passed.

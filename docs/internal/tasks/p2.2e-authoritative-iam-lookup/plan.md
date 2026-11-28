# P2.2e: Implementation plan

**Status:** Specification and plan approved by maintainer; autonomous implementation authorized. Phases A–B agent-verified; real database gates outstanding. [Specification](specification.md) · [AI development workflow](../../../development/ai-development-workflow.md) · [Patch exchange and recovery](../../../development/chatgpt-development-workflow.md#autonomous-patch-exchange-and-recovery).

## Baseline, authorization and prerequisites

- Supplied source: `min-favs-sharewise-main-1128.zip` (2026-11-28 snapshot, no Git history). Reconstructed local `main` tree: `720d94ed94339f9852ac66d3c1fd5b6af97d8f37` (961 tracked files); local baseline commit: `2821c0c537124cc978c3718e16547cdb1a5c68ad`. The upstream commit ID is not established by the archive. Task branch: `task/p2.2e-authoritative-iam-lookup`. Preserve `main` unchanged until human merge authorization.
- The maintainer explicitly selected the autonomous implementation extension during discussion and requested a first patch containing only the specification and plan, for review **before** implementation. Autonomous delegation is limited to the approved phases A–E and, after aggregate human acceptance, phase F; no delegation of approval, external integration acceptance or merge. Specification/plan approval and authorization to proceed locally from the committed, published patch (if not pushed upstream) are still required.
- Earlier baseline preparation used supplied Temurin JDK 25.0.5.1+2, Maven 3.10.0, Node 24.22.3 and npm 11.19.1 in an isolated Linux x86-64 workspace. Both dependency archives and toolchain archive checksums matched; the current POM and `package.json` differed from the handoff manifests, but the npm lockfile matched. Earlier frontend validation reported offline install, lint, both typechecks, 443 Vitest tests and production build successful. Static-export verification was not completed. These are prior-session results, not fresh execution in this reconstructed workspace.
- Backend baseline was blocked in offline dependency resolution by missing `org.springframework.modulith:spring-modulith-events-jdbc:2.2.0` and `org.springframework.modulith:spring-modulith-events-jackson:2.2.0`. PostgreSQL Integration/E2E and deployment smoke were not run locally. No product defect is established by this environment failure. The extracted runtime from that session is not available here; the initial patch only reconstructs the source and Git baseline. Before phase A, restore the supplied toolchains and isolated caches under a separate workspace root, verify manifests, and rerun the unchanged backend baseline with a refreshed Maven handoff (`scripts/create-offline-handoff.sh pack --deps maven` on the preparation machine). Revalidate frontend checks when its tooling is restored. Do not fetch missing packages online, modify dependency versions, skip required plugins or change source to conceal the blocker.

### Human gate 0 - Approve specification and plan, restore backend prerequisites

- [x] Human approves the specification (including the closed-world contract revision, typed error contract, published enum/error-code changes and P2.1e deferral).
- [x] Human approves this plan, confirms delegated implementation and explicitly authorizes patch-based local continuation if the task artifacts are not pushed to the authoritative repository.
- [x] Refreshed Maven handoff supplied and unchanged baseline backend Unit build/tests verified. Record exact commands, dependency/toolchain identities and results; report any genuine pre-existing failure and obtain a decision before affected implementation.
- [x] Establish the available PostgreSQL 18, browser and deployment checks. If unavailable locally, explicitly schedule real Integration/E2E, schema freshness, CI, browser/deployment and manual checks at the aggregate/final human gates, except when they are required to resolve an intermediate blocking correctness question.

**Gate 0 evidence:** Maintainer approved specification/plan and patch-based continuation in the current request. Both refreshed archives, all three toolchains and all four dependency descriptors match their SHA-256 manifests. Supplied JDK 25.0.5.1+2, Maven 3.10.0, Node 24.22.3 and npm 11.19.1 extracted into isolated tooling. Initial offline `-Punit-tests clean verify` compiled production/test sources and reached tests before command timeout; rerun `-Punit-tests verify` completed with 529 tests, no failures/errors/skips. Strict offline npm install (448 packages), lint, both typechecks, 443 Vitest tests, production build and static export passed. Neither Docker nor PostgreSQL executable is available; real database and browser/deployment gates remain pending. No source or dependency substitutions.

## Checkpoint procedure

For each phase, including documentation and follow-ups, manually reread the complete [engineering-quality skill](../../../../.agents/skills/engineering-quality/SKILL.md) and relevant references; reread the [documentation skill](../../../../.agents/skills/documentation/SKILL.md) for documentation changes. Read local frontend instructions when touching frontend code. Use explicit Java local and loop variable types. Review the phase and accumulated feature against the approved requirements, [review checklist](../../../../.agents/skills/engineering-quality/references/review-checklist.md) and neighboring consumers. Resolve substantive findings and rerun affected checks. Record phase status, review findings/severity/disposition and regression evidence, actual commands/results, material decisions, unavailable checks and outstanding gates in this plan. Do not check an agent checkpoint before review and applicable available verification; human gate boxes are checked only after explicit human acceptance.

Each increment is committed separately on the task branch, published before the next phase as a binary-capable Git patch with its intended commit message and predecessor/result tree IDs and SHA-256, and clean-replay verified in a disposable index/checkout. Maintain an ordered manifest; supply aggregate diff at mandatory human gates. If reset, recover from the original archive and verified patches, not reconstructed conversation summaries. Stop at any material deviation, failed prerequisite, or blocking defect; obtain an amended specification/plan or missing artifact before dependent work. External code generation is not expected; if needed, stop for the human prerequisite rather than hand-editing generated metadata or suppressing freshness checks.

### Verification commands

Use the supplied Maven executable with isolated local cache and offline mode in `src/backend/sharewise`, rather than the wrapper if it would bootstrap online:

```bash
mvn -B -ntp -o "-Dmaven.repo.local=$MAVEN_REPO" -Punit-tests clean verify
mvn -B -ntp -o "-Dmaven.repo.local=$MAVEN_REPO" -Punit-tests -DtestParallelism=16 clean verify
```

Run targeted tests during development, then complete applicable suites at checkpoints. On a PostgreSQL-capable environment, run `./mvnw -B -ntp -Pintegration-tests clean verify`, `./mvnw -B -ntp -Pe2e-tests clean verify`, and the configured parallel CI gates, including the jOOQ freshness job. The rollback-isolated Integration harness is not evidence for multi-segment commit behavior; use disposable-database E2E fixtures for those flows. Compile tests even when physical execution is unavailable. See [test execution guide](../../../development/tests.md).

In `src/frontend`, after strict offline `npm ci --offline --include=optional --no-audit --no-fund`, run `npm run lint`, `npm run typecheck`, `npm run test:typecheck`, `npm test`, `npm run build` and `npm run test:static-export` with the supplied Node/npm/cache. Use the actual browser E2E and deployment capabilities at acceptance. Run `python3 scripts/ci/check-source-encoding.py` from repository root and `git diff --check`; check tracked source state and documentation links. No product dependency or generated schema changes expected.

## Phase A - Shared execution and result conveniences

**Requirements:** R1; T01–T02. **Prerequisite:** gate 0.

- [x] Implement `Result.fromOptional` with lazy error supplier and tests in `ResultTests`. Add `Transactions.executeRead` and `executeWrite` default methods; verify exact outcome translation, supplier invocation, exception behavior and actual transaction completion via existing `TransactionsTests`/`RelationalTransactionE2E` fixtures.
- [x] Replace `GroupOutcomes` usages with shared methods and remove the obsolete helper. Audit equivalent consumers elsewhere, including IAM; leave intentionally different commit-on-error/abstention semantics untouched. Do not modify the low-level coordinator solely for conveniences.
- [x] Keep existing Group public behavior and SQL unchanged in this phase; adjust fakes/tests to exercise real default methods, not mock away their policy.

**Agent checkpoint A:** Unit/architecture gates and affected transaction tests pass where available; existing Group outcomes remain equivalent; record actual physical-transaction evidence or deferred gate. Self-review and publish patch.

**Checkpoint A evidence:** `mvn -B -ntp -o -Dmaven.repo.local=$MAVEN_REPO -Punit-tests -DtestParallelism=16 clean verify` passed (533 Unit tests, 0 failures/errors/skips, including module verification and compiled database tests). The full engineering review checklist was applied: (low) mechanical wrapper removal left trailing whitespace and uneven line wrapping; corrected. (review finding) Existing IAM result-returning callbacks deliberately use abstention or commit-on-error, so migrating them would change policy; retained the explicit outcomes. Existing Group tests assert exact decision values; new tests assert laziness, non-null inputs, callback invocation and rollback behavior; the new relational transaction test compiles but requires PostgreSQL to execute. No product SQL or public Group behavior changed. Source encoding and diff checks included in the checkpoint.

## Phase B - Domain authorization and read simplification

**Requirements:** R2–R3; T03–T07, T19. **Prerequisite:** A.

- [x] Replace forwarding authentication calls with `IdentityContext`, simplify `GroupQueryService`, `GroupReadPort`, `JooqGroupReads` and `GroupAccess`. Use `Result.fromOptional` where it reduces conversion boilerplate. Preserve root locking and fresh post-lock membership reads; eliminate redundant existence checks for all membership-protected paths.
- [x] Simplify `GroupMetadataService`, `GroupMembershipService`, `GroupInvitationService` management methods, `LocalGroupAuthorizationPort` and attestation mapping. For preview, remove local-user predicates and the user argument from `previewContext`; reject malformed input after authentication without opening a segment. Preserve credential validation, projections and non-disclosure.
- [x] Keep creation and redemption's old write-admission policy temporarily, explicitly isolated in the remaining write path(s), until phase D provides the authoritative fallback. Do not remove the write precondition prematurely or leak an unhandled recovery marker. `GroupFailure.UnknownUser` and old frontend error handling can remain temporarily reachable for those writes only. Update the published Group authorization enum/controller and all consumers to membership-only outcomes in this phase; migrate the affected tests with their behavior. Remove the now-unused `CallerAdmission` paths as far as the transitional write policy permits.
- [x] Update affected service fakes, Unit, HTTP and PostgreSQL tests for absent versus known nonmember equivalence, empty list, role checks and JWT-only preview. Retain all security and invariant regressions. Add real statement-count checks to distinguish list/detail/workspace/preview paths (may be completed with phase E instrumentation).

**Agent checkpoint B:** Ordinary read and member-scoped behavior matches R2/R3; intermediate writes still fail closed under the old policy. No weakened role or locking semantics, no new IAM call. Self-review and publish patch.

**Checkpoint B evidence:** Offline `-Punit-tests -DtestParallelism=16 clean verify` passed (533 tests); after self-review and additional regression coverage, offline `-Punit-tests -DtestParallelism=16 verify` passed (534 tests, 0 failures/errors/skips). Production and database-test sources compile, including the existing statement-count integration fixture, updated HTTP E2E and authoritative membership E2E. Review found (medium, transitional) removing the preview registry predicate could accidentally weaken redemption before reconciliation; retained an explicit old local admission check on creation/redemption only, with one additional transitional redemption query, to be removed in D. (Low) duplicate preview assertion and missing direct proof of zero segments for malformed preview; removed duplicate and added component assertions, plus HTTP coverage for absent users and no provisioning and E2E authoritative denial equivalence. Membership root lock and fresh post-lock role read are unchanged. Physical PostgreSQL query-count/authorization evidence remains pending; no IAM call or schema change introduced.

## Phase C - Conditional DML and shared typed failure contract

**Requirements:** R4 and R3 mutation ordering; T08–T11, T18 (adapter part). **Prerequisite:** B.

- [ ] Establish Group-internal `GroupWriteFailure` with the existing `GroupFailure` subtype and typed missing-caller marker, using `Result` throughout the opt-in port contracts. Keep public application return types terminal. Use a non-null membership-insertion success marker rather than a null success payload. Adapt in-memory ports and all direct callers, including fixtures, with explicit result handling.
- [ ] Implement shared operation-oriented conditional membership insertion for `JooqGroupCreation` and `JooqGroupMemberships`, using `INSERT ... SELECT` from the local registry with no conflict suppression. Preserve role, group projection and DB constraints; detect zero, one and unexpected counts distinctly. Ensure failed insertion never commits the provisional group or consumes an invitation use.
- [ ] Remove redemption's local-user filter from the root-lock query and preserve nonlocking screen plus post-lock revalidation. Keep the existing transitional write admission check until D, and map any typed miss to the old terminal unknown-user rejection with rollback as a temporary compatibility path. No new authority or replay in C.
- [ ] Add focused persistence and fake-port tests for conditional insertion, zero-row rollback, duplicate/other constraint propagation and the invitation consumption ordering; test role/row-count invariants against actual PostgreSQL at the applicable gate.

**Agent checkpoint C:** Conditional mutation semantics and reusable type contract are present, intermediate application operations remain safe and buildable, no recovery marker escapes. Self-review and publish patch.

## Phase D - Authoritative cache-aside and operation integration

**Requirements:** R3–R7; T08–T20. **Prerequisite:** C.

- [ ] Implement operation-scoped `UserProjectionReconciler` with existing `Transactions`, `IdentityContext`, `IdentityPort` and `GroupUserRegistry`. Execute the callback through `executeWrite`; only a completed rollback with a matching missing-caller marker triggers IAM verification. Verify both user and session IDs, map ineligible/unavailable distinctly, commit idempotent provisioning independently and retry only once. Propagate invariant/transaction/infrastructure failures without replay. No `isKnown` query, nested segment or generic dispatch retry.
- [ ] Integrate explicit opt-in into `GroupCreationService.create` and `GroupInvitationService.redeem`. Remove transitional admission and obsolete `CallerAdmission`/`AdmittedCaller`, `UnknownUser` and `knownUser` code when no longer used. Reuse the registry provision path unchanged for events and lookup. Keep only genuine registry existence consumers; audit `allowedDependencies` without broadening module access.
- [ ] Update `GroupProblems` and frontend shared Group problem classifier, affected pages/copy and tests for terminal `403 group_identity_ineligible` and `503 group_identity_unavailable`, including empty lists, inaccessible groups and no refresh/replay. Audit all old enum/code references and public consumers; preserve existing attestation and authentication contracts. No UI redesign or dependency changes.
- [ ] Unit/component tests assert sequence and count of callbacks/segments, marker/identity/session mismatches, failure mapping, successful local path, second miss, rollback/finalization failure, independent provisioning, and ordinary rejection after retry. Adapt Group E2E fixture setup and actual IAM integration coverage; ensure test operation scopes and test contexts are correctly isolated.

**Agent checkpoint D:** All opted-in writes implement R4–R7; full available backend and frontend checks pass, no obsolete universal admission path or recoverable marker leaks. Self-review and publish patch.

## Phase E - Integrated correctness, concurrency and aggregate review

**Requirements:** R1–R7, all T01–T21. **Prerequisite:** D.

- [ ] Complete actual database tests using the repository's E2E fixtures and existing `IamUserProjectionE2E`/`GroupInvitationE2E` patterns: delayed actual registration publication, both insertion orderings, competing uncommitted insert/rollback, concurrent first-use operations, authority rejection racing an event, independent provisioning despite later rejection, fresh invitation revocation/expiry/exhaustion/repeat-join, and uncertain finalization. Use real IAM eligibility for account/session cases; controlled stubs only where necessary to deterministically isolate outage, invariant and fault-injection behavior. Verify persisted rows, publication completion, membership roles and use counts via independent observations, not just returned results.
- [ ] Instrument representative SQL paths against PostgreSQL as specified (normal creation two writes, details/workspace/list one query, parsed preview at most one, malformed preview zero; no additional registry preflight; lock and fresh post-lock statements retained). Distinguish application SQL from transaction control and fixture queries. Review query shapes for unwanted materialization, repeated lookups and unnecessary round trips.
- [ ] Run all applicable backend and frontend gates, including configured concurrency, source checks, Modulith and schema freshness. If PostgreSQL/browser/CI are unavailable locally, record precisely which tests compile, which execute, and what remains mandatory for human verification. Resolve known failures rather than advance past them.
- [ ] Self-review complete feature branch against R1–R7 and T01–T21, including security boundaries, rollback and replay safety, compatibility, event delivery and deferred deletion. Publish phase patch and aggregate diff with ordered manifest and verification evidence.

**Agent checkpoint E:** Integrated implementation self-reviewed and locally verified as far as approved environment permits; no known substantive defect. This does not constitute aggregate human acceptance.

### Human gate 1 - Aggregate implementation acceptance

- [ ] Human applies/verifies ordered patches and reviews complete implementation against the approved specification. Run real PostgreSQL Integration/E2E including concurrency and query counts, CI and schema freshness on the integrated revision; supply results and feedback. Run applicable real deployment smoke/browser/manual scenarios or record which must be repeated at final gate. If there are blocking findings, address through focused reviewed follow-up checkpoints and revalidate.
- [ ] Human explicitly accepts behavior and implementation before any authoritative steady-state documentation reconciliation. A green local Unit run is not sufficient. No merge authorization at this gate.

## Phase F - Steady-state documentation reconciliation

**Requirements:** Document accepted R1–R7 and verified evidence. **Prerequisite:** human gate 1.

- [ ] Update existing ownership locations rather than duplicating task prose: `docs/architecture/transactions.md` for execution conveniences; `docs/architecture/persistence.md` for conditional insertion, member predicates and cache-aside sequencing; `docs/architecture/messaging.md` and `docs/stack/messaging.md` for event/lookup interaction; `docs/stack/security.md` and `docs/architecture/distributed-authorization.md` for authorization/attestation outcomes; `docs/architecture/frontend.md` for revised UI errors; `docs/internal/integration/phase-2-foundation.md` and relevant Phase 3 consumer contracts for integration assumptions. Search the complete docs tree (including overview, domain, developer and other dependent descriptions) for superseded rules and reconcile affected passages. Preserve historical approved task artifacts as traceability, not descriptions of the current system; add supersession references where needed.
- [ ] Update backlog P2.2e planning link/contract and P2.1e deletion deferral as agreed; do not mark the task complete yet. Update developer guidance only where necessary. Verify links, terminology, consistency, source encoding and diff; record phase self-review and publish documentation patch.

**Agent checkpoint F:** Authoritative documentation accurately reflects accepted behavior, not speculative guarantees. No unrelated cleanup or premature completion claim.

### Human gate 2 - Independent review, operational acceptance and merge

- [ ] Independent reviewer examines the complete current revision with approved specification, all affected call paths and test evidence. Resolve or explicitly justify findings, re-review and rerun affected checks; if behavior changes, repeat affected human acceptance and documentation reconciliation.
- [ ] Human runs disposable deployment smoke (`cd deploy && ./scripts/test-compose.sh`) on the integrated revision, plus representative changed workflows. Record tested revision, environment, commands, results and gaps. Any permitted smoke exception needs explicit justified human approval, alternative evidence and deferred verification per workflow.
- [ ] Human performs manual acceptance from the specification (including held-delivery first-use workflows or automated evidence where controlled manual fault injection is not possible), verifies UI/security/permissions and records outcomes. Required real database/CI/schema and applicable browser evidence must be complete; no implicit waiver.
- [ ] Human approves complete diff, independent review, validation and documentation. Mark P2.2e complete in a final focused backlog commit only after required gates pass; retain approved artifacts and acceptance record. Human authorizes merge into authoritative repository and, separately, local baseline merge. Until then keep branch unmerged.

## Planning checkpoint record

The first checkpoint contains only this plan and the proposed specification. Source inspection covered the existing shared `Result` and `Transactions`, `SpringTransactions` completion semantics, Group creation/read/access/invitation ports and jOOQ adapters, published Group authorization and HTTP mapping, frontend classifier, and repository task/workflow/test guidance. The design review identified two contract risks and incorporates their dispositions: (1) a missing marker must not escape through ordinary `GroupFailure`, so the write attempt has a separate typed error supercontract; (2) removal of universal admission must not bypass live membership or invitation validity, so lock/revalidation and capability checks remain and intermediate writes retain their old precondition until D. The remaining offline backend and real-database verification gaps are recorded in gate 0; no executable checks are claimed for this documentation-only patch. Pending human approval.

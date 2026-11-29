# P3.3 - Fixed-unit accounting: implementation plan

**Status:** Specification and plan approved on 2026-11-29; autonomous implementation authorized through human gate 1. Read with the [specification](specification.md), [Phase 3 accounting contract](../../integration/phase-3-foundation.md#p33-accounting-contract), [Phase 4 wire contract](../../integration/phase-4-foundation.md#wire-dtos) and [AI development workflow](../../../development/ai-development-workflow.md). Use human-gated implementation unless explicitly authorized to use the autonomous extension. The initial spec/contract patch is a design checkpoint, not a behavior change.

## Baseline and prerequisites

Start from the accepted `main` baseline including P4.4a/b (GitHub mirror commit `902e6fe22ae78318f3538e82ddccd21a2a92852a`, source tree `a369288c2b8ed70a537fbc4ffce8b5ba57653d16`) plus the approved specification/plan patch. Confirm the authoritative branch and actual tree before implementation. Read `AGENTS.md`, applicable engineering-quality/documentation skills, backend/frontend instructions, existing Finance module/result, accounting models, codecs, fixtures and tests. Restore the matching offline JDK/Maven and Node/npm toolchains and caches, verify archive/descriptor hashes and record exact versions. Do not change dependencies or generated code to work around an offline environment.

- [x] Human approves specification, plan, target contract and vector migration scope; explicitly authorizes autonomous execution through human gate 1. The owner directed restoration of P4.1’s original backlog line; P4.2a owns the small follow-up range-constraint migration.
- [x] Establish unchanged backend Unit and frontend full regression/build baseline using repository scripts (`cd src/backend/sharewise && ./mvnw -B -ntp -o -Punit-tests clean verify` with the isolated Maven cache as needed; `cd src/frontend && npm run lint`, `npm run typecheck`, `npm run test:typecheck`, `npm test -- --maxWorkers=2`, `npm run build`, `npm run build:static`, `npm run test:static-export`), with exact commands/results and environment gaps. Record actual test counts rather than assuming P4.4 historical counts. Verify Maven Unit includes module verification and select the normal repository Unit profile per [test guide](../../../development/tests.md).
- [x] Create task branch `task/p3.3-fixed-unit-accounting`; publish incremental patch/checkpoint and review report for each phase. Record predecessor/resulting trees, digest, commit message and replay validation. Do not push or merge without human authorization.

## Phase A - Pure Java monetary domain and calculation

**Commit:** `P3.3-A: Implement exact monetary values and deterministic split calculation`

- [x] Implement ACC-01–05 and SPL-01–05 in Finance-internal accounting; use explicit Java types, immutable values/collections, shared Result for expected outcomes, no unnecessary DI or framework dependence.
- [x] Add independent Java Unit tests T01–T04, covering exact general Money, checked narrowing, candidate vs accepted allocation, deterministic canonical UUID order, typed error precedence and all boundary behaviors. Keep this checkpoint standalone: use literal targeted Java tests; do not bind Java tests to the old version-1 corpus yet.
- [x] Implement pure revision value/codec as required by WIRE-03 for future API adapters, not root allocation or generated persistence mapping. Test T05 including zero versus entity positive. Keep existing group root `long` persistence/revision ownership unchanged.
- [x] Run backend Unit and module verification, focused review checklist; confirm no SQL/HTTP or dependencies added. Publish checkpoint.

## Phase B - Cross-language model and conformance corpus

**Commit:** `P3.3-B: Reconcile bounded expense values and shared accounting vectors`

- [x] Update TypeScript Money/ExpenseAmount and split candidate/result types; explicit lossless widening and fallible narrowing; keep current raw draft text, currency formatting, exact summation and response/command validation separation.
- [x] Adapt Finance domain models, draft/editor eligibility, metadata-only preview, allocation list/detail/review and sums to use the bounded constituent types and Money where appropriate. Replace oversized single-expense fixtures, but retain large aggregate Money tests. No UI redesign; make excessive amounts a normal localized validation outcome.
- [x] Update the shared mathematical corpus to version 2 and both test harnesses in the same checkpoint. Preserve cases, explicitly change obsolete expected outcomes, add max/first-invalid and nonconserving sums, exercise encoding failures and verify ordered outputs. Java consumes actual file from a deterministic Maven test resource/path, TS continues reading the same file. Assert corpus version and test cases; no duplicate data file.
- [x] Keep existing wire adapter temporarily compatible with the *current* fixture representation within the intermediate branch, mapping bounded domain amounts exactly. Final target contract is Phase C; do not merge intermediate checkpoints. Ensure executable intermediate tests pass with their existing wire expectations updated only where constituent limits changed.
- [x] Run Java Unit, frontend lint/types and affected/full Finance tests (T01–T04, T07). Confirm no silent narrowing or recalculation of stored allocations. Publish checkpoint.

## Phase C - Target REST consumer and revision representation

**Commit:** `P3.3-C: Adopt typed money DTOs and hexadecimal financial revisions`

- [x] Implement WIRE-01–04 across `finance-api`, codecs, `FinancialRevision`, fixtures, models and all tests. Numeric expense commands/read values, object aggregates without currency, canonical fixed-width hex revisions. Preserve literal decimal user-facing revision labels through a separate formatting method. Encode/decode revision in fixture arithmetic separately; no numeric arithmetic in frontend revision comparison.
- [x] Update scripted HTTP payloads, query tests and fixture simulations, including historical bounds, corrections/removals, stale and uncertain outcomes and post-commit acknowledgment. Reject superseded wire forms rather than maintaining dual decoding. Verify local-only preview harness compatibility if available, without merging it. No provider controllers, migration or live endpoint introduced.
- [x] Add independent literal wire assertions T05–T07; test max/min, unsafe/invalid numbers, malformed nested Money objects, huge signed decimal aggregates, hex ordering and canonicalization, group/key/revision correlation, all affected routes and field feedback. Preserve the fail-fast consumer precondition and no redundant business validation policies.
- [x] Full backend Unit, frontend lint, both type checks, full Vitest, production/static builds and static-export serving verification. Inspect source/static output for fixture-only leakage. Review complete implementation against all requirements, record findings/fixes and publish checkpoint/aggregate diff.

## Human gate 1 - Aggregate implementation acceptance

- [ ] Human reviews all increments, CI, mock-backed UI paths (create/correct max and too-high amount, equal/fixed previews, balance/decimal revision labels), and any additional findings. Verify prior P4.4 behavior is preserved apart from agreed representations and bounds. If browser cannot run in the hosted container, explicitly record alternative evidence and human execution.
- [ ] No real Finance providers exist in the baseline. Meaningful live Finance smoke cannot be claimed; human explicitly approves a justified exception if applicable, with deferred P4.4c verification per workflow section 6. Run unaffected local deployment smoke where meaningful; distinguish unavailable from passing. This does not waive later provider SQL/HTTP and live integration obligations.

## Phase D - Documentation reconciliation and final review

**Commit:** `P3.3-D: Reconcile accounting and Finance wire contract documentation`

- [ ] Reconcile proposed contract notes, actual type/API names, vector version/count and test evidence in both foundations, frontend development guide, backlog and task docs. Keep earlier P4.4 checkpoint evidence historical; link the superseding P3.3 contract. Check links/anchors, wire examples and all dependent provider tasks. Mark target consumer/Java status only after behavior accepted. Keep P3.3 unchecked until final authorization.
- [ ] Self-review with repository checklist; verify docs and exact patch replay. Obtain independent review of entire current MR; resolve findings, revalidate affected paths, repeat acceptance when behavior changes.
- [ ] Human authorizes merge after evidence review. Only then mark P3.3 complete in a final backlog commit. P4.1–P4.3/P4.4c and P3.4 remain open; no actual merge by the agent without explicit authorization.

## Checkpoint evidence template

For each phase record the exact input/output tree, patch digest in the external ordered manifest, tools and commands, test counts and failures, self-review findings/resolutions, scope decisions and outstanding human gates. For doc-only initial checkpoint, inspect links, source/contract consistency and patch replay; no executable change or test run is claimed. Provider integration evidence belongs to the provider tasks, not to this pure/consumer branch.

### Checkpoint A — Java accounting and revision codec

- Baseline verified against source tree `a369288c2b8ed70a537fbc4ffce8b5ba57653d16` plus spec/approved scope correction; SHA-256 checks for vendor/dependency archives and all descriptors passed. JDK 25.0.5.1+2, Maven 3.10.0, Node 24.22.3/npm 11.19.1. Isolated Maven `mvn -B -ntp -o -Dmaven.repo.local=<cache> -DtestParallelism=2 -Punit-tests clean verify`: baseline 559 tests; frontend offline npm restore, lint, both type checks, 588 tests in 36 files (`--maxWorkers=2`), production/static builds and static-serving probe all passed. Four existing ESLint unused-parameter warnings and jsdom canvas diagnostic, no errors.
- Implemented Finance-internal immutable Money/Currency/ExpenseAmount, typed candidate/accepted allocations, sealed split configuration, Result-based calculator and independent group revision value/API codec. Used checked stored long conversion and fallible input narrowing; fixed sums are exact Money. No DB, HTTP, allocator, generated code or dependency changes.
- Self-review: confirmed UUID lexical ordering rather than UUID signed comparator, explicit zero shares, immutable result lists, typed failure precedence and exact long-to-int conversion. Currency mismatch is an assertion; Java Currency has only EUR, so no second supported currency to exercise; TS exercises mismatch separately. Pure hex codec rejects noncanonical tokens and keeps entity positivity separate. Module boundaries reuse existing shared::result dependency. No additional actionable defects.
- Phase A Unit/module gate: same offline Maven command passed 567 tests (8 new); no Integration/E2E execution, not required for pure domain. Exact replay in ordered external manifest.

### Checkpoint B — Cross-language monetary domain

- Added distinct immutable TS ExpenseAmount and AllocationCandidate, widened accepted constituents explicitly for exact Money arithmetic and metadata-only previews. Preserved intermediate decimal-string wire representation until C. Constituent response bounds are representation checks, not conservation checks. Field hints show the maximum EUR 21,474,836.47; excessive total/share remain editable with no dispatch.
- Migrated shared corpus to version 2 (29 cases), preserving malformed candidates and obsolete int8-limit rejection evidence, adding max/first-invalid cases and a valid-constituent sum exceeding int4. Java dynamic tests read the actual shared JSON via Maven’s `basedir`; TS reads the same file.
- Self-review: initial test typecheck exposed a correction test passing bounded persisted amounts as unbounded command candidates; explicitly widened total and allocations. Replaced an oversized constituent fixture with a scripted exact aggregate projection above int8. Narrowed the vector harness catch to textual conversion rather than swallowing calculator defects; both harnesses check canonical UUIDs at textual conversion. No changed dependency descriptors.
- Java offline Unit/module gate: 596 passed (29 shared cases). Frontend lint (four pre-existing warnings), both type checks and all 140 Finance tests (59 guarded route tests) passed; final test-only harness revision reran test typecheck and all 49 arithmetic/vector tests successfully. Exact replay in external manifest.

### Checkpoint C — Target wire representation

- Migrated all eight Finance consumer operations, fixture state and scripted responses to integer constituent fields, nested Money DTOs without currency, and canonical hexadecimal revision tokens. The existing transport and paths remain unchanged; decimal labels use explicit formatting and fixture arithmetic decodes/encodes separately. No dual decoding, live provider, schema or dependency changes.
- Added literal wire boundary, malformed DTO, obsolete representation and high-coordinate query/body tests, and an additional guarded correction test for excessive/maximal amount. Retained existing admission, session, uncertain-write and acknowledgment tests. Self-review identified that TS split results were readonly only at compile time; froze successful allocation arrays and records and verified this against shared vectors and permutations. Reviewed consumer-local identity assertions and provider-owned semantic invariants; no added conservation checks in decoding. Verified no remaining decimal wire assumptions in production revision comparisons/labels or obsolete flat balance fields outside negative tests.
- Offline Maven Unit/module verification: 596 tests passed. Frontend lint (four pre-existing unused-parameter warnings), both type checks, full Vitest (626 passed in 36 files, including 172 Finance tests), production/static builds and disposable static serving passed. Added the correction-boundary regression after the full test process started; separate targeted run passed (627 distinct frontend tests verified across the two runs, 173 Finance including 60 guarded routes). The isolated preview copy also passed application/test typechecks and both preview transport tests with the final correction test present. No full-suite rerun after the additional test-only change. Existing jsdom canvas diagnostic remains nonblocking.
- Existing temporary preview patch applies with its historical machine-specific node_modules symlink excluded; verified in a disposable copy using the restored toolchain. Preview not in branch; no browser geometry/manual acceptance claimed. Scanned production source and built static assets for fixture/preview markers, none found. Docker unavailable, and the source baseline has no actual Finance REST provider. No deployed Compose/DB/HTTP provider tests performed; human mock-preview acceptance and explicit live/local smoke exception remain open at gate 1. P4.2a retains follow-up migration ownership; P4.3 owns exact SQL aggregation and live integration remains P4.4c.
- Exact patch replay and aggregate tree verification recorded in ordered external manifest. Phase D and both human gates remain open.

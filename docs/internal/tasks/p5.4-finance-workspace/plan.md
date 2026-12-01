# P5.4 implementation plan

**Status:** Specification and plan approved by the task owner on 2026-12-01. Autonomous implementation is authorized for A1 and A2 only, with incremental self-reviewed patches and aggregate human review at the A/B boundary. The owner authorized local patch-based execution from the published A0 patch without upstream synchronization in this isolated workspace. Unit B and merge authorization remain human-gated. Checked implementation items indicate agent-verified work; acceptance and provider coordination remain separate gates.

## Baseline and execution protocol

The supplied archive identifies upstream snapshot `6a3ea458c021453d2d7274fd1bf473800dfa8725` (ZIP comment). The earlier offline baseline validation in this task verified both dependency archives and manifest checksums, restored the supplied executable modes, and passed 623 backend Unit tests and 646 frontend tests (36 files), lint, application/test typechecks, production/static builds and static-export verification. The supplied toolchains were Temurin 25.0.5.1+2, Maven 3.10.0, Node 24.22.3 and npm 11.19.1. The previous workspace was temporary; reproduce from the exact source archive and accepted patches rather than assume it survives. Those results are historical baseline evidence, not fresh checks of later increments. PostgreSQL, actual ingress, deployment smoke and browser acceptance were not established by that run.

- [x] Task owner approved the specification, plan and contract direction; A0 is committed locally and published as a reproducible patch under the authorized isolated-workspace exception.
- [ ] Review the P5.0 amendment with P4.3a/P5.1c and fixture owners; integrate approved artifacts into the authoritative task branch at the A/B gate.
- [x] Before executable work, reconstruct the approved source tree and isolated environment using the [offline handoff guide](../../../development.md#portable-offline-dependency-handoff); verify archive/toolchain/dependency descriptor checksums, strict offline restoration and unchanged baseline checks. Record actual source/tree, versions, commands, results and environment limitations. Do not silently substitute system dependencies.

For each increment, read the root and frontend `AGENTS.md`, applicable [engineering-quality](../../../../.agents/skills/engineering-quality/SKILL.md) and [documentation](../../../../.agents/skills/documentation/SKILL.md) skills and relevant installed Next.js documentation. Work on one task branch from the current approved baseline. Review affected call paths and the full diff using the [review checklist](../../../../.agents/skills/engineering-quality/references/review-checklist.md). Run targeted tests during development; before closing an executable frontend phase run `npm run lint`, `npm run typecheck`, `npm run test:typecheck`, `npm test`, `npm run build`, `npm run build:static`, and `npm run test:static-export` from `src/frontend`. Use the supplied npm cache and `npm ci --offline --include=optional --no-audit --no-fund`. Run backend Unit baseline/regression from `src/backend/sharewise` with supplied Maven (`mvn -B -ntp -o -Dmaven.repo.local="$MAVEN_REPO" -Punit-tests -DtestParallelism=16 clean verify`); confirm actual CI settings. These are not database tests. Use actual provider Integration/E2E profiles and deployed checks at integration. For every patch run `git diff --check`, review relative links and contract consistency, and verify clean replay against its immediate predecessor. Record commit/tree, patch SHA-256, commands, check outcomes, findings/disposition, and unresolved limitations in phase evidence. Publish each incremental patch and self-review record before beginning the next delegated phase. Stop at the aggregate A/B gate or any unresolved material issue; no phase is authorized just because it builds.

### Reconstructed baseline evidence (2026-12-01)

- Source ZIP `6a3ea458c021453d2d7274fd1bf473800dfa8725`: all 1,097 file blobs and executable modes verified against Git baseline tree `0b679209cc40b98f5152e936ea5d431a695dac24` (Git normalizes `mvnw.cmd` to LF in its blob according to `.gitattributes`). A0 planning patch SHA-256 `67a7237dcb48e53deb1af2c5300ed803602db6234a39538bdb2656bde1e35727` replayed to tree `8e4f346532a09eb260c50423714005fd627cfe09`. No upstream synchronization performed; P5.0 provider coordination remains open.
- Both supplied cache archive SHA-256 values, vendor toolchain archive hashes and dependency descriptor checksums passed. Supplied Node 24.22.3/npm 11.19.1, JDK 25.0.5.1+2 and Maven 3.10.0; strict offline `npm ci` and Maven Unit `clean verify` as above succeeded. All 623 backend Unit tests and 646 frontend tests (36 files), lint (four pre-existing unused-parameter warnings), both TypeScript checks, production/static builds and static-export verifier passed on the unchanged executable baseline. No separate network namespace, PostgreSQL, actual ingress or human browser acceptance.

## Merge unit A – Planning and preparation

### A0 – Shared contract amendment and task planning

**Requirements:** S-01–03, AR-01/02. **Prerequisite:** architecture discussion agreed.

- [ ] Review this specification and plan, P5.0 follow-up, P4/P5 foundation and domain/backlog amendments. Confirm `ChangeMetadata` and nested entity revision, subject-specific compact journal shapes, specialized history endpoints and not-found semantics. Agree ownership: P5.1c implements the revised Expense/Settlement reads and journal migration with P4.3a, P5.2 balance wire unchanged, P5.3 lifecycle unchanged. Coordinate compatible deployment of breaking read shapes and shared literal DTO/error fixtures before dependent provider/consumer work. P4 contract remains valid for preparation; no implementation or schema change in this planning patch.
- [x] Verify documentation diff, links, compatibility and consistency across shared handoffs. Task owner approves specification, plan and contract direction; approval recorded in this checkpoint. Cross-team review remains open above.

### A1 – Remove cross-request mutation acknowledgment state

**Requirements:** PRE-01, T01. **Prerequisite:** A0 approval and reproducible baseline.

- [x] Trace existing mutation and resource call paths (including Expense create/edit/remove, Balances, History, draft guards and navigation). Remove retained acknowledgment context, watermark predicates, acknowledgment-related recovery routes/redirects and dead helpers/tests. Keep adapter request/response correlation and transient success feedback independent of subsequent projections.
- [x] Reconcile post-command paths using authoritative view reload or navigation to acknowledged logical identity; retain normal not-found, conflict, actor-lag and uncertain-outcome behavior, no optimistic balance or auto-replay. Ensure late completions cannot affect replaced group/session/view; no hidden replacement watermark.
- [x] Update existing tests to assert authoritative reload and correlation without cross-request validation. Cover malformed acknowledgment, stale/removed entity, late responses, exclusive submission and group/session lifecycle. Run full frontend regression and static-export checks; inspect complete diff. No new features or revised P5 DTOs.

**Gate A1:** Agent self-reviews behavior-preserving refactoring and regression evidence, publishes a reproducible incremental patch, and proceeds to A2 only when the checkpoint passes. Human review is aggregated at the A/B boundary.

**A1 agent checkpoint (2026-12-01; human acceptance pending):** Remove retained acknowledgment versions and ledger predicates, render ordinary not-found without redirection, retain operation-local correlation and scoped presentation-only success feedback. The success notice contains only destination and text, is discarded on unrelated navigation and cannot participate in reads. The obsolete ledger wrapper and duplicated hidden heading are consolidated. Self-review identified the risk of a notice reappearing on a later visit to an abandoned destination; the workspace discards it on intervening route changes and a regression exercises that case. Two former watermark tests assert ordinary rendering, and regressions cover deletion after correction and abandoned feedback. Existing conflict/unknown-outcome, exclusive submission, denial, group/session and cancellation tests remain intact. The first targeted run (61/62) failed an existing duplicate-key assertion during concurrent baseline builds; the complete subsequent regression passed that assertion and all 648 tests in 36 files. All seven frontend checks listed above exited 0 (lint retained four baseline warnings; jsdom Canvas warning remains); backend source and contract unchanged, fresh 623-test Unit baseline passed. No live provider/deployment/browser acceptance. Full diff/checklist review and whitespace check complete; exact replay and digest in the published checkpoint manifest. Steady-state documentation reconciliation follows aggregate human acceptance per the autonomous workflow.

### A2 – Group workspace header and member presentation

**Requirements:** PRE-02/03, T02. **Prerequisite:** A1 agent-verified checkpoint.

- [x] Inspect existing Group layout, application shell/header, aside/Drawer, description and identity components. Move contextual group info toggle and single description to workspace header; retain desktop aside and mobile Drawer, accessible toggle and focus behavior, layout breakpoints and current navigation. Implement conditional text expansion with correct truncation/resizing and group/session reset; avoid duplicated description and application-level group controls.
- [x] Remove non-admin MEMBER pills, align compact ADMIN pill with secondary identifier in member list. Preserve roles and member actions; avoid unrelated global identity presentation changes.
- [x] Add responsive component tests and run permission/navigation regressions and Group/Finance independent-error checks.
- [ ] Inspect real hydrated browser for desktop/intermediate/mobile, long names/descriptions, theme modes and keyboard/focus. Browser navigation is blocked in the agent environment; human review remains required at the aggregate gate.
- [ ] After aggregate human acceptance of implementation behavior, reconcile `docs/architecture/frontend.md`, `docs/development/frontend.md` and design guidance; P4 task artifacts remain historical evidence with explicit supersession where necessary. Follow the autonomous workflow’s acceptance-before-reconciliation order.
- [x] Full frontend regression and agent self-review of the complete preparation diff.

**A2 agent checkpoint (2026-12-01; human acceptance pending):** Central workspace header owns the single description and contextual information trigger; shell owns wide aside and narrow Drawer disclosure, resets with workspace/group/session lifetime, and keeps desktop aside open by default. Long descriptions clamp to three lines, preserve line breaks and recalculate on resize/font changes. Member roles remain accessible; only administrators have a visible compact badge next to the secondary identifier, with other identity consumers unchanged. Self-review: P2, an exiting Drawer can retain a connected but unusable focus origin; restore to the workspace trigger or main region instead (desktop and mobile confirmation focus regressions pass). P2, the trigger ref exposed through the context object caused React Compiler lint violations; register the trigger through a callback ref and destructure the controls, with no rule suppression. P3, checking the expanded description against its expanded height would hide Show less; measure against the collapsed line budget and cover expansion, collapse, resize and replacement. P3, the Drawer accessibility assertion initially assumed the dialog itself carried the controlled ID; assert the actual containing element and its dialog. Four new tests and updated role/route regressions pass; group switching resets desktop visibility, existing collision, permission, cancellation and independent Finance-error tests remain green. All seven frontend checks listed above exited 0 on the final executable tree, 652 tests in 37 files (four baseline lint warnings and jsdom Canvas warning). The initial targeted run had one incorrect Drawer ID assertion; the intermediate lint run found the ref violation; the final run resolves both. Backend source, package descriptors, P4 wire contract and original mock artifact unchanged; 623-test Unit baseline is applicable to the unchanged backend. Chromium 144 launched, but local preview navigation returned `net::ERR_BLOCKED_BY_ADMINISTRATOR`; no real-browser geometry, theme or hydrated focus acceptance or screenshots are claimed. The isolated preview-only mock patch adds a multiline long description and long member name, applies cleanly, and is not in the feature tree. Independent review, human acceptance, P5.0 coordination, smoke or human-approved exception, and authoritative documentation reconciliation remain open. The patch manifest records exact predecessor/result trees and digests. No unit B implementation or merge authorization.

**Gate A merge:** A1/A2 complete and human-approved, independent review resolved, P5.0 follow-up approved, disposable Compose smoke against integrated revision or explicit human-approved documented exception (WIP providers may require mock-backed alternative), and human acceptance of responsive layout and unchanged Expense workflows. Mark only preparation and contract follow-up complete. Publish complete review patch; user authorizes merge into authoritative baseline. Record the merged commit and obtain exact updated source. Do not begin B before this gate, even if fixture tests pass.

## Merge unit B – P5.4 functionality

### B1 – Revised Finance read contracts and modular timeline

**Requirements:** AR-01–03, HIS-01, T03/T05. **Prerequisite:** merged A; approved P5 provider/consumer fixtures and exact error contracts.

- [ ] Define shared `ChangeMetadata`, updated Expense/Settlement models, specialized history calls, strict discriminated codecs and typed response correlation; migrate all consumers of entity revision to `change.revision`, leave command/ack/Snapshot tokens unchanged. Use exact types, shared identity resolution including authors, timestamp localization, same authenticated transport. Adopt one P5 read shape; update fixtures together, not a production fallback. Add Expense ledger/detail modification metadata.
- [ ] Introduce typed subject renderer registry and presentation-only timeline with shared shell/actions, reusable by route-owned resources. Implement exact compact Expense, Settlement and lifecycle payload presentation; derive previous lifecycle state from ordered group history. No dynamic registration, unchecked dispatch or per-entry requests. Expose navigation actions only when their target routes are implemented; enable Settlement detail/form actions in B4. Keep general subject-filter UI deferred.
- [ ] Add shared literal REST examples/tests for all history shapes and provenance, group/key/bound correlation, malformed cases and exact values. Coordinate actual fixtures with P4.3a/P5.1c; provider conformance remains open until live checks. Preserve P4 user-facing behavior except agreed metadata/history rendering changes. Full regression.

**Gate B1:** Human reviews contract migration and shared presentation; no need to wait for live backend to review fixtures.

### B2 – Historical workspace and Expense-specific history

**Requirements:** NAV-01–04, HIS-01/02, AR-03, T04/T05. **Prerequisite:** B1.

- [ ] Extend existing static route helpers/`FinancialReadContext` with URL-owned optional bound; propagate across current financial read routes and breadcrumbs. Validate keys/bounds and explicit-head mode; guard direct historical mutation routes and all financial command dispatch. Preserve current membership, authorization and draft handling. Update static-export checks.
- [ ] Make journal actions the only revision selection UI. Provide initial-state entry, shared historical notice and Back to current/Show in history navigation with focus. Resolve exact group revision timestamp through bounded general journal, reuse matching data, scope and cancel metadata requests. Do not infer date from entity or retain a head watermark.
- [ ] Load Expense-specific history through specialized endpoint at detail's resolved group revision; reuse timeline with independent resource state. Provide standalone entity history through `/history` with logical key, including removed entity and typed before-creation not-found. Test deep links, malformed/future bounds, browser navigation, revision zero, metadata failures, race/supersession, correction/removal and earlier/current state; no mutations in historical mode. Full regression and responsive review.

**Gate B2:** Human reviews shared navigation and history functionality before lifecycle or Settlement UI.

### B3 – Financial lifecycle

**Requirements:** LIFE-01/02, NAV-04, T06. **Prerequisite:** B2 and approved P5.3 contracts/fixtures.

- [ ] Centralize presentation capability policy for current active actor and administrator, explicit historical mode and lifecycle. Add shared header indicator/menu, close/reopen confirmations, permanent archive confirmation and contextual recovery. Load current authoritative head/state for commands; correlate exact successor including zero. Keep Open and Closed Settlement writes allowed, Expense writes Open-only, Archive all financial writes forbidden. Group management unaffected.
- [ ] Cover role/actor/lifecycle matrix, stale head, unsettled balances including former actors, authority failure, malformed success, uncertain outcome, refresh and no automatic replay. Use server authority and exact balance projection. Full regression and browser review.

**Gate B3:** Human reviews lifecycle functionality and failure UX.

### B4 – Settlement vertical

**Requirements:** SET-01–04, HIS-02, T07. **Prerequisite:** B2/B3 and approved P5.1b/c fixtures.

- [ ] Implement ledger using existing Expense row/layout primitives, actor display-name search, amount and provenance; add Settlement detail, overflow actions, original reporter/creation timestamp from specialized history aligned to detail snapshot. Expose standalone history of removed records and history-driven historical view via the shared timeline. No duplicate event presentation or accounting engine.
- [ ] Implement static routes and navigation for list/detail/create/edit; single-page direction-based form with existing autocomplete, all retained distinct counterparties, former-actor presentation, exact bounded amount and immutable parties on correction. Reuse typed transport, capability policy, draft/conflict/uncertainty handling and removal confirmation. Add contextual Balances navigation without pairwise obligation claims.
- [ ] Test all flows with injected fetch, search, eligibility, direct links, historical guards, no replay, unchanged balances presentation and exact money/revisions. Verify responsive table layout and forms, long/colliding names, accessible interactions and themes. Full frontend checks and self-review.

**Gate B4:** Human reviews Settlement functionality; no optional balance-assisted input or general History subject tabs in this merge scope.

### B5 – Documentation and mock-backed acceptance

**Requirements:** S-02/03, T01–07. **Prerequisite:** B1–B4 reviewed.

- [ ] Reconcile implemented frontend architecture/developer guidance, navigation/design descriptions and task references; retain distinction between provider target and implemented behavior. Audit all changed contracts/links and full diff. Run complete frontend suite and builds; confirm production tree contains no mock bypass or credentials.
- [ ] Create disposable testing branch from exact feature revision. Apply/rebase the supplied `sharewise-3b1f5d2` temporary mock patch there only, extend revision-aware REST fixtures for P5 and verify realistic histories, former actors, balances, lifecycle, stale/uncertain operations. Never apply or merge mock branch to feature or baseline. Use a separate worktree where practical; publish testing patch independently if required. Test real browser manually at desktop/intermediate/mobile and keyboard/themes. Record results with exact tested revision and mock patch identity. Mock-backed acceptance is not provider acceptance.
- [ ] Independent full-diff review and human acceptance of mock-backed frontend; resolve findings, rerun affected tests. If the feature increment is merged before live integration, explicitly document smoke exception if applicable and keep P5.4d open; human alone authorizes merge. No production mock fallback.

### B6 – P5.4d integrated acceptance

**Requirements:** T08, P5 shared integration scenarios. **Prerequisite:** compatible P4/P5 providers, migrated schema/jOOQ, complete Settlement-aware balances, P4.4c harness and reviewed frontend.

- [ ] Coordinate real provider Unit/Integration/E2E and committed PostgreSQL checks for provenance and exact immutable journal joins, specialized histories, authorization, transactions, locks, stale revisions, no resurrection, exact aggregate/zero-sum and archived state. Verify fresh reads after successful mutations reflect commit or later across relevant projections. Verify shared DTO/error fixture conformance, no mixed incompatible deployment.
- [ ] Run `cd deploy && ./scripts/test-compose.sh` against the integrated revision; extend representative changed workflows as needed. Human multi-account acceptance: create/correct/remove expenses, historical zero/intermediate/current, record/correct/remove transfers including departed counterparties, close/reopen, settle to zero, archive and historical reconstruction, denial and conflict paths through actual ingress. Record environment, commands, revision, results and limitations. Any unavailable smoke requires explicit human exception; mock-only acceptance does not complete P5.4d.
- [ ] Independent review of final integrated diff/evidence, address findings, reconcile docs and mark accepted backlog entries only after human acceptance. Final merge authorization is human-owned.

## Deferred follow-ups

Balance-assisted counterparty filtering/prefill may use existing `/actors` and `/balances` only: suggest opposite net positions and editable minimum magnitude, allow all valid counterparties/amounts, and degrade to ordinary input if balance retrieval fails. No authoritative matching or new API. General History subject filtering may derive a subset from the loaded journal without re-fetching; retain full context for lifecycle transition labels. These require separate scope/approval and are not dependencies of A or B.

## Evidence record

Record each checkpoint here or in linked task-local evidence: predecessor/result revision/tree, patch digest, tests/commands and exits, self-review findings/dispositions, manual/independent-review results, gate decision and outstanding provider/environment gaps. Planning approval, baseline validation, executable verification and human acceptance are distinct records. A0–A2 are agent checkpoints only; aggregate human acceptance and the subsequent final review and merge remain open.

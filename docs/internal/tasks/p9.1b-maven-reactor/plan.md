# P9.1b - Implementation plan

**Status:** Specification and plan approved; autonomous implementation authorized for Phases A-F. Follows the [AI development workflow](../../../development/ai-development-workflow.md) and its autonomous extension.

## Baseline and authorization

The source archive `min-favs-sharewise-main-1217.zip` identifies upstream revision `5e422f5ee5ee049c5f0c8064d22633cd1126fc9e` in its ZIP metadata. The reconstructed local baseline is commit `419bdfbcb727236047ce625d46419878355c6e43`, tree `a25472c37ab066a2c4b4677ae730bbd930204ee6`, on `main`. Work on `task/p9.1b-maven-reactor`; preserve the source baseline and verify source-tree identities on integration/recovery. The reconstructed history is not upstream Git history.

The maintainer agreed to the target direction: package identity preservation, client library separation with the actual remote adapters deferred to P9.2b, independently testable composition boundaries without premature production standalone hosts, and a small number of cohesive technical artifacts. The maintainer explicitly selected the autonomous implementation extension and requested one aggregate planning patch for specification and plan. On 2026-12-17 the maintainer approved the specification and plan and explicitly confirmed H0, permitting local patch-based execution before upstream application, treating P9.0 as approved, and deferring unavailable PostgreSQL Integration/E2E, codegen and related provider checks to H2 where not implementation prerequisites.

- [x] Onboard against supplied source, `AGENTS.md`, the repository-local skills, development workflow and relevant integration contracts; validate the unchanged baseline.
- [x] **Human gate H0:** Approve this specification and plan together, confirm the applicable P9.0 shared foundation, record the P9.1a reference state and explicitly authorize local patch-based autonomous execution before upstream application if desired. Approved task artifacts must otherwise be committed and pushed to the authoritative task branch before dependent implementation. The scope of the proposed exception is Phases A-F, not aggregate acceptance, documentation reconciliation, independent review or merge. Record the approval and verified predecessor tree before Phase A.
The verified planning predecessor is tree `93ab62b4dc815cbeb91c7faa39ba137bc68aae66` (local commit `ae67c84579c70d3017e386cdeccffd01bb91ed2b`). P9.1a's separate reference workload and performance evidence were not supplied; preserve the exact original revision and configuration and require the reference evidence and cross-task coordination at H2.

- [ ] Coordinate parallel changes with P9.1a, P9.2b, P9.2a and P9.3 owners. Preserve the exact pre-reactor source, runtime configuration and P9.1a performance reference; do not overwrite or claim to have generated the reference workload or measurements. Capture reference evidence before runtime changes; incomplete reference measurements/real-provider evidence remain explicit acceptance obligations, not a license to change behavior.

### Unchanged baseline evidence (2026-12-17)

Both selective Linux x86-64 dependency bundles matched their supplied SHA-256 files; all three toolchain archives and all four selected project dependency descriptors matched the manifests. The environment used supplied Temurin 25.0.5.1+2, Maven 3.10.0, Node.js 24.23.0 and npm 11.21.3 in isolated tool and cache directories, not system SDKs or global caches. The workspace activation script and raw logs are outside the repository. Maven/npm resolution was strictly offline; this is not proof of complete independent network isolation for arbitrary build scripts.

| Check | Result |
| --- | --- |
| `mvn -B -ntp -o "-Dmaven.repo.local=$MAVEN_REPO" -Punit-tests -DtestParallelism=16 clean verify` | Compilation (including database test sources) passed. Initial Unit execution had 76 Mockito initialization errors because JVM self-attachment is unavailable in this sandbox. |
| Same invocation with `"-DargLine=-javaagent:$MAVEN_REPO/org/mockito/mockito-core/5.24.0/mockito-core-5.24.0.jar"` | 925 tests, zero failures/errors/skips; architecture tests and Boot packaging passed. No POM/source change. |
| `npm ci --offline --include=optional --no-audit --no-fund` | 448 packages installed. |
| `npm run lint`, `npm run typecheck`, `npm run test:typecheck` | Passed; four existing unused-parameter lint warnings. |
| `npm test` | 736 passed, 6 failed out of 742; all six are axe `label-content-name-mismatch` findings involving the Finance lifecycle control (five) and Group directory link (one). |
| `npm test -- tests/groups/groups-pages.test.tsx tests/finance/finance-pages.test.tsx` | Reproduced the same six failures (168 passed out of 174). |
| `npm run build`, `npm run test:static-export` | Both passed. |
| `python3 scripts/ci/check-source-encoding.py`, `python3 scripts/ci/check-script-modes.py`, `git diff --check` | Passed; Git working tree clean after verification. |
| `python3 -m unittest discover -s scripts/ci/tests -p 'test_*.py' -v`, `bash scripts/test-offline-handoff.sh`, `sh scripts/ci/test-construct-image-version.sh` | 39 Python tests, handoff orchestration tests and 47 image-version cases passed. |
| Real PostgreSQL Integration/E2E, actual jOOQ regeneration, production Compose and live frontend-client acceptance | Not executed: no suitable PostgreSQL 18 server, generator-plugin cache or Docker/Compose environment supplied. Must run at the applicable external/human gates. |

The accessibility failures predate this task. Record their disposition with the maintainer and relevant frontend task owner; do not change unrelated functionality or disable tests to obtain a green baseline. A backend regression must be addressed in this task. These baseline checks do not constitute P9.1a's performance reference or acceptance of prior tasks.

## Autonomous execution and checkpoints

After H0, carry out the ordered phases independently, following the [autonomous implementation extension](../../../development/ai-development-workflow.md#autonomous-implementation-extension). Within the authorized scope, checked implementation items denote agent-verified checkpoints, not human acceptance. For every phase, including review fixes:

1. Reread the complete [engineering-quality skill](../../../../.agents/skills/engineering-quality/SKILL.md) and applicable [documentation skill](../../../../.agents/skills/documentation/SKILL.md); inspect affected implementations and prerequisite state.
2. Implement the phase and its focused tests; maintain a coherent compilable reactor and an unchanged-runtime modulith. Avoid unrelated restructuring, speculative infrastructure, package/API changes that weaken module boundaries, and silent changes to persisted contracts.
3. Execute the strongest applicable checks, including CI parallelism and compilation of unavailable database tests, and review the complete phase diff and affected paths against the specification and [review checklist](../../../../.agents/skills/engineering-quality/references/review-checklist.md). Fix findings, rerun affected checks and record findings/resolutions and residual verification gaps in this plan or linked handover. Never close a known substantive defect as successful.
4. Commit the coherent phase with its plan update. Publish a binary-capable incremental patch relative to the preceding checkpoint, with intended commit message, predecessor/resulting Git tree IDs and SHA-256 digest; verify clean replay and resulting tree in a disposable index/checkout. Maintain the ordered handoff manifest. Make the patch and phase report available before starting the next phase; continue without intermediate approval only inside the authorized scope and active turn. See [autonomous patch exchange](../../../development/chatgpt-development-workflow.md#autonomous-patch-exchange-and-recovery).

Stop for material scope/API/architecture or compatibility changes, blocking defects, authoritative integration prerequisites or missing required generated artifacts. An unrelated phase may continue only if it is independently valid and within the approved plan. If upstream changes the tree, reconcile and reverify before producing another patch.

### Verification strategy

Use strict offline Maven with the isolated cache, from the reactor root, for focused tests and `-Punit-tests -DtestParallelism=16 verify` at each substantial checkpoint; execute clean verification at aggregate acceptance. Reuse the local-only Mockito agent argument if needed. Run full Unit across the reactor even when a particular phase only moves classes. Retain the root commands `-Punit-tests clean verify`, `-Pintegration-tests clean verify` and `-Pe2e-tests clean verify`; verify targeted `-pl <module> -am` runs and selector behavior without obscuring missing tests (the final selector paths are documented once established). Enumerate baseline Surefire/Failsafe tests and target test identities, including fixture and parameterized cases; explain intentional moves or equivalent replacements.

Compile all tests offline. Where actual PostgreSQL 18 is unavailable, real Integration/E2E execution is a required external check at H2, subject to H0 approving that deferral for the intermediate checkpoints. It is not a waiver. The real metadata freshness check is similarly required at H2 when only file location changes and no schema or metadata-content change is needed; if code generation becomes a prerequisite, stop at H1 before dependent work rather than hand-editing generated sources or disabling freshness checks. Verify existing migration hashes, event records and listener IDs throughout. Use code inspection, codec tests, real aggregate and restricted Spring composition tests, source/script checks and artifact/dependency inspections as appropriate; no single technique proves live integration.

Run source encoding, script mode, `git diff --check`, affected CI/packaging tooling tests and the offline handoff orchestration suite. Verify ordinary and static frontend builds, lint, both typechecks and Vitest where applicable at aggregate acceptance; compare to the baseline and record any differences. Real ingress, smoke and manual acceptance remain human-run requirements. A failed or unexecuted deployment smoke is not a pass.

The original Maven cache is verified for the original POMs. A reactor changes descriptor identity even if dependency versions are held constant. During intermediate phases, resolve strictly offline with the supplied working cache where possible, record that the old descriptor manifest is no longer applicable and do not claim new handoff verification against it. Do not edit the manifest/checksum to bypass verification. If the reactor requires unavailable artifacts, publish the reviewed prerequisite patch and stop at H1 for a matching refreshed handoff. In all cases require a fresh, descriptor-complete Maven handoff against the final reactor at H2; coordinate its generation with the maintainer. The npm-only bundle remains separately reusable if its descriptors are unchanged.

## Phase A - Reactor skeleton and unchanged executable

**Covers:** D1, D4-D5; P91B-T01, T07, T09-T11 (initial topology and tooling baseline).

- [x] Establish parent/aggregator POM and `hosts/modulith` executable child; migrate the entire functioning application and its tests/resources intact first. Retain the Maven wrapper at the reactor root; ensure plugin management/defaults, Java version, Spring dependency management, suite selectors and Boot packaging retain their existing behavior. Do not activate Boot repackaging or database/generator plugins for every library child.
- [x] Establish pre-move inventories for tests, compiled classes, public/named interfaces, migration paths/checksums, generated metadata and persisted event names/listener IDs. Compare after each extraction; preserve the runtime resources, bootstrap and recovery paths as seen by their consumers.
- [x] Trace hardcoded backend paths in GitLab CI, Docker/Compose including disposable smoke image and test-fixture packaging, devcontainer, offline-handoff preparation/verification and tests, scripts, acceptance tooling and IDE/build commands. Update executable path, build context and resource/bootstrap paths, reactor-wide JUnit report globbing and codegen entry point as needed. Ensure the source-copy and descriptor-discovery logic covers the complete reactor; keep the exact set/hash verification, npm-only selection and legacy combined-handoff behavior where compatible. A child POM addition/removal/change must invalidate a prior Maven handoff.
- [x] Build/test the unchanged runtime through the new reactor; inspect packaged executable, migration/config resources and test reports. Run script regressions, including fixture-driven handoff tests; add focused cases for multi-POM discovery, descriptor set mismatch and selection-aware verification. Record the actual commands and deferred container/codegen evidence.

**Completion gate:** Clean offline Unit and executable packaging pass, test and resource inventories match the reference, tooling regressions pass, or H1 is invoked for missing required dependencies. No class/package redesign in this phase.

**Checkpoint evidence (2026-12-17):** Root strict-offline `-Punit-tests -DtestParallelism=16 clean verify` with the local Mockito agent passed (925 tests, zero failures/errors/skips; all database test sources compiled). Compared all reported Unit case identities, 672 production and 680 test class paths, and hashes of every original source/resource. Production sources/resources were unchanged; only the shared split-corpus helper was adjusted to use a reactor-root test resource path. The repackaged application's 690 non-directory `BOOT-INF/classes/` entries and 89 `BOOT-INF/lib/` JARs were byte-identical to the baseline. No fixture classes were packaged. Migration/generated metadata, named interface, event and listener source identities were preserved. Targeted reactor `-pl hosts/modulith -am -Punit-tests -Dtest=SharedSplitVectorsTests test` passed all 34 cases.

**Self-review and tooling:** Reviewed the full move and edited build entry points; preserved host-only Boot repackaging, Failsafe suite selection, and opt-in host-only jOOQ generation. Changed Maven handoff verification to compare the exact source POM set and hashes; added child addition/removal/change regressions and retained selection and combined-bundle verification. Handoff orchestration, 39 CI Python tests, 47 image-version cases, source encoding, script modes and diff checks passed. Deployment tooling suite: 140 passed, 8 skipped, 2 errors; both IAM key tests fail with the same permission errors in the unchanged baseline (attempt to write read-only PEM fixtures as a non-root user). No tests or permissions were weakened. Relevant static packaging checks passed; real Docker/Compose, PostgreSQL and jOOQ execution remain H2 evidence. The supplied old Maven handoff cache resolved all dependencies offline, but its original dependency-descriptor manifest is no longer applicable.

**Suggested commit:** `P9.1b-A: Introduce Maven reactor and modulith host`

## Phase B - Extract shared technical code and reusable fixtures

**Covers:** D1, D3-D5; P91B-T01-T03, T05, T09.

- [x] Extract the cohesive `shared` library with the existing named-interface APIs and private implementations. Give it only its actual technical dependencies; expose narrowly owned composition entry point(s) for infrastructure. Keep host-level system routes and host/application security assembly at the executable composition boundary.
- [x] Establish `test-support` for genuinely reusable technical and operation/DB fixture infrastructure where dependencies permit. Inspect the existing Integration/E2E fixture defaults, module clocks, probe entities, rollback-owned segments and resource locks. Separate explicit application/configuration/resource parameters from modulith-specific defaults and preserve all fixture lifecycle and teardown guarantees. No test-support dependency back to a host or to an authority implementation; avoid Maven cycles even in test scope. Keep tests with the aggregate host when they require its complete schema or context; move narrow tests to their owner when the fixture graph permits.
- [x] Ensure infrastructure tests still exercise the real DI, configuration, transaction and persistence guards, with correct bean discovery and fixture isolation at parallelism 16. Verify that shared code depends on no business package/artifact. Update architecture/test convention checks to discover the appropriate test and compiled sources without losing scope.

**Completion gate:** Shared and host compile as separate artifacts; dependency/architecture and shared scope/transaction tests pass; no missing or duplicate test identities, no cycles, and database tests compile.

**Checkpoint evidence (2026-12-17):** Full clean offline Unit verification at parallelism 16 passed 926 tests (142 in shared, 784 in the host), with all 925 baseline case identities and a new physical-boundary check. Targeted `-pl shared -am -Punit-tests verify` passed 142 tests without a host dependency or installed reactor snapshots. All database test sources compile; every baseline test source/resource remains present. The host's external dependency JAR set and hashes are unchanged; it contains the ordinary shared JAR, but neither the test-support JAR nor deployment fixtures. Migration and generated metadata hashes and event/listener source identities are unchanged.

**Self-review and tooling:** Shared exposes a host-only composition named interface; business module grants to that interface are forbidden and existing private package boundaries remain enforced. The modulith selects shared infrastructure and its current business/system packages explicitly. The initial reactor verification detected test-support's ordinary JAR as an application module; production bytecode analysis now excludes exactly the test-support artifact while convention checks inspect all built reactor test outputs and the fixture artifact. Regression assertions confirm both checks retain their scope. The rollback witness, segment guards, setup/cleanup and concurrency configuration remain unchanged. The generic E2E fixture accepts a selected application and migration locations; aggregate-specific shared Integration configuration, identity/group evidence, entity scan and probe selection remain in the host. Moved SQL bootstrap and bounded-statement resources without changing contents. Relevant deployment static checks (13), CI Python tests (39), selective handoff orchestration, encoding, script mode and diff checks passed. Real database fixture lifecycle, real jOOQ and container execution remain H2 evidence. The supplied old Maven cache remains usable offline, not descriptor-matched to the reactor.

**Suggested commit:** `P9.1b-B: Extract shared infrastructure and test boundaries`

## Phase C - Separate IAM client from authority implementation

**Covers:** D1-D3; P91B-T01-T06, T08-T09.

- [ ] Identify the IAM public contracts, events, primary profile/semantic verification, ingress evidence contribution and operation admission wiring versus authority-only account/profile/session, signing and cookie/CSRF/Origin responsibilities. Extract `iam-client` and `iam` as ordinary libraries, retaining existing packages wherever possible and exact event FQCNs; preserve one logical IAM module declaration and its closed interfaces.
- [ ] Extract a single source of IAM profile and verification policy. Split public-key trust provisioning from private signing configuration, retain existing modulith configuration/issuer requirements and separate reusable bearer admission from authority-only credential-entry protections. Make the local `IdentityPort` binding belong to the IAM authority composition. Adapt callers/tests without injecting database/issuer responsibilities into the client or introducing synthetic identity.
- [ ] Express explicit IAM client/authority composition dependencies. Prove a verifier-only client composition with public keys and no authority library or signer, exercising primary evidence, invalid/wrong-profile/session/expired inputs and operation-scope initialization. Verify unchanged IAM issuance and HTTP admission, existing cookie protection and local eligibility/reconciliation behavior in the modulith. Inspect packaged classes and dependency edges.

**Completion gate:** Both artifacts compile; IAM client works without IAM authority and private keys; IAM authority and modulith regressions and architecture verification pass, PostgreSQL tests compile, public and persisted contracts unchanged.

**Suggested commit:** `P9.1b-C: Publish IAM client and isolate authority implementation`

## Phase D - Separate Groups client from authority implementation

**Covers:** D1-D4; P91B-T01-T08, T09.

- [ ] Extract `groups-client` and `groups`, retaining membership context/role/authority contracts and versioned event records. Isolate semantic membership evidence, profile/trust definition, mandatory correlation and public-key verification from membership lookup, attestation issuance/signing, Group endpoints and persistence. Reuse one definition of Group membership profile and claim semantics with IAM client dependencies only.
- [ ] Wire the local Group authority port in the authority composition, not the consumer; preserve existing credential rejection, acquisition challenge, freshness and typed authority results. Keep IAM-to-Group projection and Group producer adapters in Groups; preserve Group-to-Finance records/listener compatibility. No remote verification protocol, listener retirement, broker or business behavior change.
- [ ] Prove the Groups client runs with the required IAM client and public verification keys but no IAM or Groups server, signing configuration or persistence. Exercise valid/invalid/correlated evidence and unchanged Group issuance, roster, invitation, local-miss reconciliation and Finance admission regressions through the full host.

**Completion gate:** Client and authority artifact dependencies match D1, Group credential admission and existing local workflows pass Unit/component verification, event identities remain exact, PostgreSQL tests compile.

**Suggested commit:** `P9.1b-D: Publish Groups client and isolate authority implementation`

## Phase E - Extract Finance and enforce independent composition

**Covers:** D1-D5; P91B-T01-T09.

- [ ] Extract Finance into its independent business artifact using IAM/Groups client contracts and technical infrastructure only. Move private persistence/generated metadata with their owning artifacts and keep the transitional host's combined migration lifecycle. Preserve event consumers, route policy and all application-level transaction and authorization semantics.
- [ ] Complete explicit module/host composition. The Boot modulith selects IAM, Groups, Finance and existing local authority adapters; common API admission and health/system routes remain host responsibilities. Test independently composed IAM, Groups and Finance classpaths without non-owned authoritative implementation dependencies. Use explicit test-only authority port substitutes and appropriate public-key verification for missing P9.2b adapters. Check actual component discovery, named-interface/API restrictions, route, repository/entity, issuing and listener inventories and exact required port selection. Ensure production does not register substitutes or implicitly scan retired authority components. No new standalone production executable or migration baseline is required to pass a DB-free composition test.
- [ ] Finish reactor dependency and publication verification, including aggregate Spring Modulith checks and negative fixtures across JAR boundaries, artifact dependency/class inventories and cycle checks. Reconcile test ownership and selection across all modules; ensure no lost tests, no private API promoted through composition and no new provider-call branches. Re-run local-miss and archival transaction-order regression tests and representative Finance operation/route suites.

**Completion gate:** The full reactor and individual module dependency closures build; restricted compositions exclude other authorities both physically and at wiring level; the full modulith has its original capabilities. Existing Unit/architecture checks and new isolation tests pass, real database tests compile; no known substantive defect.

**Suggested commit:** `P9.1b-E: Extract Finance and enforce explicit host composition`

## Phase F - Reconcile build, verification and distribution tooling

**Covers:** D4-D5; P91B-T07, T09-T12.

- [ ] Finish reactor-wide Unit/Integration/E2E execution and reporting in CI; run relevant tests with configured parallelism and verify failure behavior for a missing/empty suite. Verify root and selected-module commands without a preinstalled reactor or manually installed local snapshots.
- [ ] Integrate actual jOOQ profile/migration entry point with new module output locations. Preserve the full historical migration lifecycle and generator settings, compare generated-source paths and content against the baseline, and make the CI freshness gate detect missing, changed and extra outputs in all owning modules. Retain optional generator-only dependencies outside normal build/cache resolution. If available, run real PostgreSQL and metadata checks; otherwise compile relevant tests and prepare commands/evidence for H2.
- [ ] Finish deterministic clean-checkout Docker production and disposable smoke fixture builds, CI packaging/release references, devcontainer resources and script regressions. Confirm production packaging excludes test support and fixture classes, and the smoke fixture can use the reactor's actual executable and dependencies. Keep existing paired images and public routing unchanged.
- [ ] Review the final Maven handoff manifest and verifier for every reactor dependency descriptor, strict isolated-cache resolution and selective Maven/npm behavior. Confirm ordinary Java/Node versions and dependency versions remain compatible; publish the exact descriptors/revision requiring the maintainer's refreshed Maven handoff. No generated metadata edits or dependency version workarounds. Execute the stand-in handoff orchestration suite and actual offline reactor build against available caches, distinguishing this from fresh bundle verification.
- [ ] Execute full clean Unit, artifact checks, source and tooling regressions, frontend restore/lint/typechecks/tests/build/static-export where applicable; compare all suites and manifests against the recorded baseline. Self-review the entire implementation branch and prepare the ordered checkpoint manifest, aggregate patch and acceptance runbook with actual commands, expected observations and known gaps.

**Completion gate:** All locally applicable checks pass relative to the baseline, including unchanged pre-existing frontend findings explicitly recorded, no new defects and no weakened tests; publish aggregate implementation diff/evidence and stop at H2. Do not claim CI, real PostgreSQL, jOOQ or deployment success without evidence.

**Suggested commit:** `P9.1b-F: Complete reactor verification and build tooling`

## Mandatory external and human gates

### H1 - External prerequisite or material change (conditional)

Stop whenever a phase requires missing artifacts or real provider evidence to continue safely, a contract change, incompatible persisted identity, new dependencies or generated metadata. Publish the last safe checkpoint and requested prerequisite. Obtain explicit approval of changed requirements/plan before affected work, or integrate the supplied artifact in a separately verified checkpoint. In particular, if moving generated sources requires regeneration, preserve the old classes unchanged until the maintainer runs generation from the correct migrated schema and supplies the reviewed generated diff. Never hand-edit generated metadata. If the old cache cannot resolve the reactor, establish a reviewed and verified replacement Maven handoff rather than reaching online or changing dependencies.

### H2 - Aggregate implementation acceptance (required before documentation)

- [ ] Publish the reproducible aggregate implementation patch and all incremental checkpoints with self-review, exact verification outcomes, unresolved prerequisites and accepted baseline issues.
- [ ] Maintainer reviews the integrated diff and supplies real PostgreSQL 18 Unit/Integration/E2E results at CI parallelism and confirms real jOOQ freshness, migration compatibility (including existing schema/pending publications) and CI results. Confirm test inventory, dependency closure and P9.1a reference comparison. Production assembly and restricted composition test evidence are distinct.
- [ ] Maintainer generates a refreshed Maven-only handoff for the integrated module descriptors and wrapper, using the updated `scripts/create-offline-handoff.sh pack --deps maven`. Verify the original toolchain checksums, exact final descriptor set and clean strict-offline reactor build from that handoff. Confirm earlier npm-only handoff is unchanged or refresh it if required. Record checksums/revisions and any missing artifacts.
- [ ] Run disposable Compose smoke (`cd deploy && ./scripts/test-compose.sh`), including the applicable actual frontend-client regression and representative IAM/Groups/Finance journeys against the complete modulith: login and refresh, Group creation/membership projection, Finance attestation challenge, writes, reads, settlement and archive with denial paths, plus health and restart/publication recovery. Record tested revision/environment and coverage; use the [production Compose guide](../../../development/production-compose.md) and [deployment readme](../../../../deploy/README.md). If a check cannot be executed, explicit authorized exception and alternative evidence/deferred verification are required as allowed by the workflow; no implicit waiver.
- [ ] Review and disposition the six unchanged accessibility failures with their owning task; verify no newly introduced behavior or regression. Address accepted findings in focused, published follow-up increments and repeat affected checks. Human accepts aggregate implementation behavior before steady-state documentation is reconciled.

## Phase G - Reconcile authoritative documentation (after H2)

- [ ] Reread documentation/engineering skills. Describe implemented physical artifact and logical module boundaries, host composition, credential trust vs issuance, persistence/migration/codegen ownership and testing, with a coherent architecture rather than a class inventory. Distinguish client library readiness from not-yet-implemented P9.2b remote adapters and P9.2c standalone deployments.
- [ ] Reconcile the architecture overview, application architecture, DI/transactions, verified-credential and distributed-authorization topics, persistence/messaging/test architecture, stack overview, developer guides, repository/agent instructions, deployment and ChatGPT handoff instructions, and internal references affected by changed paths/commands. Update only affected descriptions; avoid accidental claims of accepted prior features or distributed behavior. Link the reviewed task artifacts in the backlog without marking the task complete.
- [ ] Validate referenced paths, headings, examples, diagrams, formatting and changed commands against the final tree. Review the complete branch against the specification and record the outcomes; publish a separate documentation reconciliation patch.

**Suggested commit:** `P9.1b-G: Document reactor and service composition architecture`

### H3 - Independent review, final acceptance and merge authorization

- [ ] Obtain an independent review of the complete current authoritative revision, not just individual patches; resolve findings or obtain explicit justification and repeat relevant validation. Update documentation if a follow-up changes the actual architecture.
- [ ] Record all required automated, real integration, smoke and manual operational acceptance results against the integrated revision; confirm the P9.1b contract and outstanding risks. Only after explicit human acceptance mark P9.1b complete and obtain separate merge authorization. Merge into the local approved baseline/authoritative branch only upon authorization; retain the reviewed specification, plan, acceptance evidence and ordered patch history.

# P9.2b2/b3 - Implementation plan

**Status:** Approved at H0. **Specification:** [Remote authority verification and inter-service HTTP](specification.md). **Reference baseline:** `9016e5866035ce365099a7edadd2731e10fe7480` (merged P9.2b1/b4). **H0 product tree:** `2520e6a42c01e60808e54853f684170c60225181`. **Branch:** `task/p9.2b2+b3-remote-authority`. **Workflow:** [AI-assisted development and quality assurance](../../../development/ai-development-workflow.md) [autonomous implementation extension](../../../development/ai-development-workflow.md#autonomous-implementation-extension).

On 2026-12-26 the maintainer approved the specification and plan, marked H0 complete, and authorized autonomous execution of Phases A–D. Agent self-review and two independent adversarial review subagents remain required after each implementation increment. Mandatory human gates are H1 (aggregate implementation acceptance) and H2 (final review and merge), plus any material specification change or blocking defect. Upstream push is deferred: local commits are the reviewable handoff; the maintainer pushes from the host at human review boundaries.

## Execution contract

This is an intent-based plan, not a file-by-file coding recipe. The implementing agent owns the design details within the approved specification. Every increment must leave a coherent buildable system; a locally correct change that breaks a neighboring module, operation, topology, test fixture or deployment contract is incomplete. Prefer a cohesive consolidation to a new special case. Avoid unneeded abstractions, generalized frameworks and speculative configurability. Do not retain superseded paths purely to avoid changing all their callers. Stop for a revised specification and maintainer approval before changing an agreed public/protocol contract, trust boundary, transaction/persistence policy, or task scope.

**Mandatory preparation:** Read [AGENTS.md](../../../../AGENTS.md), select and load the repository skills as directed, and carefully follow [engineering-quality](../../../../.agents/skills/engineering-quality/SKILL.md) throughout design, coding, tests, refactoring and review. Also load [autonomous-review](../../../../.agents/skills/autonomous-review/SKILL.md) for checkpoints and [documentation](../../../../.agents/skills/documentation/SKILL.md) for documentation. Use the linked architecture, previous tasks and Phase 9 foundation from the specification. Review the actual code and tests in the relevant artifacts before proposing implementation details. In particular, trace:

- Host composition and its client/provider dependencies, module metadata and operation dispatcher; do not infer remote selection just from how the current modulith scans components.
- Both domain consumers end to end, including their original transaction/rollback and replay paths, authority lookup/attestation issuance, and all relevant success/error mappings (including the frontend's challenge/recovery behavior).
- JWT source and destination binding, admission/correlation, mediator provenance and credential material, signer lifecycle, transaction guard; the complete existing outbound client's call construction, response parsing, timeout and resilience flows plus their consumers and fixtures.
- Deployment and test composition, PKI/transport trust, host config, supported local runtime, route inventory, and CI/test selection. Examine neighboring code for existing reusable mechanisms rather than creating replacements in isolation.

For each phase, identify the affected contracts and callers/consumers first, then test the resulting integration and invalid states. Check for duplicate or orphaned mechanisms, misleading names, dependency cycles, secret exposure, thread/operation scope leaks, transaction lifetime, hidden network retries and resource ownership. Follow the [engineering review checklist](../../../../.agents/skills/engineering-quality/references/review-checklist.md) for self-review. Tests should exercise observable behavior; mocks are appropriate for pure policy and local control-flow isolation, not to establish wire security, cancellation or PostgreSQL consistency. Preserve fixture isolation under concurrent suites. Keep documentation and implementation evidence honest.

### H0 - Specification, prerequisites and unchanged baseline

- [x] Human approves the specification and this plan, including the revised b1/b4 handoff; commit them to the task branch before dependent implementation. Record the approved exact revision and any material amendments here. Confirm whether the default per-increment human gate or explicitly authorized autonomous execution is intended. If autonomous, record authorization, phases delegated, mandatory gates and any explicit offline patch-exchange exception; do not infer authorization from a request for this plan.
- [x] Reproduce the baseline and prepare the toolchain/dependencies according to the repository's [development documentation](../../../development.md). Read/create local gitignored `.agents/local.toml` with the maintainer's chosen positive `testParallelism`; if absent or invalid, ask and wait rather than using a guessed, default or CI value. Verify actual Java/Maven versions, dependencies, PostgreSQL and available TLS/k3d capabilities. Validate the unchanged baseline with the full applicable suites and supported local smoke. Record commands, exact revision, environment gaps and any real baseline failures; never change product code or dependencies simply to make the baseline pass. Obtain any missing essential prerequisite before dependent work.
- [x] Make the implementation-ready baseline and verification record available to the human. No product code changes are authorized by this H0 recording commit.

**Agent-verified H0 (2026-12-26):** Maintainer approved the specification and plan and authorized autonomous Phases A–D. Product tree is unchanged at `2520e6a42c01e60808e54853f684170c60225181` (`task/p9.2b2+b3-remote-authority`). Local `testParallelism=24` in gitignored `.agents/local.toml`. Toolchain: OpenJDK 25.0.5.1, Maven 3.10.0, Node from `src/frontend`. PostgreSQL 18 on `postgres:5432` (devcontainer, healthy). First `./deploy/scripts/test-k3d.sh` failed immediately because `deploy/.k3d/kubeconfig` was absent; `./deploy/scripts/k3d.sh up` started existing cluster `sharewise-local-k3d` and wrote that kubeconfig. No product code was changed for the baseline.

| Command | Outcome |
| --- | --- |
| `./mvnw -B -ntp -Punit-tests -DtestParallelism=24 clean verify` from `src/backend/sharewise` | BUILD SUCCESS, 03:41; host 497 Unit tests |
| `./mvnw -B -ntp -Pintegration-tests -DtestParallelism=24 clean verify` | BUILD SUCCESS, 01:59; 152 Integration tests |
| `./mvnw -B -ntp -Pe2e-tests -DtestParallelism=24 clean verify` | BUILD SUCCESS, 04:16; 325 E2E tests |
| `npm run lint && npm run typecheck && npm run test:typecheck && npm run test` from `src/frontend` | exit 0; 4 lint warnings (unused vars in `finance-pages.test.tsx`); 742 Vitest tests |
| `./deploy/scripts/k3d.sh up` then `./deploy/scripts/test-k3d.sh` | Cluster ready at `https://localhost:28443`; disposable smoke, PKI replacement, private fixture and isolation checks passed |

Self-review: No product code in this checkpoint.

Independent review: Not required for H0 (no implementation).

**Autonomous authorization:** Phases A–D, including per-increment two-agent adversarial review, focused verification, and local commits. Stop at H1 for aggregate human acceptance. Do not start Phase E until H1 is accepted. Do not push; the maintainer publishes from the host.

### Every implementation increment: mandatory independent adversarial review

Applies to A–D, all implementation follow-ups and any integration correction, whether or not autonomous execution is authorized. The gate is required for **each focused increment**, not merely after the combined implementation. The agent must:

1. Work from the identified predecessor, implement the coherent intent, add appropriate focused unit/integration/E2E tests, and run the strongest relevant available checks. Self-review the entire diff **and affected call paths** using engineering-quality, correct findings and rerun affected checks.
2. Freeze the candidate revision. Spawn **two independent adversarial code-review subagents** against the same candidate and predecessor. Both must be read-only, with independent context and access to the full repository, relevant documents and tests. Neither may write code, modify the branch, post reviews, coordinate with the other, or receive the other's findings before returning its report. Do not merely have the implementing agent take two roles. If two independent agents cannot actually be dispatched, stop and disclose the blocker; do not fabricate or silently waive the gate.
3. Give each reviewer the following conceptual prompt, adapting only the concrete scope, references and concise intent. Do not supply a list of suspected issues, prescribe a narrow focus, steer reviewers to only particular acceptance criteria/files, provide a desired conclusion or ask them simply to confirm a fix. Let them independently select attack surfaces and inspect any relevant unchanged code, transitive callers, tests or architecture. They may independently run read-only inspection/checks where safe and available, without changing the candidate.

   ```text
   Context: You are an independent reviewer, not the implementing agent.
   Read AGENTS.md, load and follow the applicable repository skills
   (especially engineering-quality and its review checklist), and read
   the relevant architecture and task documents. You have read-only
   access to the repository and review evidence; do not edit files,
   make commits, post comments or coordinate with the other reviewer.
   Review the full candidate at <candidate revision> relative to
   <predecessor revision>. You may inspect unchanged code and all
   relevant call paths, composition, configuration and tests.

   Perform a careful, adversarial review of <change set> based on
   <specification.md, plan.md, phase-9-foundation.md and relevant
   neighboring contracts> and on how well the changes integrate into
   the existing system. Your goal is to find architectural,
   maintainability, security, test quality and implementation issues,
   as well as to falsify the implementation against its contract.

   Intent of the changes: <brief neutral description of the increment's
   purpose and its place in the combined b2/b3 system; not a list of
   suspected defects or prescribed review targets>.

   Return concrete findings with severity, code location, triggering
   condition, consequence and suggested correction where possible.
   Distinguish demonstrated defects and missing contractual evidence
   from preferences, and state actual verification limitations.
   ```

4. Evaluate both reports independently against the code/contract and deduplicate only after receiving them. Address confirmed substantive findings, record evidence-based dispositions for other findings, add regression tests, rerun affected checks, and obtain **two fresh independent adversarial reviews of the revised candidate** whenever code changes to close the gate. They must review the revised integration, not only confirm the previously identified defects. Do not suppress new findings in re-review or leave a known substantive defect for later an unrelated phase. A required acceptance check that is unavailable remains open; any explicitly agreed deferred gate must be recorded with the remaining evidence and dependencies.
5. Record predecessor/resulting revision, changes and covered acceptance IDs, commands and actual outcomes, self-review and both independent reports/dispositions, regression evidence, remaining limitations and approval status in the plan or linked task-local records. Commit and publish the reviewed increment. Provide an actual human-reviewable diff and status before beginning subsequent work. In the default workflow obtain human acceptance of each increment; with recorded autonomous authorization, successful agent gates permit continuation until a mandatory human gate. Either way stop for material decisions, unmet prerequisites or blocking defects.

For patch-based execution, provide an incremental binary-capable Git patch (intended commit message, predecessor/resulting source tree, SHA-256), verify clean replay against the predecessor and the resulting tree, keep incremental checkpoints recoverable, and supply cumulative diff/ordered manifest at human gates. Do not include toolchains, secrets, generated build outputs or gitignored local settings in patches. Never assume a rebased or externally revised tree matches the last checkpoint.

## A - Rework shared inter-service HTTP and resilience

**Intent:** A reusable, secure, destination-scoped `InterServiceHttpClient` with explicitly composed handlers, real cancellable JDK HTTPS transport, bounded and typed response processing, and independently accounted dependency health. This is the common path used by both following adapters, not a temporary IAM implementation or a client framework.

- [x] Consolidate the b1/b4 HTTP facility around D4's architecture and replace the old execution path, keeping established credential sourcing, transaction guard, strict JSON and verified destination trust. Separate call preparation, replay-aware logical dispatch, per-attempt auth/network execution, response interpretation and typed outcomes. Resolve resource lifetimes and operation scope at the design boundary; use the standard APIs rather than custom infrastructure where sufficient.
- [x] Implement D4.1 per-network-attempt timeout/cancellation and D4.2 bulkhead/retry/circuit policy, including accurate outcome accounting, half-open semantics, no uncertainty replay, destination isolation, finite settings and safe diagnostics. Coordinate API/config/fixture changes; remove old whole-call timeout and contradictory policies. Do not add a competing client or weaken a working security test just to fit the new implementation.
- [x] Exercise the extension seam for a pure caller-supplied response contract so malformed/mismatched response bodies affect health accounting without teaching shared HTTP about IAM or Groups. Keep service-only support without opening new production routes.

**Gate:** D4, C6–C10 (focused shared transport, actual TLS/cancellation and concurrency, operation guard and composition; typed protocol-specific cases complete in B/C). Run shared owning-artifact tests and all affected client/host compile/tests. Evidence must distinguish attempted network dispatch from local rejection and actual logical-call permit lifetime from attempt lifetime. **Mandatory two-agent adversarial gate.**

**Agent-verified A (2026-12-26):** Predecessor H0 `757806f2207f0cdb7c77096c1193430162e06dda`. Resulting `6d0fbd5037f28b6fae81c2e13ea1d85d87124781`. `DestinationHttpClients` now returns destination-scoped `InterServiceHttpClient` over JDK `HttpClient`: captured logical-call inputs, per-attempt Service JWT, cancellable `sendAsync` covering the full body, destination bulkhead held across retry/backoff, classified replay-safe POST retry, attempt-level circuit accounting, `NO_PROXY`, bounded per-destination worker pool and queue, and a process-wide `jdk.httpclient.disableRetryConnect=true` static initialization.

Verification on `6d0fbd50`:
- `./mvnw -B -ntp -pl shared -Punit-tests -Dtest=InterServiceHttpClientTests,ReloadingServiceJwtCompositionTests test` from `src/backend/sharewise` — BUILD SUCCESS, 28 tests.
- `git diff --check` — clean.

Self-review closed half-open probe-before-permission, interrupt without cancel, default proxy retargeting, unbounded executor/queue, and non-falsifying half-open/interrupt tests across follow-up commits `3cff6b21`, `19428b42`, `6d0fbd50`.

Independent review: two adversarial passes on the first candidate, two on each follow-up, and two close-reviews of `6d0fbd50` (subagents `01a2b2af-2052-7480-ba53-fbb30ea9f539` and `01a2b2af-2052-7480-ba53-fbc0c45e666c`). Close-reviews reported no demonstrated production defects.

Residual evidence and later-composition items (not blocking A): JDK `GET` `ConnectionExpiredException` retry if the disable-connect-retry property is not set before the first `HttpClient` loads; C8 connect-failure dispatch count; C7 peer-visible abort; C9 permit-across-backoff and concurrent half-open not latched; D4.2 bounded diagnostics; overflow `onError` vs cancel race; host `AutoCloseable` registration (B/C); stale static-block comment.

**Phase A closed** on `6d0fbd50`. Independent review: two adversarial close-reviews with no demonstrated production defects.

## B - IAM provider, Groups remote consumer and reconciliation

**Intent:** IAM supplies the existing live current-session decision to either direct user or explicitly Groups-delegated callers; Groups can select the remote port without depending on IAM implementations or changing when reconciliation occurs.

- [x] Establish the authority-owned IAM operation and self-scoped capability under D1–D3. Use existing eligibility and transaction semantics; integrate capability admission at the real route with exact audience/principal invariants and update route-inventory tests narrowly.
- [x] Own the IAM protocol/remote adapter in the client artifact; build on A, correlate the admitted identity, return typed denials/unavailability and integrate response validation into attempt accounting. Wire explicit host selection, preserve default local behavior, and avoid any provider resolution through its selectable consumer port.
- [x] Trace and validate the actual Groups reconciliation path from applicable local write, rollback/miss through remote IAM and independent provisioning/replay. Prove successful and denied/unavailable journeys with production adapter, receiving capability and PostgreSQL. Reuse shared HTTPS/certificate test support across phases; ensure no default local selection or stub can accidentally satisfy the remote test.

**Gate:** C1–C4, C10 and IAM/Groups portion of C11; relevant scope/admission/port and module tests; real PostgreSQL Integration/E2E for commit/rollback effects, actual wire evidence for delegation. Verify direct self-scope, expired/revoked current session behavior, no unintended lookup/replay and unchanged Group/attestation behavior. **Mandatory two-agent adversarial gate.**

**Agent-verified B (2026-12-26):** Predecessor `bdf2c4e65a1c27e5122864aa730f3bd4d21eded9`. Candidates `711ee0c3`, follow-up `35443bda96e7faf8bee9b6267d1c8054600bc431`. IAM REST `POST /api/iam/v1/domain-principal/verify` dispatches `IamCurrentIdentityVerification` (not `IdentityPort`). Ordinary modulith imports `IamLocalIdentityPortConfiguration`. iam-client owns protocol DTOs and `RemoteIdentityPort` over `InterServiceHttpClient`. Identity/session correlation is in the per-call `ResponseContract` (mismatched 200 is protocol failure). Active consumer transaction throws, matching the local port. Groups miss reconciliation uses the production remote adapter against a real HTTPS IAM servlet and a separate PostgreSQL database.

Verification:
- `./mvnw -B -ntp -pl iam-client,iam,hosts/modulith -am -Punit-tests -Dtest=RemoteIdentityPortTests,IamRemoteIdentityCompositionTests,IamClientCompositionTests,IamAuthorityCompositionTests,IamIdentityVerificationServiceTests,LocalIdentityPortScopeTests,IamIdentityVerificationHttpTests,FullApplicationIamIngressTests,ModulithCompositionTests,ApplicationModuleStructureTests -Dsurefire.failIfNoSpecifiedTests=false -DrequireUnitTests=false -DtestParallelism=24 test` — BUILD SUCCESS (48 host tests on first candidate; RemoteIdentityPortTests 14 on follow-up).
- `./mvnw -B -ntp -Pe2e-tests -DtestParallelism=4 -Dit.test=GroupRemoteIdentityReconciliationE2E,IdentityVerificationE2E,GroupReconciliationE2E verify` — BUILD SUCCESS (26 tests: 4 remote C4, 17 local reconciliation, IdentityVerificationE2E).
- `./mvnw -B -ntp -Pe2e-tests -DtestParallelism=2 -Dit.test=IdentityVerificationE2E verify` on `35443bda` — BUILD SUCCESS, 6 tests including direct HTTP verify + revoked session.
- `git diff --check` — clean.

Self-review: first candidate correlated identity after HTTP success (breaker SUCCESS); follow-up moved correlation into `readSuccess`. Active-transaction `UNAVAILABLE` mapping now throws.

Independent review of `711ee0c3`: both reviewers independently reported the mismatch-accounting P1 and C2/C1 evidence gaps. Follow-up `35443bda` closed the P1. Re-review of `35443bda` (subagents `01a2b2d5-b6e3-78e1-891c-07a308764f50` and `01a2b2d5-b6e3-78e1-891c-07ba17003118`): no demonstrated production defects.

Residual evidence (Phase D / C11): C2 negatives on the production verify route with certified `urn:sharewise:api:iam` audience (MockMvc uses `TestServiceTokens`/`sw-api-v1`; C4 proves the happy path only); remote selection is `@Import` plus `sharewise.iam.remote-identity.enabled=true` as a scan guard; C4 does not re-run concurrent-insert or observe `TransactionSynchronizationManager` on the wrapper; `transaction_active` is still a reason string; C4 IAM receiver is full `ShareWiseApplication`.

**Phase B closed** on `35443bda`. Independent review: two adversarial passes on `711ee0c3`, two on `35443bda`.

## C - Group provider, Finance remote consumer and authoritative archive

**Intent:** Group current membership and attestation issuance share one provider-owned application operation, and Finance can preserve archive freshness across HTTP with no new authority dependencies.

- [x] Extract the small authority-owned Group lookup/orchestration from the topology-dependent port; route the local port, attestation issuer and real REST capability through it. Preserve root lock, observed role/time and issuance invariants. Reuse existing Group protocol/scope validation and non-disclosing error mechanisms when their contracts match; no shared-component knowledge of Group policy.
- [x] Own the Group remote protocol and adapter in the client artifact, reusing A and B's common approach. Wire explicit selection and recipient audience/principal, preserve exact correlation and distinguish nonmember denial from capability refusal/unavailability; successful ordinary membership is usable evidence but not admin permission.
- [x] Trace and validate the actual Finance archive journey through current membership lookup and local write, all post-call Finance preconditions, revision and journal effects. Prove no unnecessary IAM lookup, issuance or network access on other paths, and no new attestation challenge for authority transport failure. Use real production components and PostgreSQL for acceptance as in B.

**Gate:** C1–C3, C5, C10 and Finance/Groups portion of C11; existing Group issuance and Finance lifecycle/authorization suites plus real PostgreSQL tests of conflict/rollback and network fault handling. Tests falsify self-calls, disallowed mediation and stale-attestation escalation. **Mandatory two-agent adversarial gate.**

**Agent-verified C (2026-12-26):** Predecessor `852a90d3`. Candidates `6859c873` (extraction + remote port), `8d79d8a9` (issuance fixtures retargeted to `GroupCurrentMembershipVerification`), `7841b96a` (remaining C evidence). `GroupCurrentMembershipVerification` owns `lockForMember` under `Transactions.abstain`; REST, issuance and `LocalGroupAuthorizationPort` all use it. `groups-client` owns protocol DTOs and `RemoteGroupAuthorizationPort` over `InterServiceHttpClient`; user/group correlation is in `readSuccess`. Finance archive uses the production remote adapter against a real HTTPS Groups servlet and a separate PostgreSQL database.

Verification:
- `./mvnw -B -ntp -pl groups-client,hosts/modulith -am -Punit-tests -Dtest=RemoteGroupAuthorizationPortTests,GroupRemoteAuthorizationCompositionTests,GroupMembershipVerificationHttpTests -Dsurefire.failIfNoSpecifiedTests=false -DrequireUnitTests=false -DtestParallelism=24 test` from `src/backend/sharewise` — BUILD SUCCESS (16 adapter, 2 composition, 6 MockMvc).
- `./mvnw -B -ntp -Pe2e-tests -DtestParallelism=2 -Dit.test=FinanceRemoteGroupAuthorizationE2E verify` — BUILD SUCCESS, 6 tests (archive once, demotion/missing/outage/revision-conflict write nothing, close/reopen dispatch 0).
- `git diff --check` — clean.

Self-review: first candidate left `GroupAuthorizationHttpTests.MembershipFixture` stubbing `GroupAuthorizationPort`; issuance now uses `GroupCurrentMembershipVerification`. Follow-up `8d79d8a9` retargeted that fixture and published a throwing selectable port. Remaining C2/C5/C10 evidence landed in `7841b96a`.

Independent review of `6859c873`: both reviewers independently reported the issuance-fixture P1 and missing C2/C5/C10 evidence. Follow-up `8d79d8a9` closed the P1. Close-review of `7841b96a` vs `852a90d3` (subagents `01a2b300-9e6e-79b2-8e7d-938a51623feb` and `01a2b300-9e6e-79b2-8e7d-939b663b85b4`): no demonstrated production defects.

Residual evidence (Phase D / C11): C2 negatives on the production Groups verify route with certified `urn:sharewise:api:groups` audience (MockMvc uses `TestServiceTokens`/`sw-api-v1`; C5 proves the happy path only); C5 invalid-reply is proven at the adapter and mapped in `LifecycleServiceTests`, not observed on the integrated HTTPS archive composition (production Groups REST does not emit protocol-invalid success); C1 HTTP+PostgreSQL verify covers direct ADMIN + unprovisioned stranger, not provisioned non-member or MEMBER on that route; remote selection is `@Import` plus `sharewise.groups.remote-authorization.enabled=true` as a scan guard; C5 Groups receiver is full `ShareWiseApplication`; Finance C5 dispatches `LifecycleService` rather than Finance HTTP; C3 adapter does not enumerate duplicate JSON keys, null/coerced fields or invalid `verifiedAt`.

**Phase C closed** on `7841b96a`. Independent review: two adversarial passes on `6859c873`, two on `8d79d8a9`, two close-reviews of `7841b96a`.

## D - Integration closure and acceptance coverage

**Intent:** The two remote consumers and the reusable facility behave coherently as one system, rather than passing disconnected component tests. Keep normal runtime and future extraction boundaries clean; finish outstanding integration gaps rather than add infrastructure beyond scope.

- [x] Exercise both end-to-end remote compositions required by C11, using actual caller domain operations, real delegated Service JWT plus original IAM bearer, independent logical receiving audiences, production REST admission/provider operations and database effects. Establish exact forwarding, mediator provenance, destination isolation, rejection of incorrect audience/role/identity and multi-hop attempts. Use production wiring where possible, narrow test-only hosts/fixtures where necessary; do not build production extracted services, add bypass endpoints, or simulate a local adapter as a remote one. Capture reproducible evidence for both success and failure.
- [x] Audit the entire branch against D1–D5 and C1–C11; inspect affected neighboring contracts and missing negative tests. Consolidate accidental parallel helpers/paths, ensure lifecycle/shutdown and error mapping are coherent across all layers, and finish configuration/composition/fixture updates. Include existing browser attestation recovery and local behavior regressions. Document how to run real remote acceptance using the test topology; supported ordinary local deployment smoke must still pass.
- [x] Execute all remaining focused integration/real-transport/concurrency cases. Review the cumulative branch as well as this increment; no unfinished spec behavior may be called complete. Produce the full handoff for H1.

**Gate:** C1–C11 closed with evidence; no claimed remote acceptance from local-only smoke; actual existing k3d smoke and full suites at H1. **Mandatory two-agent adversarial gate for this increment, including integration with the entire branch.**

**Agent-verified D (2026-12-26):** Predecessor `3f3939b1`. Candidates `89d0e9cb` (C11 composition) and `36e2be72` (receiver-side compact capture, nested-capability 403, MEMBER identity binding). `RemoteAuthorityAcceptanceE2E` runs Groups HTTP create (miss reconciliation over remote IAM) and Finance archive (remote Groups) against independently addressed HTTPS receivers with `urn:sharewise:api:iam` and `urn:sharewise:api:groups`. Servlet filters record the original IAM compact on each verify hop. Finance delegation on `POST /api/groups/v1/groups` is 403. Wrong audience/principal are 401 on the production inbound codecs.

Verification:
- `./mvnw -B -ntp -Pe2e-tests -DtestParallelism=2 -Dit.test=RemoteAuthorityAcceptanceE2E,GroupHttpE2E#currentMembershipVerifyAnswersTheAdmittedCallerAndHidesNonMembers verify` — BUILD SUCCESS (2 C11 + 1 Group HTTP verify).
- `./mvnw -B -ntp -pl groups-client -am -Punit-tests -Dtest=RemoteGroupAuthorizationPortTests -Dsurefire.failIfNoSpecifiedTests=false -DrequireUnitTests=false test` — BUILD SUCCESS, 18 tests.
- `git diff --check` — clean.

Independent review of `89d0e9cb`: both reviewers independently reported missing exact-compact capture, overclaimed multi-hop, and unbound MEMBER HTTP. Follow-up `36e2be72` closed those. Re-review of `36e2be72` vs `3f3939b1` (subagents `01a2b319-c962-79d3-8455-39456510b487` and `01a2b319-c962-79d3-8455-395d8eef7164`): no demonstrated production defects.

Residual evidence (H1 / later): C2 expired IAM, duplicate headers, and untrusted cert/issuer on the certified HTTPS verify routes; nested hop as a mediated Groups operation calling `IdentityPort` (capability isolation 403 and `DirectUserCredentialSource` empty are proven separately); mediator principal inside the receiving operation snapshot (wire header capture is proven); Finance C11 still dispatches `LifecycleService` rather than Finance HTTP; IAM C11 receiver is still full `ShareWiseApplication`; C3 duplicate JSON keys and IAM `checkedAt` null/invalid; Phase A leftovers (connect-retry dispatch count, peer-visible abort, permit-across-backoff, concurrent half-open, bounded diagnostics); production hosts still register `InterServiceHttpClient` only in test wiring (`destroyMethod = "close"`). Repeat C11 with `./mvnw -B -ntp -Pe2e-tests -Dit.test=RemoteAuthorityAcceptanceE2E verify` from `src/backend/sharewise`. Full-suite and k3d smoke belong at H1.

**Phase D closed** on `36e2be72`. Independent review: two adversarial passes on `89d0e9cb`, two on `36e2be72`.

## H1 - Human aggregate implementation acceptance (mandatory)

- [x] Before presenting the aggregate, perform cumulative self-review and two independent adversarial reviews of the full implementation diff relative to H0, not just the last phase. Resolve findings under the per-increment gate. Verify the complete applicable suites using the actual local worker count and the current [autonomous-review full-suite gate](../../../../.agents/skills/autonomous-review/SKILL.md#full-suite-gate). From `src/backend/sharewise`, run `./mvnw -B -ntp -Punit-tests -DtestParallelism=<n> clean verify`, then the corresponding `-Pintegration-tests` and `-Pe2e-tests` commands. From `src/frontend`, run `npm run lint`, `npm run typecheck`, `npm run test:typecheck`, `npm run test`, plus applicable build/export checks per the skill. Run affected deployment script tests and supported local live disposable k3d smoke (`./deploy/scripts/test-k3d.sh`, following deployment docs). Run the real remote acceptance compositions (C11) independently of the local smoke.

**Agent-verified H1 (2026-12-26):** Candidate `fb999646` vs H0 `757806f2`. Two aggregate adversarial reviews of A–D (`01a2b320-cf99-7ea3-a6a5-75568c9b58a3`, `01a2b320-cf99-7ea3-a6a5-7560bd7becac`) found no P1 defects and two P2 protocol issues: oversized HTTP bodies could be classified as retryable transport after JDK HTTP/1 cancel, and Instant JSON accepted numeric timestamps. Follow-up `2be018d3` completed overflow before cancel and restricted Instant to ISO-8601 strings; `fb999646` marked remote test hosts as `@TestConfiguration` so they do not collide with `ShareWiseApplicationPostgresE2E`. Two follow-up reviews of `2be018d3` (`01a2b332-a4e4-7531-a3fa-23bc41e0cfd0`, `01a2b332-a4e4-7531-a3fa-23c44e6d95d2`) reported no remaining demonstrated production defects. Local `testParallelism=24`. Frontend UI/routing did not change, so export/build checks were not required.

| Command | Outcome |
| --- | --- |
| `./mvnw -B -ntp -Punit-tests -DtestParallelism=24 clean verify` from `src/backend/sharewise` | BUILD SUCCESS; host 509 Unit tests |
| `./mvnw -B -ntp -Pintegration-tests -DtestParallelism=24 clean verify` | BUILD SUCCESS; 152 Integration tests |
| `./mvnw -B -ntp -Pe2e-tests -DtestParallelism=24 clean verify` | BUILD SUCCESS; 339 E2E tests |
| `npm run lint && npm run typecheck && npm run test:typecheck && npm run test` from `src/frontend` | exit 0; 4 lint warnings in `finance-pages.test.tsx`; 742 Vitest tests |
| `./deploy/scripts/test-k3d.sh` | Disposable smoke, PKI replacement, private fixture and isolation checks passed |
| `./mvnw -B -ntp -Pe2e-tests -DtestParallelism=2 -Dit.test=RemoteAuthorityAcceptanceE2E verify` | BUILD SUCCESS, 2 C11 tests |

Human acceptance of this aggregate is still required. Do not start Phase E until H1 is accepted. Do not push.

Residual evidence (not blocking this H1 presentation): C2 expired IAM / duplicate headers / untrusted cert on certified HTTPS verify routes; nested hop as a mediated Groups `IdentityPort` call; mediator principal inside the receiving operation snapshot (wire compact capture is proven); Finance C11 still dispatches `LifecycleService`; IAM C11 receiver is full `ShareWiseApplication`; Phase A leftovers (connect-retry class-init ordering, peer-visible abort, permit-across-backoff, concurrent half-open, bounded diagnostics); production hosts still register `InterServiceHttpClient` only in test wiring.
- [ ] Supply exact commands/results, worker count, test case/contract coverage and actual limitations; any unavailable mandatory real environment must be explicitly resolved by the maintainer, not replaced with mocks. Supply focused checkpoints and aggregate diff, review record, clean replay and known unresolved items. Human reviews implementation, runs/reviews CI and real acceptance, including ordinary local workflows and remote verification journeys (eligible, denied, unavailable and no effects on rejected writes). Obtain explicit human acceptance before proceeding to steady-state documentation.
- [ ] Treat accepted human review fixes as separate focused increments with **the same self-review and two independent adversarial gates**; rerun affected tests and aggregate gate before declaring H1 accepted. Keep feedback and dispositions reproducible. Material changes require specification revision/approval.

## H1 review follow-up (PR #69)

Independent human H1 review of `c89e82cd` ([PR #69](https://github.com/frederik-hoeft/min-favs-sharewise/pull/69), review `6516071741`) requires the P2 findings below to be resolved before H1 acceptance and Phase E. P3 findings are tracked separately and are not in this sequence unless a later increment needs them.

| ID | P2 finding |
| --- | --- |
| F1 | D4 dispatch-handler composition |
| F2 | Logical recipient audience at the capability, using verified profile evidence |
| F3 | Circuit-breaker permission/completion across HALF_OPEN transitions |
| F4 | Transport retry policy established before JDK HTTP initialization |
| F5 | Authority success contract: exact status/media type and canonical UUID |
| F6 | Parse and validate problem responses once before denial |
| F7 | Local preparation/execution failures are not upstream transport faults |
| F8 | Close client-owned executors and test servers on every path |
| F9 | C6–C9 evidence for cancellation, accounting and logical-call isolation |
| F10 | C2/C11 mediator provenance and admitted multi-hop prevention |
| F11 | Consolidate duplicated remote HTTPS fixtures |

### F1 - Dispatch-handler composition

- [x] Compose destination-scoped dispatch as D4 requires: runtime owns resources; bulkhead, retry, attempt-breaker, request-preparation, transport and response-processing are explicit components wired at construction. Retry invokes a fresh inner attempt. The logical-call permit covers backoff. Preserve classified retry/breaker/response behavior for later follow-ups.

**Agent-verified F1 (2026-12-26):** Predecessor `c89e82cd`. First candidate extracted the handler pipeline; close-reviews independently reported unlatched C9 backoff evidence and a request-preparation seam that still built headers in transport. Follow-up moved `HttpRequest` assembly into `RequestPreparation`, latched permit-across-backoff in `DispatchHandlerTests`, and released breaker permission only when the inner attempt throws. Resulting `16bcf184`.

Verification:
- `./mvnw -B -ntp -pl shared -Punit-tests -Dtest=InterServiceHttpClientTests,ReloadingServiceJwtCompositionTests,DispatchHandlerTests test` from `src/backend/sharewise` — BUILD SUCCESS, 34 tests (26 client, 2 JWT reload, 6 handler).
- `git diff --check` — clean.

Self-review: first candidate’s HTTPS backoff test sampled the first attempt; replaced with a latched `Wait` around `BulkheadHandler`/`RetryHandler`. Request construction now lives in `RequestPreparation`; `JdkHttpExchange` sends a prepared request. Unexpected inner throws release breaker permission without double-completing a recorded outcome.

Independent review: two adversarial passes on the first candidate (`01a2b386-c67f-7f23-b54d-4ae59bcba02b`, `01a2b386-c67f-7f23-b54d-4af127b9d9a3`); two close-reviews of the revised candidate (`01a2b390-5aa1-7440-b254-026ff6423900`, `01a2b390-5aa1-7440-b254-02797c37234e`). Close-reviews reported no demonstrated production defects.

Dispositions deferred to later F-increments: `httpRequest` exceptions still classified as transport (F7); concurrent HALF_OPEN accounting (F3). Dual request timeout and remaining C6–C9 facade gaps closed in F9. Handler-level UNCERTAIN/real-HALF_OPEN cases remain covered by `InterServiceHttpClientTests`.

### F2 - Logical recipient audience at the capability

- [x] Bind delegated admission to each capability's required audience using trusted Service JWT profile evidence on `VerifiedJwtCredentialCandidate`. Preserve the single-audience host inbound model. Fail closed when the verified profile does not match. Apply to IAM and Groups verify. Same-host test: correct principal, token addressed to the other logical recipient.

**Agent-verified F2 (2026-12-26):** Predecessor `348ff836`. Resulting `692f9672`. `@ApiAccess.audience` is required for DELEGATED; `ApiRouteAuthorizationManager` matches `candidate.profile().audiences()` exactly. IAM verify moved to method-level `@ApiAccess` with `urn:sharewise:api:iam`; Groups verify declares `urn:sharewise:api:groups`. `ServiceCredentialVerifier` selects among same-issuer singleton-audience profiles from untrusted issuer/audience hints, then fully verifies. Production inbound remains one configured audience.

Verification:
- `./mvnw -B -ntp -pl shared,iam-client,iam,groups,hosts/modulith -am -Punit-tests -Dtest=ServiceCredentialVerifierTests,IamIdentityVerificationHttpTests,GroupMembershipVerificationHttpTests,BearerSourceAdmissionTests,FullApplicationIamIngressTests -Dsurefire.failIfNoSpecifiedTests=false -DrequireUnitTests=false -DtestParallelism=24 test` — BUILD SUCCESS (2 verifier + 30 host tests).
- `git diff --check` — clean.

Self-review: first candidate omitted inventory lock on the new field and a blank-audience DELEGATED probe. Follow-up asserts other production handlers leave `audience` blank, refuses ANONYMOUS/CUSTOM with a non-blank audience, and probes DELEGATED without `audience`.

Independent review: two adversarial passes (`01a2b3d1-03e6-7341-b5e1-95956d131ef1`, `01a2b3d1-03e6-7341-b5e1-95a65dc1bac9`); two close-reviews of the revised candidate (`01a2b3db-639e-7bd1-b0ab-42845bce5457`, `01a2b3db-639e-7bd1-b0ab-429b8199417d`). Close-reviews reported no demonstrated production defects.

Dispositions: SERVICE-only still ignores `audience` (no production SERVICE routes; F2 is delegated). Service profile `Id` uniqueness is `(issuer, audiences)` so one issuer can have IAM and Groups singleton profiles. Extra `sw-api-v1` refusal on verify is implied by exact set match.

### F3 - Circuit-breaker permission across HALF_OPEN transitions

- [x] Coordinate admission/completion with Resilience4j 2.2.0 state transitions. Do not start a HALF_OPEN trial until previously permitted attempts have settled. Retain Resilience4j. Prove no extra trial permission or stale trial result, including a neutral in-flight completion.

**Agent-verified F3 (2026-12-26):** Predecessor `f77b1aa5`. Resulting `58bbe80f`. `CircuitBreakerHandler` tracks in-flight admits and refuses `acquirePermission()` while OPEN with outstanding attempts, so HALF_OPEN cannot start until those attempts have recorded. Completions of drained CLOSED admits land on OPEN. Callers fail fast with `circuit_open`.

Verification:
- `./mvnw -B -ntp -pl shared -Punit-tests -Dtest=DispatchHandlerTests,InterServiceHttpClientTests test` from `src/backend/sharewise` — BUILD SUCCESS, 33 tests (7 handler including latched NEUTRAL drain, 26 client).
- `git diff --check` — clean.

Self-review: first candidate’s drain test did not assert OPEN after the premature call. Follow-up synchronized `admit()`, recorded before decrementing in-flight, and asserted OPEN through the held NEUTRAL.

Independent review: two adversarial passes (`01a2b3e6-ab92-79a3-874f-0aa82143949a`, `01a2b3e6-ab92-79a3-874f-0ab182578a68`); two close-reviews of the revised candidate (`01a2b3f1-f246-7512-adae-8fc9a5385964`, `01a2b3f1-f246-7512-adae-8fd57ab84c0a`). Close-reviews reported no demonstrated production defects.

Dispositions: HALF_OPEN flag is still sampled after `admit()` unlocks (benign with `breakerHalfOpenCalls = 1`). Automatic OPEN→HALF_OPEN stays at the Resilience4j default false. Facade concurrent half-open remains F9.

**H1 F3 follow-up (2026-12-27):** Completion accounting and `inFlight` decrement share `admit()`'s monitor; the HALF_OPEN snapshot is taken under that lock after `acquirePermission()`. Network work stays outside. A CLOSED-admitted success after OPEN does not close the breaker. Unexpected inner failures complete NEUTRAL once and do not leak the in-flight count. Catch wraps only the inner attempt so classified `complete()` cannot double-account. `DispatchHandlerTests` 14 + `InterServiceHttpClientTests` 38 BUILD SUCCESS. Close-reviews `01a2b885-204c-7db0-832c-87110af629ae` and `01a2b885-204c-7db0-832c-872b14e2190d`: no demonstrated production defects.

### F4 - Transport retry policy before JDK HTTP initialization

- [x] Establish `jdk.httpclient.disableRetryConnect` and `jdk.httpclient.enableAllMethodRetry` at JVM/host start so JDK 25 `MultiExchange` captures them. Validate on `InterServiceHttpClient` construction. Document residual GET/HEAD `ConnectionExpiredException` retry. Reject uncertain GET/HEAD. Prove captured `RETRY_CONNECT` / `RETRY_ALWAYS` are false.

**Agent-verified F4 (2026-12-26):** Predecessor `18ae8f90`. Resulting `bd0ea3d8`. Hosts, Docker, Compose, k8s and Maven tests set the flags before any HTTP client loads. `JdkHttpClientProcessPolicy.apply()` then loads `MultiExchange` so later construction cannot recapture a different policy. `require()` fails closed if connect retry is still enabled or all-method retry is on. Uncertain GET/HEAD are rejected at `DestinationCall`.

Verification:
- `./mvnw -B -ntp -pl shared -Punit-tests -Dtest=JdkHttpClientProcessPolicyTests,InterServiceHttpClientTests test` from `src/backend/sharewise` — BUILD SUCCESS, 29 tests (2 policy + 27 client).
- `python3 -m unittest discover -s deploy/tests -p 'test_authorization_smoke.py'` — 8 tests.
- `git diff --check` — clean.

Self-review: first candidate’s closed-port test used an unused `HttpsServer` and application retry; Javadoc misstated `ConnectionExpiredException` and `enableAllMethodRetry`. Follow-up asserted captured `MultiExchange` statics via `--add-opens` and switched the connect probe to `127.0.0.1:1` with `maxRetries(0)`.

Independent review: two adversarial passes (`01a2b400-7b9c-7462-9307-54d27156fd1b`, `01a2b400-7b9c-7462-9307-54e9fbe6d96a`); two close-reviews (`01a2b408-393f-7582-a0b0-68a1aee9385a`, `01a2b408-393f-7582-a0b0-68be5434285e`); two close-reviews after field asserts (`01a2b411-042c-7cc0-8913-12da7388e751`, `01a2b411-042c-7cc0-8913-12e90dd2083e`). Final close-reviews reported no demonstrated production defects.

Dispositions: `require()` cannot observe captured statics (properties only). `apply()` fail-closed paths need a forked JVM. Closed-port outcome does not prove JDK connect-attempt count. Residual GET/HEAD `ConnectionExpiredException` retry remains (production adapters POST; uncertain GET/HEAD are refused).

### F5 - Authority success contract: exact status/media type and canonical UUID

- [x] Give the caller-owned contract bounded status, parsed media type and body. Enforce HTTP 200 and `application/json` (type+subtype, charset allowed) before mapping. Accept only canonical lowercase hyphenated UUID strings in protocol JSON. Prove 202, non-JSON, uppercase and Base64 UUID through the actual adapters; those failures are non-retryable breaker failures.

**Agent-verified F5 (2026-12-26):** Predecessor `5100bfe2`. Resulting `04a91dd5`. `ResponseProcessor` treats 2xx as a candidate and passes `CompletedHttpResponse`. `JsonResponseContract` requires 200 and `MediaType.APPLICATION_JSON.equalsTypeAndSubtype`. `CanonicalUuid` lives in `shared::identifiers`; StrictJson UUID deserialization uses it. Finance and JWT `sub` reuse the same parser.

Verification:
- `./mvnw -B -ntp -pl shared,iam-client,groups-client -am -Punit-tests -Dtest=JsonResponseContractTests,CanonicalUuidTests,StrictJsonTests,DispatchHandlerTests,InterServiceHttpClientTests,RemoteIdentityPortTests,RemoteGroupAuthorizationPortTests -Dsurefire.failIfNoSpecifiedTests=false -DrequireUnitTests=false -DtestParallelism=24 test` from `src/backend/sharewise` — BUILD SUCCESS, 43 shared + 21 IAM + 24 Groups.
- `git diff --check` — clean.

Self-review: first candidate used `isCompatibleWith`, which accepts `*/*`, `application/*` and `application/*+json`. Follow-up switched to `equalsTypeAndSubtype` and added wildcard regressions.

Independent review: two adversarial passes (`01a2b420-597b-79d3-9d84-c81720fb2cd6`, `01a2b420-597b-79d3-9d84-c82f0dc6bc7c`); two close-reviews of the revised candidate (`01a2b427-ddd9-7cb2-8644-e2a08bec443e`, `01a2b427-ddd9-7cb2-8644-e2bd27b5476f`). Close-reviews reported no demonstrated production defects.

Dispositions: remaining `UUID.fromString` round-trip copies (Groups request scope, membership evidence, some IAM parsers) are unchanged request/JWT paths. F6 still owns problem-document parsing.

### F6 - Parse and validate problem responses once before denial

- [x] Parse problem documents once before denial. Valid `application/problem+json` (type+subtype, JSON object, optional non-blank string code) is distinct from ordinary non-protocol errors and from a malformed claimed protocol document. Denial requires the expected status/code pair. Malformed claimed problems are nonretryable dependency failures; empty/non-problem 502/503/504 stay retryable. Do not parse 2xx bodies as problems.

**Agent-verified F6 (2026-12-26):** Predecessor `db1f12a8`. Resulting `f1a177e6`. `ResponseProcessor` classifies overflow and 2xx first, then parses a problem document once. `text/plain` JSON cannot establish denial. Numeric or blank `code` on claimed problem JSON is a protocol failure (no retry). Valid unrecognized codes follow wire-status classification with the diagnostic code preserved.

Verification:
- `./mvnw -B -ntp -pl shared,iam-client,groups-client -am -Punit-tests -Dtest=DispatchHandlerTests,InterServiceHttpClientTests,RemoteIdentityPortTests,RemoteGroupAuthorizationPortTests -Dsurefire.failIfNoSpecifiedTests=false -DrequireUnitTests=false -DtestParallelism=24 test` from `src/backend/sharewise` — BUILD SUCCESS, 8 handler + 32 client + 23 IAM + 26 Groups.
- `git diff --check` — clean.

Self-review: empty `application/problem+json` stays a non-document so 503 empty bodies remain retryable. Duplicate JSON keys fail closed via StrictJson duplicate detection.

Independent review: two adversarial passes (`01a2b430-c0aa-7690-a776-bc2fc44b4693`, `01a2b430-c0aa-7690-a776-bc3846454125`). Both reported no demonstrated production defects.

Dispositions: wildcard problem media types, production-shaped RFC 9457 fixtures, and malformed-4xx breaker FAILURE are extra evidence, not shown misclassification. F7 still owns local preparation vs transport.

### F7 - Local preparation/execution failures are not upstream transport faults

- [x] Separate signing, request construction, exchange and response processing. Local validation/preparation/resource/interrupt errors are Neutral and nonretryable. TLS/timeout/I/O are typed exchange failures. A closed destination is an execution stage checked before each attempt and if send fails after close. `ClosedChannelException` and `IOException("closed")` without that stage remain transport.

**Agent-verified F7 (2026-12-26):** Predecessor `fa5f4950`. Resulting `717ff4dd`. `PreparedAttemptHandler` catches signing and `httpRequest` as local. `JdkHttpExchange.Failure` classifies TLS, timeout, then I/O vs rejected/illegal-argument/unknown local. `DestinationRuntime` latches `closed` before `http.close()`; attempts re-check the flag so in-flight close does not retry or count as upstream unhealth.

Verification:
- `./mvnw -B -ntp -pl shared -Punit-tests -Dtest=JdkHttpExchangeFailureTests,DispatchHandlerTests,InterServiceHttpClientTests -DtestParallelism=24 clean test` from `src/backend/sharewise` — BUILD SUCCESS, 46 tests (3 classify including real `HttpClient.close()+send`, 11 handler, 32 client).
- `git diff --check` — clean.

Self-review: first candidate treated `IllegalStateException`/`ClosedChannelException` as local; JDK 25 closed `sendAsync` is `IOException("closed")` and live channel abort is `ClosedChannelException`. Follow-up classifies those as transport unless the destination is already closed.

Independent review: two adversarial passes (`01a2b447-d8c9-7313-b265-fda4ca1f0b1a`, `01a2b447-d8c9-7313-b265-fdb8010f4160`); two close-reviews of the revised candidate (`01a2b450-0d8d-7fe1-b512-bdd7a62f5074`, `01a2b450-0d8d-7fe1-b512-bdeeafbd47b2`). Close-reviews reported no demonstrated production defects.

Dispositions: stub `HttpClient` instances in handler tests are F8 resource lifetime. Dual request timeout on `HttpRequest` and `future.get` is closed in F9. `RequestPreparation`/`JdkHttpExchange` are package-private and non-final for test overrides.

### F8 - Close client-owned executors and test servers on every path

- [x] Make destination close idempotent and always shut down workers even if `HttpClient.close` throws. Close already-bound runtimes if client construction fails. Tests that create `InterServiceHttpClient` or an `HttpsServer` executor tear them down in `@AfterEach`/`finally`, including assertion failure. Handler stubs share a calling-thread `HttpClient`.

**Agent-verified F8 (2026-12-26):** Predecessor `54474f7b`. Resulting `35da7738`. `DestinationRuntime.close` uses CAS then `http.close()` in `try`/`finally { workers.shutdownNow() }`. Duplicate destination IDs close the discarded runtime and every already-bound one. Shared and remote HTTPS tests register clients and always stop the server executor.

Verification:
- `./mvnw -B -ntp -pl shared,iam-client,groups-client -am -Punit-tests -Dtest=InterServiceHttpClientTests,ReloadingServiceJwtCompositionTests,DispatchHandlerTests,JdkHttpExchangeFailureTests,RemoteIdentityPortTests,RemoteGroupAuthorizationPortTests -Dsurefire.failIfNoSpecifiedTests=false -DrequireUnitTests=false -DtestParallelism=24 test` from `src/backend/sharewise` — BUILD SUCCESS, 49 shared + 23 IAM + 26 Groups.
- `git diff --check` — clean.

Self-review: first candidate’s `@AfterEach` stopped at the first `close()` throw and construction `putIfAbsent(new DestinationRuntime(...))` discarded a live pool. Follow-up isolates each close and closes bound runtimes on constructor failure.

Independent review: two adversarial passes (`01a2b46b-9ba9-7991-8ea4-357257be1935`, `01a2b46b-9ba9-7991-8ea4-3580095157cd`); two close-reviews of the revised candidate (`01a2b475-c77d-70b0-9b6f-23cac2c994c8`, `01a2b475-c77d-70b0-9b6f-23d8bf3be294`). Close-reviews reported no demonstrated production defects.

Dispositions: `DestinationRuntime` construction is not itself try/finally-wrapped. Duplicate-destination tests assert the exception, not live thread death. Shared `STUB_HTTP` selector daemon is process-lifetime. F11 still owns consolidating HTTPS fixtures.

### F9 - C6–C9 cancellation, accounting and logical-call isolation

- [x] Bound each network attempt with `sendAsync`, a cancellable wait, and `cancel(true)` rather than a duplicate JDK `HttpRequest` timeout. Prove timeout and interrupt abort a paced chunked body, interrupt does not retry, timeout is a breaker failure, slow signing is excluded from the attempt budget, one bulkhead permit covers retry backoff, and concurrent HALF_OPEN admits a single inner attempt.

**Agent-verified F9 (2026-12-26):** Predecessor `ae377db7`. Resulting `c7fbc95d`. `RequestPreparation` no longer copies `requestTimeout` onto `HttpRequest`; `JdkHttpExchange` owns the attempt bound. Facade tests cover paced stream timeout/interrupt abort, timeout-as-FAILURE, signing excluded from the request timeout, and bulkhead held after the first signed attempt. Handler tests latch concurrent HALF_OPEN to one inner attempt.

Verification:
- `./mvnw -B -ntp -pl shared -Punit-tests -Dtest=InterServiceHttpClientTests,DispatchHandlerTests,JdkHttpExchangeFailureTests -DtestParallelism=24 test` from `src/backend/sharewise` — BUILD SUCCESS, 53 tests (38 client, 12 handler, 3 exchange).
- `git diff --check` — clean.

Self-review: first candidate sampled bulkhead after the server write, interrupted before the stream wrote, required unpaced overflow peer abort, and disabled retries on the interrupt test. Follow-up latches backoff after the first sign, waits for `streamWriting`, restores client-side overflow bounds, and keeps default `maxRetries` so `hits == 1` falsifies retry.

Independent review: two adversarial passes on the first candidate (`01a2b486-6b85-74b3-8302-286025660bad`, `01a2b486-6b85-74b3-8302-287f65751757`); follow-up reviews (`01a2b49a-cfa2-7233-8f6e-a7ec276ab43f`, `01a2b49a-cfa2-7233-8f6e-a7f04962b98c`); two close-reviews of the revised candidate (`01a2b4a4-314b-79d0-83c8-74b011090c50`, `01a2b4a4-314b-79d0-83c8-74c7a7c42ba7`). Close-reviews reported no demonstrated production defects.

Dispositions: facade concurrent HALF_OPEN still uses a timed probe rather than a held inner attempt (handler test is latched). Facade backoff uniqueness depends on `RetryHandler`'s unused `clock.instant()` read; handler `Wait` remains the robust seam. C8 “successful second attempt does not erase first” is structural. Unused `/v1/slow` abort flags and C7 stalled-connect remain residual.

### F10 - C2/C11 mediator provenance and admitted multi-hop prevention

- [x] Observe the receiving operation's user/session, Service Principal and mediator on both certified HTTPS verify hops. An admitted mediated Groups operation that calls `IdentityPort` must be unavailable with no extra IAM servlet hit. Direct Groups create remains forwardable. Expired, duplicate, malformed and untrusted delegated evidence is 401 on the certified Groups verify route.

**Agent-verified F10 (2026-12-27):** Predecessor `9c81c440`. Resulting `b0b18011`. C11 records operation-scope snapshots after admission. Nested `IdentityPort.verifyCurrent()` from mediated Groups verify is `UNAVAILABLE` and does not increment IAM receiver hits. Exact forwarded IAM compact remains on the servlet header.

Verification:
- `./mvnw -B -ntp -Pe2e-tests -DtestParallelism=2 -Dit.test=RemoteAuthorityAcceptanceE2E verify` from `src/backend/sharewise` — BUILD SUCCESS, 2 tests.
- `git diff --check` — clean.

Self-review: first candidate counted nested `execute()` as a second IAM wire and signed expired IAM with a verification-only codec. Follow-up distinguishes facade dispatch from servlet hits and signs expired tokens from the IAM signing material.

Independent review: two adversarial passes (`01a2b4fe-8549-7010-97c7-51a45a9e2980`, `01a2b4fe-8549-7010-97c7-51b84ffdcbdf`). Close-reviews reported no demonstrated production defects.

Dispositions: nested-hop `UNAVAILABLE` is not pinned to `delegation_missing`. Expired/duplicate/untrusted 401s are on Groups HTTPS verify; IAM HTTPS still uses the shared ingress filter. Snapshot compares logical principal, not deployment. C4/C5 remote invalid-reply fault injection remains residual.

### F11 - Consolidate duplicated remote HTTPS fixtures

- [x] Replace per-class static destination wiring in C4, C5 and C11 with instance-owned PKI, HTTPS, client and observation helpers. Register those instances into each disposable context. C11 obtains the Group attestation from the Groups HTTPS receiver.

**Agent-verified F11 (2026-12-27):** Predecessor `af0d1a47`. Resulting `39b0fad1`. `HttpsTestMaterial` and `CountingInterServiceHttpClient` live in test-support. Host tests own `RemoteAuthorityMaterial`, `RemoteDestinationBinding` and `RemoteAdmissionProbe`. `IntegrationTestContext` accepts instance singletons. C11 archive issues membership attestation over Groups HTTPS.

Verification:
- `./mvnw -B -ntp -Pe2e-tests -DtestParallelism=2 -Dit.test=RemoteAuthorityAcceptanceE2E,GroupRemoteIdentityReconciliationE2E,FinanceRemoteGroupAuthorizationE2E verify` from `src/backend/sharewise` — BUILD SUCCESS, 12 tests.
- Overlay follow-up: `./mvnw -B -ntp -Pe2e-tests -DtestParallelism=2 -Dit.test=RemoteAuthorityAcceptanceE2E verify` — BUILD SUCCESS, 2 tests.
- `git diff --check` — clean.

Self-review: first C11 Groups consumer still inlined `groupsServletSettings()`. Follow-up overlays `sharewise.iam.remote-identity.enabled` on that helper.

Independent review: two adversarial passes (`01a2b733-f049-7ef1-815f-05ce16f5ec1f`, `01a2b733-f049-7ef1-815f-05d27260021c`); two close-reviews of the revised candidate (`01a2b73c-0851-71b1-918b-c2d8271484f3`, `01a2b73c-0851-71b1-918b-c2eb9977d89b`). Close-reviews reported no demonstrated production defects.

Dispositions: `RemoteAuthorityMaterial` still uses nullable factory slots. C5/C11 Finance consumer property maps remain similar. Nested-hop instrumentation lives on `RemoteAdmissionProbe`. Unit `HttpsServer` PKCS12 setup is out of this E2E scope. C5 still mints attestations for stale/forged cases.

## E - Documentation reconciliation (after H1 acceptance)

**Intent:** The documented, supported system accurately reflects the implementation the human accepted.

- [x] Apply documentation skill; reconcile the steady-state architecture, security and development/configuration references, HTTP facility/resilience contracts, composition/remote protocol and acceptance instructions with actual implementation. Distinguish implemented b2/b3 behavior from future extraction, b5 and production routing/broker work. Centralize protocol/settings within the appropriate layer, document values and locations with comments linking back; no generated cross-layer manifest. Reconcile task-local acceptance evidence and status without rewriting historical b1/b4 evidence. Check for obsolete terms/whole-call deadline promises across current docs and code. Do not mark unrelated tasks done.
- [x] Keep this an independent reviewable increment, self-review and use two independent adversarial reviews of the change and its consistency with the implemented system. If behavior changes are necessary, return to implementation gate and reopen relevant acceptance.

**Agent-verified E (2026-12-28):** Predecessor `87bda296`. Resulting `2d07cf1e`. Present-but-blank `Content-Type` is a protocol failure. `Unavailable.reason()` / `readSuccess` errors are documented as stable non-sensitive diagnostic codes; logged `attempts` are logical-call application attempts. JDK HTTP flags are on `java -jar`, `spring-boot.run.jvmArguments`, image `ENTRYPOINT` and Surefire/Failsafe. Architecture, security, stack, development and test docs distinguish implemented verify routes and remote adapters from production local ports, extraction, b5 and broker work.

Verification:
- `./mvnw -B -ntp -pl shared -Punit-tests -Dtest=WireMetadataTests,InterServiceResponseContractTests,InterServiceRetryBreakerTests,JdkHttpClientProcessPolicyTests -DtestParallelism=24 test` from `src/backend/sharewise` — BUILD SUCCESS, 26 tests.
- `git diff --check` — clean.

Independent review: two adversarial passes (`01a2ba33-9da1-7e73-b803-4bd24cad6737`, `01a2ba33-9da1-7e73-b803-4be18779aef4`); two close-reviews of the revised candidate (`01a2ba39-15ba-71b3-a790-e5ded8d4abc8`, `01a2ba39-15ba-71b3-a790-e5e100558a18`). Close-reviews reported no demonstrated production defects.

Dispositions: inbound admission prose does not restate capability audiences; Inter-service HTTP timeout wording is the D4.1 dispatch-to-body bound plus a separate connect timeout; `IamAuthorityConfiguration` javadoc still says “local eligibility adapter”. H2 and backlog completion remain human gates. Do not push.

## H2 - Final independent merge-request review and human merge authorization (mandatory)

- [x] Follow the workflow's separate final merge-request review of the complete current revision. Obtain two independent adversarial reviews against the spec and integrated system per the prompt above, including the final documentation. Address confirmed findings with the same increment gates, reopen H1 for behavior changes, and rerun applicable verification including the full-suite gate before final handoff.
- [x] Reconcile review items and evidence to the exact final revision; no unresolved substantive defect or required test gap. Mark the b2/b3 backlog items complete only as part of verified completion, subject to human approval. Obtain human final acceptance and merge authorization; do not merge on agent approval or CI alone.

## Checkpoint record

**H0 closed 2026-12-26** at product tree `2520e6a4`. Specification and plan approved; autonomous A–D authorized; full local baseline including disposable k3d smoke recorded above.

**A closed 2026-12-26** at `6d0fbd50`. Shared `InterServiceHttpClient` replaced RestClient; focused 28 shared transport tests green; two close-reviews reported no demonstrated production defects.

**B closed 2026-12-26** at `35443bda`. IAM verify route and remote `IdentityPort` are selectable; Groups miss reconciliation is proven over HTTPS and PostgreSQL.

**C closed 2026-12-26** at `7841b96a`. Group current-membership is shared by local port, REST and issuance; Finance archive is proven over HTTPS and PostgreSQL.

**D closed 2026-12-26** at `36e2be72`. Both remote consumers run against independently addressed HTTPS receivers with certified audiences.

**H1 agent-verified 2026-12-26** at `fb999646`. Full Unit/IT/E2E, frontend, k3d smoke and independent C11 ran green. Waiting for human aggregate acceptance before Phase E. H2 not started.

**H1 F1 closed 2026-12-26** at `16bcf184`. Dispatch handlers are composed at destination construction.

**H1 F2 closed 2026-12-26** at `692f9672`. Delegated verify admission is bound to each capability audience.

**H1 F3 closed 2026-12-26** at `58bbe80f`. HALF_OPEN trials wait until previously permitted attempts have settled.

**H1 F4 closed 2026-12-26** at `bd0ea3d8`. JDK HTTP retry flags are pinned before `MultiExchange` loads.

**H1 F5 closed 2026-12-26** at `04a91dd5`. Authority success is exact 200 JSON with canonical UUID strings.

**H1 F6 closed 2026-12-26** at `f1a177e6`. Problem documents are parsed once before denial.

**H1 F6 follow-up (2026-12-27):** Present RFC 9457 members are type-checked (`status` must be an integer equal to the HTTP status; `type`/`title`/`detail`/`instance` must be strings). Contradictory or mistyped members cannot establish denial. Multiple `Content-Type` values are protocol failures before success or denial. Ordinary 503 with a valid problem stays retryable. Adapters map the contradictory document to `UNAVAILABLE`. Close-reviews `01a2b88d-90ab-7f51-af32-4ffc66522c47` and `01a2b88d-90ab-7f51-af32-500378159231`: no demonstrated production defects.

**H1 F7 closed 2026-12-26** at `717ff4dd`. Local preparation and closed destinations do not count as transport.

**H1 F8 closed 2026-12-26** at `35da7738`. HTTP clients and test HTTPS executors are closed on every path.

**H1 resilience-settings follow-up (2026-12-27):** `DestinationResilience` rejects non-finite failure rates, sub-millisecond timeouts/waits, overflow durations, and non-zero sub-millisecond backoff before any destination runtime is built. `JdkHttpExchange` converts `requestTimeout` before `sendAsync`. `DestinationRuntime` closes a partially constructed HTTP client and worker pool if later construction fails. Close-reviews `01a2b89e-0453-7b20-ba87-3bf1e9801eea` and `01a2b89e-0453-7b20-ba87-3c006ea7ebfe`: no demonstrated production defects.

**H1 F9 closed 2026-12-26** at `c7fbc95d`. Per-attempt timeout is the cancellable exchange wait; C6–C9 cancel/accounting/isolation evidence is in place.

**H1 F9 follow-up (2026-12-27):** Overflow cancel waits for the peer and requires write abort. A timeout then successful retry with window 2 / 50% opens the breaker with no extra wire hit. Uncertain POST to a peer that closes after accept is one application dispatch (`hits==1`). Close-reviews `01a2b8c0-c311-79a2-9b0c-012ce8ccb93e` and `01a2b8c0-c311-79a2-9b0c-0135134bde72`: no demonstrated production defects.

**H1 PreExecutionGuard (2026-12-27):** The HTTP client no longer imports `TransactionSynchronizationManager`. Hosts compose an immutable `PreExecutionGuard` list; transaction-aware tests and remote E2E bindings register `ActiveTransactionPreExecutionGuard`. Guards run before preparation and before each retry attempt. A client with no guards does not inspect database transactions. Close-reviews `01a2b8d3-f2e9-7a83-82a2-a1198fc88346` and `01a2b8d3-f2e9-7a83-82a2-a12b7710965b`: no demonstrated production defects.

**H1 response pipeline (2026-12-27):** `ResponseProcessor` composes `WireMetadata`, `ProblemDecoder` and `HttpStatusOutcome` in a fixed order. Close-reviews `01a2b8d9-cfc1-71e2-9ff5-cbda64c4f66d` and `01a2b8d9-cfc1-71e2-9ff5-cbe0365ec834`: no demonstrated production defects.

**H1 DestinationResiliencePolicy (2026-12-27):** Timeout, retry, bulkhead and circuit-breaker settings are nested records on `DestinationResiliencePolicy`. The breaker open duration is `openWait` because `wait` is illegal as a record component. Defaults and validation ranges are unchanged. Close-reviews `01a2b8e2-d521-7822-bf50-c89431014b1a` and `01a2b8e2-d521-7822-bf50-c8aa84c2f18e`: no demonstrated production defects.

**H1 JDK launch validation (2026-12-27):** `JdkHttpClientProcessPolicy` no longer mutates process properties or loads `MultiExchange`. Hosts and `InterServiceHttpClient` construction `require()` the JVM-start flags. Close-reviews `01a2b8eb-3d33-72f2-b316-27304c753c6d` and `01a2b8eb-3d33-72f2-b316-2744e211ebf1`: no demonstrated production defects.

**H1 InterService naming (2026-12-27):** Facility types are `InterServiceHttpClients`, `InterServiceCall`, `InterServiceCallAuth`, `InterServiceHttpFailure` and `ReplaySafety`. Destination-scoped configuration remains `HttpDestination`, `DestinationId` and `DestinationRuntime`. Close-reviews `01a2b8f6-ed6a-7b10-b32f-6a3053bc448a` and `01a2b8f6-ed6a-7b10-b32f-6a4e8fe00e9c`: no demonstrated production defects.

**H1 route admission (2026-12-27):** `ApiRouteAuthorizationManager` validates declared route metadata separately from verified caller evaluation. SERVICE and DELEGATED both require principals and the capability audience. Same-principal tokens for the other audience are refused. Close-reviews `01a2b8ff-663d-7c13-b7c5-ef749e5505e4` and `01a2b8ff-663d-7c13-b7c5-ef83593e7dcc`: no demonstrated production defects.

**H1 D P3s (2026-12-27):** Inter-service failures log destination, outcome, attempt count and breaker state. Resilience4j slow-call duration is 24h so classified successes cannot open the breaker. Interrupt is checked before each attempt, including zero-backoff retry. Compact JWTs are not printed in retry assertions. Remote IAM/Groups ports are selected by host import; missing HTTP client or destination fails at composition. `GroupProblems.NOT_FOUND` is `GroupMembershipVerificationProtocol.INELIGIBLE_CODE`. Close-reviews HTTP `01a2b90f-351c-73c2-abbd-e96eae7d76be` / `01a2b90f-351c-73c2-abbd-e97b64a0861a` and composition `01a2b917-e096-7003-ab5e-7cc85e473f1c` / `01a2b917-e096-7003-ab5e-7cdc0f502c40`: no demonstrated production defects.

**H1 D8 (2026-12-27):** Closed at `3443378f`. `InterServiceHttpClientTests` is split into credential, response-contract, timeout, retry/breaker, concurrency and lifecycle classes around instance-owned `InterServiceHttpsFixture`. `ReloadingServiceJwtCompositionTests` keeps its own server and uses `InterServiceHttpsFixture.testResilience()`. Bind failure closes the fixture and preserves the original exception. Close-reviews `01a2b92f-9f46-7730-879c-92abfdb00f2a` / `01a2b92f-9f46-7730-879c-92b8641f43c5`: no demonstrated production defects. Duplicate `@BeforeEach`/`@AfterEach` lifecycle in the six classes; sleep-based HALF_OPEN tests now occupy their own class workers.

**H1 C6 incremental demand (2026-12-27):** Closed at `f8866123`. `BoundedSubscriber` requests one Flow item at a time and cancels on overflow without further demand. `BoundedSubscriberTests` records `request(1)` and cancel. The HTTPS chunked overflow path asserts `http_error`, 403 and one hit. Loopback `write()` counts are not client-drain evidence. Close-reviews `01a2b969-72c4-7ca0-9ba1-4944815a004f` / `01a2b969-72c4-7ca0-9ba1-4957ac35a0b0`: no demonstrated production defects.

**H1 timeout abort and F6 Content-Type (2026-12-27):** Closed at `8da48de6`. Timeout and interrupt cancel the body `Flow.Subscription`. A present but unparseable `Content-Type`, including a comma-joined field, is a nonretryable protocol failure. Retry Service JWTs are verified and compared by JTI. Close-reviews `01a2b9ca-e367-7f62-ab47-0fd107961bb2` / `01a2b9ca-e367-7f62-ab47-0fef6498cb63`: no demonstrated production defects.

**H1 GuardRejection (2026-12-27):** Closed at `6b3e7fa0`. `PreExecutionGuard` returns an opaque `GuardRejection`; the HTTP client throws `toException()` before preparation and before retry dispatch. Transaction policy owns the exception; authority adapters no longer map `transaction_active`. Bulkhead still releases when a retry is rejected. Close-reviews `01a2b9d8-9f84-70b3-bdc9-38692bdb75fe` / `01a2b9d8-9f84-70b3-bdc9-3879279eb5da`: no demonstrated production defects.

**H1 HttpRequest timeout pin (2026-12-28):** Closed at `e39f66f1`. `JdkHttpExchange` copies each attempt with `HttpRequest.timeout` so JDK 25 `MultiExchange` cancels when `HttpClient` uses a custom executor; wrapper `future.cancel(true)` is not sufficient. The caller still waits on `sendAsync` with a short slack so the JDK timer is the primary cancel. The stalled-chunked timeout test waits for `streamWriting` before asserting peer abort. F9 had removed a duplicate request timeout in favor of `future.get` plus cancel; that is insufficient on this executor. Close-reviews `01a2ba0e-8a59-7e42-8533-ad0a975a23cd` / `01a2ba0e-8a59-7e42-8533-ad1d774b953a`: no demonstrated production defects. Remaining P3s (diagnostic-code javadoc, JDK launch documentation, blank Content-Type) closed in Phase E.

**H1 F10 closed 2026-12-27** at `b0b18011`. Receiving operations expose mediator provenance; an admitted second hop does not reach IAM.

**H1 F10 follow-up (2026-12-27):** C4/C5 HTTPS receivers rewrite one success field after the real authority operation. Groups does not provision on a mismatched IAM 200; Finance does not archive on a mismatched Groups 200. Tests assert a successful rewrite, one consumer dispatch, `UNAVAILABLE`, and unchanged committed state. Close-reviews `01a2b8ba-464e-7b62-9c56-a2efa307dcda` and `01a2b8ba-464f-7e81-8e93-d8c0f268c94b`: no demonstrated production defects.

**H1 F11 closed 2026-12-27** at `39b0fad1`. Remote HTTPS E2E fixtures are instance-owned; C11 issues Group attestations from the Groups receiver. All PR #69 P2 findings F1–F11 are closed.

**Phase E agent-verified 2026-12-28** at `2d07cf1e`. Remaining P3s (blank Content-Type, diagnostic javadoc, JDK launch docs) and documentation reconciliation. Production modulith still binds local ports. H2 not started. Do not push.

**H1 timeout success window (2026-12-28):** Closed at `1616bb26`. `JdkHttpExchange` waits on `sendAsync` for the configured attempt timeout; the +250 ms success slack is removed. `HttpRequest.timeout` still cancels JDK 25 `MultiExchange` for connect/header progress. A body that finishes after headers between the timeout and the former slack is a timeout, breaker failure and replay-safe retry. Transaction refusal is documented as a host-composed `PreExecutionGuard`. SERVICE and DELEGATED admission require principal and recipient audience. Close-reviews `01a2bcbf-28e6-7312-91d3-8baa1b7a5c41` / `01a2bcbf-28e6-7312-91d3-8bb709690a09`: no demonstrated production defects.

**H2 timeout-test split (2026-12-28):** Closed at `60a7b2a7`. Policy (uncertain no-retry, timeout retry, breaker, bulkhead, signing-before-send) uses dispatch fakes. Real HTTPS tests warm keep-alive, stall until released, and assert peer abort. Late-body +250 ms window is a `JdkHttpExchange` regression. Production 2s/5s defaults unchanged. Three parallel runs of the HTTP cluster at `testParallelism=24` passed. Close-reviews `01a2bd4e-5026-7963-b087-e1123b38f53b` / `01a2bd4e-5026-7963-b087-e12524b2cf84`: no demonstrated production defects; signing proof moved to `PreparedAttemptHandler`.

**H2 event-based test sync (2026-12-28):** Closed at `3765ddc1`. Bulkhead and slow-call occupancy wait on peer accept/release latches. Half-open is `transitionToHalfOpenState` instead of `sleep` through `openWait`. The 625 ms late-body sleep remains the peer delay under test. Close-reviews `01a2bd5d-44d6-7c71-b5af-fa88313b2a63` / `01a2bd5d-44d6-7c71-b5af-fa9fe73d5c6a`: no demonstrated production defects.

**H2 timeout-test evidence (2026-12-28):** Closed at `d834c35e`. Stalled-chunk writes stay under 512 bytes; interrupt is not abort. Production `enterHalfOpen` hooks are gone. Complete-response wait is asserted as the configured timeout on a stub future (restoring +250 fails 500 vs 750). Removing `handler.abort()` fails `timeoutAbortsAStalledChunkedBody`. Redundant concurrency tests removed; composed recovery is eventual. Close-reviews `01a2bd87-c1e7-7661-ad42-cc2d216cd9fd` / `01a2bd87-c1e8-7843-bba2-16ac1352ea12`: no demonstrated production defects.

**H2 remaining follow-ups (2026-12-28):** Closed at `8065a9a6`. `JdkHttpExchange.send` calls `future.get` with the configured timeout; a stub `HttpClient` records that `get(long, TimeUnit)` argument. Restoring `timeoutMillis + 250` fails 500 vs 750. One composed-client test asserts classified 503s, `circuit_open` with unchanged hits, then bounded recovery. Close-reviews `01a2bdb0-e09b-7090-bd18-80f7bd71d523` / `01a2bdb0-e09b-7090-bd18-810fd8b7ba09`: no demonstrated production defects. Do not push.

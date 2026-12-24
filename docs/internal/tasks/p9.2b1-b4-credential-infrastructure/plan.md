# P9.2b1/b4 - Implementation plan

**Status:** approved. **Specification:** [Agreed architecture and acceptance cases](specification.md). **Workflow:** [AI-assisted development and quality assurance](../../../development/ai-development-workflow.md) [autonomous implementation extension](../../../development/ai-development-workflow.md#autonomous-implementation-extension).

Implement on `task/p9.2b1+4-cluster-local-pkix-jwts`. Each phase produces a focused commit. On 2026-12-21 the maintainer approved the specification and plan, marked H0 complete, and authorized autonomous execution of Phases A–D, with agent self-review and two independent adversarial review subagents after each phase. After A–D closed, the maintainer authorized H1-F0 through H1-F6 against the 38 unresolved PR #67 threads; those batches closed at `dd8dce64`. A 2026-12-23 re-review of `bab039c0` left **18 unresolved** threads, grouped as H1-G0 through H1-G6; those product batches closed at `6a0cc902` with residual `58f51a3b`. Local H1 aggregate suites after G, two-agent review and live disposable k3d smoke are agent-verified. A 2026-12-23 re-review of `0fc2eb27` left **7 unresolved** threads (six distinct items; T12 and T42 are one FQCN pass), grouped as H1-H0 through H1-H4; those product batches and the JSON/FQCN follow-ups closed at `d2093b9b`. The maintainer accepted the implementation at that revision (2026-12-23) and authorized Phase E. **Baseline:** `f60904a2`. **Delegated scope closed:** Phases A–D, H1-F0–F6, H1-G0–G6, and H1-H0–H4. **Human gates remaining:** E documentation reconciliation, H2 final review and merge. Do not start H2 until the maintainer accepts Phase E.

Dependencies (including Resilience4j and cert-manager) are installed in the phase that first needs them. k3d tooling and the workload tree live under `deploy/`.

## Execution contract

This is one coherent integration branch for shared credential/resilience infrastructure and deployment-local PKI. The phases identify outcomes and dependencies, not a prescribed class-by-class implementation. The implementing agent owns the design details within the approved specification, follows the existing repository patterns where justified, removes redundant paths and makes cohesive improvements needed for the resulting system. Do not retain obsolete implementations merely to avoid updating all consumers. If the best solution changes an agreed public contract, trust boundary, task scope or persistence policy, stop and obtain approval of the revised specification before proceeding.

Before repository work, read [AGENTS.md](../../../../AGENTS.md), the [engineering quality](../../../../.agents/skills/engineering-quality/SKILL.md), [autonomous review](../../../../.agents/skills/autonomous-review/SKILL.md) and, for documentation, [documentation](../../../../.agents/skills/documentation/SKILL.md) skills. Read the referenced architecture/design docs, Phase 9 foundation and affected neighboring code/tests; trace actual entry points and callers rather than treating the classes named in the specification as a comprehensive change list. In particular, study the P9.1b composition boundary, operation admission and transaction guards, primary/subordinate credential paths, real runtime ingress and frontend attestation recovery, P9.1c deployment tree, Compose/host provisioning, release descriptors and deployment smoke fixtures.

The task changes the common trust boundary, so system-wide coherence takes priority over isolated passing tests. Keep each phase buildable and coherent. If enabling the new PKIX configuration would break a supported runtime before D, bring the minimum necessary provisioning/configuration cutover work forward into the same phase, or defer activation until the new configuration and provisioning are ready together. Do not silently leave a deployable profile broken or enable permissive dual verification. Maintain these invariants throughout the branch:

- One production credential-validation and admission architecture; no permanently competing issuer-specific cryptographic or bearer-admission paths. Keep user, service and supplementary semantics distinct. Apply coherent changes to consumers, fixtures, configuration and deployment contracts together.
- Explicit authority/client/host ownership; no authority implementation/private key dependency in a verifier library, no business dependency from shared infrastructure, no application reliance on Kubernetes APIs or cross-context data access.
- Stable immutable admitted evidence and credential material within a single operation, independently verified on new admission; provenance and raw material derive from that admission only. Existing user/session, Group consistency, freshness, transaction and public API semantics remain intact.
- Verified evidence is not permission. Existing routes deny undeclared modes, delegated capability policies are explicit, and no new service-only path is publicly exposed as an incidental side effect.
- No remote I/O under an active consumer transaction and no unsafe automatic replay or fabricated authority result. Bounded deadlines, input sizes, caches and concurrency. Keep secrets out of diagnostics.
- No implicit root regeneration, data reset, session/cookie migration ahead of b5, or legacy raw-public-key fallback in the final runtime. Maintain the still-supported Compose environment with the common certificate contract.

### Review workflow and mandatory two-agent adversarial gate

The maintainer authorized autonomous execution of Phases A–D on 2026-12-21 after approving the specification, plan and H0 baseline, and later authorized the H1-F, H1-G and H1-H batches under the same workflow. Follow the autonomous extension's self-review, two-agent adversarial gate, and reproducible phase handoffs. Human gates remain E and H2. The requirement for two independent adversarial agents applies to every implementation phase and is not waived by autonomous authorization.

**Every implementation phase (including any implementation follow-up) must be reviewed by two independent adversarial subagents before that phase can be closed.** This is in addition to the implementation agent's own review and the final independent merge-request review. The reviewers must review the changes *and their integration into the rest of the system*, not just the diff or the tests written by the implementer.

1. Complete the intended increment, run its focused checks, perform self-review following the repository skills, and make the complete candidate revision available to both reviewers. Give them the same baseline/phase predecessor, exact candidate commit/tree, approved specification, phase intent, existing architecture and repository instructions. They must be separately spawned read-only reviewers with independent contexts and no collaboration or access to each other's initial conclusions; do not ask them to implement the fix or merely confirm the implementer's assertions.
2. Instruct **each** reviewer to inspect the actual diff, surrounding behavior, upstream and downstream call paths, composition/dependency boundaries, runtime/deployment configuration and all affected consumers. Instruct each to actively try to falsify the intended guarantees: trust/purpose/identity spoofing, ambiguous admission, cross-route access, stale or leaked credential material, expiry/rotation/cache races, redirect and retry safety, fail-closed behavior, existing browser flows, deployment cutover/recovery, transaction/ownership invariants, and whether the tests actually exercise the real boundary. They must read the [engineering review checklist](../../../../.agents/skills/engineering-quality/references/review-checklist.md) and the affected contracts. Assess architectural coherence, duplication, maintainability, performance and unintended changes as well as vulnerabilities. Look beyond modified lines and beyond the current phase where existing or previously completed components interact; distinguish confirmed defects from optional improvements and genuinely deferred work.
3. Require an independent report from each reviewer with severity, precise file/symbol reference, triggering conditions, concrete consequence, and correction or missing verification when warranted. Require a clear no-findings result from each if appropriate. Retain the candidate revision, both reports/findings, dispositions and regression evidence in the phase record. Deduplicate findings only after both initial reviews are returned.
4. Address confirmed substantive findings, re-run affected checks and have both independent reviewers review the updated candidate (at minimum all corrections and affected integration paths); repeat until both reviews and the implementer's own review have no unresolved substantive defect. A material requirement change or disputed substantive risk requires human disposition; do not silently downgrade or defer it to pass the checkpoint. Do not progress to a dependent phase while a correctness prerequisite is unresolved.
5. A phase cannot be marked closed merely because one reviewer passed, subagents were unavailable, tests were green, or reviews targeted an older revision. If independent agent execution is not available, stop at the phase gate and request a way to obtain both independent reviews. Do not simulate reviewer results, use one reviewer twice as a substitute for independence, or self-approve on their behalf.

Suggested prompt for **both** independent subagents (adapt the phase-specific hotspots, but retain the full-system requirement):

> Adversarially review the complete implementation increment from predecessor to the supplied candidate revision against the approved P9.2b1/b4 specification and phase intent. Read AGENTS.md, the applicable engineering/review skills and relevant existing architecture. Inspect the diff AND trace how the change integrates with existing code and previously completed phases: ingress through admission and application operations, callers/consumers, artifact and DI boundaries, data and transaction lifetimes, tests, configuration and deployment/recovery. Try to find real correctness, security, architectural, maintainability, concurrency, failure-handling and verification defects. Do not assume the incremental diff or the implementer's reported tests are sufficient. Check negative/adversarial paths and established contracts that are not edited. Review independently and read-only; return concrete findings with severity, location, scenario/consequence and proposed correction or test, explicitly distinguishing optional preferences and unverified assumptions. Report no findings only if your examination warrants it.

After each approved increment, maintain reviewable Git commits/patches and a phase report according to the chosen workflow. Don't mark the backlog complete until final authorization. Record actual verification and review evidence, not planned commands as executed results.

## H0 - Prerequisites and unchanged baseline

- [x] Verify and record exact source revision/tree, approved specification/plan and workspace/toolchain/fixture availability. Use the actual project build and supplied handoff where appropriate; obtain a refreshed matching Maven cache if dependencies change (the current supplied cache lacks Resilience4j). Obtain the configured local Maven `testParallelism` count before the full-suite gate. Establish unchanged baseline test outcomes, including the frontend and deployment test results; distinguish known failures from environmental limitations.
- [x] Identify end-to-end existing integration paths and test/fixture ownership. Review the real IAM/Group signer and verifier composition (including no-authority client classpath), all operation input/claim providers and dispatch continuations, route inventory and custom policies, supplemental recovery, frontend token limits, actual certificate/key provisioners and Compose/k3d startup dependencies. Identify the supported release paths and explicit cutover requirements.
- [x] Identify intended runtime prerequisites (cert-manager pinned install, certificate generation fixtures, PostgreSQL, actual HTTPS, Kubernetes/container runtime) and where they can be verified. Do not alter baseline product code or downgrade dependencies to accommodate an incomplete workspace.

**Gate:** Human approves specification and plan; agreed baseline and verification gaps recorded. No product implementation has begun. In an autonomous workflow this is the unchanged-baseline gate. If artifacts or dependencies are missing, determine the refreshed toolchain/cache or human-run verification prerequisite before dependent work.

**Agent-verified H0 (2026-12-21):** Maintainer approved the specification and plan and authorized autonomous Phases A–D. Product tree is unchanged at `f60904a2` (`task/p9.2b1+4-cluster-local-pkix-jwts`). Local `testParallelism=24` in `.agents/local.toml`. Resilience4j is absent from the current Maven cache and is added in Phase C. cert-manager and live PKI are Phase D; k3d launcher and workload tree already live under `deploy/`. Existing IAM/Group paths: configured PEM ES256 keys (`Es256JwtSignatureService` / `JwtPemKeyConfiguration`), `IamBearerIngressFilter` + supplementary `ShareWise-Attestation`, operation `CredentialAdmission`, `IdentityContext` / `GroupAuthorizationContext`. Frontend attestation limits are 4 × 2048 / 8192 aggregate. Deploy still uses `iam-key-init` / `groups-key-init` raw-key volumes. A fresh full-suite baseline run is deferred by maintainer instruction; later phases install dependencies as encountered and verify incrementally.

Self-review: No product code in this checkpoint.

Independent review: Not required for H0 (no implementation).

## A - Credential identity, crypto and certificate lifecycle

**Intent:** Establish a reusable certificate-backed JWT layer that expresses the three profile categories correctly and can replace the existing configured-key implementation. Preserve authority-owned profile/claim semantics and actor provenance while making certificate validation and signer renewal independent of runtime platform.

- [x] Define typed Service identity and profile-specific identity/claim rules; evolve existing common codec/candidate/signature contracts rather than duplicate JWT validation. Implement strict purpose/identity/path validation, bounded chain parsing, verification caches and immutable reloading signer snapshots. Keep the approved separate key purposes and lifetime/expiry semantics, including actual assertion observation time.
- [x] Integrate IAM and Group authority/client composition with the new trust model. Ensure no private signing material is loaded by verification-only clients. Provide controlled real-cert test fixtures supporting malformed and adversarial certificate cases; adapt existing tests to the target verification model rather than bypassing signing or weakening security.
- [x] Evaluate actual JWT sizes with the approved profiles/chains; trace all limits and their consumers. Coordinate cross-language header/token budget changes and tests in this or the next coherent phase; don't leave a functional runtime whose valid certificates exceed a consumer's budget.

**Gate:** C1–C3 and C8 focused evidence (actual crypto, time/rotation/concurrency, isolated composition), module checks, coordinated compile/test results; no fabricated user ID or session in service proofs. Legacy runtime/fixture migration gaps must be explicit, bounded and assigned to the remaining phases; the final runtime has one PKIX model. Two-agent adversarial gate.

**Agent-verified A (2026-12-21):** Predecessor `03a7907f`. One PKIX JWT path (`PkixJwtSignatureService`, `ReloadingJwtSigner`, purpose SAN, required `x5c`); `Es256JwtSignatureService` / `JwtPemKeyConfiguration` / `JwtEcKey` removed. IAM/Group composition uses `trust-anchor-file` plus authority-only signing files. Token budgets: primary 8192, supplementary 4096, attestation header 16384, `server.max-http-request-header-size=48KB`. Minimum deploy cutover: `iam-key-init` issues CA+leaf PEM (`ca.pem` / `leaf.pem` / PKCS#8 key) and k3d/Compose env match; CA private key is not retained (leaf renewal is Phase D/cert-manager). Ingress service/delegated modes remain Phase B. Resilience4j remains Phase C. Live k3d PKI smoke remains Phase D. Steady-state `docs/development.md` key-list wording remains Phase E.

Verification (`testParallelism=24` where suites ran more than one class):
- `./mvnw -B -ntp -Punit-tests -DtestParallelism=24 -pl shared,test-support,iam-client,iam,groups-client,groups,finance -am test` — BUILD SUCCESS (JwtCredentialCodecTests 12, ReloadingJwtSignerTests 5, IAM/Groups/Finance composition and issuer tests included).
- `./mvnw -B -ntp -Punit-tests -pl hosts/modulith -am test-compile` — BUILD SUCCESS (includes E2E sources; E2E not executed in this checkpoint).
- Focused modulith Unit: IamPasswordHttpTests, IamAccountHttpTests, GroupAuthorizationHttpTests, SupplementaryCredentialRouterTests, ApiExceptionHandlerComponentTests, AuthorizationSmokeFixtureTests — 34 tests, BUILD SUCCESS.
- `python3 -m unittest deploy.tests.test_iam_keys deploy.tests.test_api_http_smoke deploy.tests.test_k3d_cluster deploy.tests.test_k3d_disposable` — 114 tests OK.
- `npx vitest run --config tests/vitest.config.mts tests/authorization/attestation-runtime.test.ts` — 29 passed.
- `git diff --check` — clean.

Unavailable in this checkpoint: PostgreSQL IT/E2E execution, live k3d smoke, full-suite Unit/IT/E2E (human gates).

Self-review: ReloadingJwtSigner now PKIX-validates at load and reloads immediately when a snapshot is expired; mixed/malformed files retain a still-valid previous snapshot. Configured-key JWT types were deleted rather than left as a second path. Group test certificates that expired against wall-clock 2026-12-21 were reissued with a 2027 notAfter so ReloadingJwtSigner can start. Frontend pressure test token length follows the 16 KiB header budget.

Independent review of `7c080e70`: both adversarial reviewers found no P1 trust bypass. Confirmed P2s: Compose nginx 16k buffers vs 16 KiB attestation line; unused expired trust anchors failing all verification; Service `sign` not binding `sub` to the certified leaf; C8 Group observation × leaf renewal untested. P3s recorded: ReloadingJwtSigner.verify gated on signing snapshot; remaining C3 JOSE negatives; SERVICE profile caps; two key-init CAs (Phase D).

Follow-up `f3b39d8b`: nginx `large_client_header_buffers 4 32k`; Service sign binds SAN identity; ReloadingJwtSigner verifies through trust-only PKIX; SERVICE lifetime/skew caps; C3/C8 tests as above.

Re-review of `f3b39d8b`: both reviewers agreed prior P2s were fixed except used-anchor expiry (Java PKIX does not date-check TrustAnchors). `af3f8546` applies `requireValidity` to the PKIX-selected used CA only, includes that `notAfter` in signer snapshots, and clamps issuance to path expiry. Both reviewers then marked the used-anchor P2 fixed; no remaining P1/P2. Residual P3s: ReloadingJwtSigner CA-expiry snapshot test, constructor-level SERVICE cap test, C3 leaf time/size cases.

**Phase A closed** on `af3f8546`. Independent review: two adversarial passes on `7c080e70`, two on `f3b39d8b`, two on `af3f8546`.

## B - Ingress, correlated operation context and admission policy

**Intent:** End-to-end credential admission yields one immutable semantic snapshot and a separate generic raw-material context. Existing business operations see the same direct identities and permissions, while explicitly enabled capabilities may distinguish independent service and delegated user identity.

- [x] Generalize the existing bearer ingress and contribution model, retain trusted issuer/profile selection and contextual Group binding, and reject ambiguous or invalid source combinations before entry. Wire verified service and user candidates into correlation and initialize scope state before business service resolution.
- [x] Publish mediator provenance in `ClaimOrigin`, credentials grouped/ordered as today, a service semantic context and IAM provenance access. Derive and publish the compound-key credential-material dictionary only from successful admission; support lookup by origin, redact secret wrappers and test scope isolation and non-HTTP paths. Use the existing operation lifecycle rather than a parallel context registry.
- [x] Evolve route authorization and policies in the selected host, audit every existing endpoint (including anonymous/cookie entry points and Finance), and demonstrate permitted future b2/b3/projection modes through explicitly test-only capabilities. Preserve browser challenge/error behavior and enforce both cross-policy denial directions. Complete the coordinated frontend/proxy/request-budget changes from A using actual certificate-bearing credentials and boundary tests.

**Gate:** C4–C7 and C10 focused evidence through the real security chain and operation scope, existing IAM/Group/Finance and client protocol tests, module/route inventory validation; security failures cannot dispatch business effects or leak state. Real ingress parts of C10 are also exercised in D. Two-agent adversarial gate.

**Agent-verified B (2026-12-21):** Predecessor `d7d5ced2`. Candidate `a51a2e6c`. One bearer ingress snapshot (`VerifiedBearerIngress`) distinguishes anonymous, direct-user, service-only and delegated sources. `ShareWise-Delegated-Authorization` carries a forwarded IAM primary. Correlation admits at most one PRIMARY and one SERVICE, stamps `ClaimOrigin.mediator` on non-service evidence, and publishes `AdmittedCredentialMaterial` from the same snapshot. `IdentityContext` stays user/session for direct and delegated callers; `ServicePrincipalContext` holds the independent service identity. Default `@ApiAccess` remains direct-user; `SERVICE`/`DELEGATED` require explicit principals. Production inventory forbids extra caller modes. Test-only b2/b3/projection probes exercise permitted principals. Supplementary attestation still requires an IAM primary.

Verification (`testParallelism=24` where more than one class ran):
- `./mvnw -B -ntp -Punit-tests -pl shared -Dtest=AuthorizationContextTests,ServiceCredentialVerifierTests,VerifiedJwtPublicationTests,JwtCredentialCodecTests test` — BUILD SUCCESS (33 then 14+ on follow-up).
- `./mvnw -B -ntp -Punit-tests -pl iam-client -am -Dtest=IamClientCompositionTests -Dsurefire.failIfNoSpecifiedTests=false -DrequireUnitTests=false test` — BUILD SUCCESS (3).
- `./mvnw -B -ntp -Punit-tests -pl hosts/modulith -am -Dtest=DefaultIdentityContextTests,BearerSourceAdmissionTests,FullApplicationIamIngressTests,PhaseDIamIngressTests,ApplicationModuleStructureTests,GroupAuthorizationHttpTests,IamPasswordHttpTests,SupplementaryCredentialRouterTests -Dsurefire.failIfNoSpecifiedTests=false -DrequireUnitTests=false -DtestParallelism=24 test` — BUILD SUCCESS after follow-up (BearerSourceAdmissionTests 6, FullApplicationIamIngressTests 9).
- `git diff --check` — clean.

PostgreSQL IT/E2E and local k3d smoke are available in this environment (`deploy/scripts/k3d.sh`, `deploy/scripts/test-k3d.sh`). Phase B focused Unit closed the admission gate; IAM/Group/Finance HTTP E2E and Integration run with this checkpoint's remaining verification rather than being treated as absent. Full-suite Unit remains the H1 aggregate. Live proxy C10 and cert-manager PKI stay Phase D.

Self-review: Invalid combinations fail closed as `invalid_credential`; service denials on user routes are `403 access_denied`. Material is redacted (`OpaqueCredential`). Non-HTTP candidates have no compact bearer.

Independent review of `00aad18c`: both reviewers found no P1. Shared P2s: C7 did not hit real Groups/Finance routes; C4 delegated supplementary untested; C6 coinciding/ambiguous material untested; C10 service/delegated size unproven at ingress; service composition reached only by scan.

Follow-up `a51a2e6c`: real Groups/Finance 403s; delegated matching/mismatched attestation; issuer-qualified material lookup; over-budget service 4097 and delegated IAM 8193; `IamClientConfiguration` imports `ServiceCredentialConfiguration`; production inventory forbids `also()`/`principals()`.

Re-review of `a51a2e6c`: both reviewers marked prior P2s fixed; no remaining P1/P2. Residual P3s: `IdentityContext.mediator()` default empty; service-only + attestation uses `invalid_attestation`; service identity reconstructed from issuer prefix.

**Phase B closed** on `a51a2e6c`. Independent review: two adversarial passes on `00aad18c`, two on `a51a2e6c`.

## C - Outbound authenticated transport and resilience

**Intent:** Future authority client adapters can perform a bounded, authenticated read or appropriate service-only call using one common transport foundation, without cross-context coupling or speculative retries.

- [x] Choose/configure the HTTP client implementation under Spring RestClient and a supported Resilience4j dependency; refresh or regenerate the offline handoff rather than implementing a home-grown circuit breaker to avoid a dependency. Build reusable destination-scoped signing, optional direct-user delegation, verified HTTPS, bounded deadlines/resources and dependency-specific failure policy. Ensure actual HTTP client behavior (including defaults, redirects, retries, pool acquisition and cancellation) respects the whole-call budget.
- [x] Preserve narrow domain adapter ownership and typed failure contracts; provide fixtures usable by b2/b3 without implementing their production DTOs/endpoints. Use current scope/transaction constraints, demonstrate no multi-hop delegation, no raw-token leakage, no automatic replay of uncertain writes and no availability coupling to unrelated destinations. Keep local authority paths and triggers unchanged.

**Gate:** C9 real HTTPS and controlled failure evidence; dependency isolation/recovery and bounded timing (with nonflaky deterministic assertions where appropriate), safe retry/negative cases, architecture and build checks. Any unverified true deployment TLS aspects are assigned to D/b5 according to the specification. Two-agent adversarial gate.

**Agent-verified C (2026-12-22):** Predecessor `a51a2e6c`. Candidates `bc2825e9`, follow-up `173d5465`, close `c42f89d0`. Destination-scoped RestClient (`DestinationHttpClients` host factory, Resilience4j 2.2.0) signs a destination-audience Service JWT, optionally attaches the admitted direct IAM compact, uses verified HTTPS and `Redirect.NEVER`, rejects active consumer transactions before the wire, retries only replay-safe GET Unavailable except `circuit_open`, and classifies 401/403 as Denied. Non-2xx is Unavailable (`redirect` for 3xx, otherwise `http_error`); a null mapped body is `http_error`. IAM client imports published `shared::http` and `ServiceCredentialComposition`, not `http.internal`. Local IAM/Group ports stay unchanged.

Verification:
- `./mvnw -B -ntp -Punit-tests -pl shared -Dtest=DestinationHttpClientTests test` on `c42f89d0` — BUILD SUCCESS (7 tests, including 302 JSON body + same-host `Location: /v1/verify` with `verifyHits` unchanged).
- `./mvnw -B -ntp -Pe2e-tests -DtestParallelism=1 -Dit.test=IamHttpAuthenticationE2E,GroupHttpE2E,FinanceRouteAuthorizationE2E verify` on `173d5465` — BUILD SUCCESS (2+16+1). Parallel `testParallelism=24` hit a Tomcat bind race on `GroupHttpE2E`; serial is the recorded E2E evidence.
- `git diff --check` — clean.

PostgreSQL IT/E2E and local k3d (`deploy/scripts/k3d.sh`, `deploy/scripts/test-k3d.sh`) are available. Live proxy C10 and cert-manager PKI stay Phase D. Full-suite Unit remains the H1 aggregate.

Self-review: 3xx with a parseable JSON body was success under `HttpStatusCode::isError`; `onStatus(status -> !status.is2xxSuccessful())` plus a null-body guard close that hole. Redirect fixture Location is on-host `/v1/verify`.

Independent review of `bc2825e9`: no P1; P2s on path retarget, DI composition, deadline/retry budget, transaction guard, all-4xx-as-Denied, C9 redirect fixture. Follow-up `173d5465` closed those except 3xx-as-success. Re-review of `173d5465` still blocked C close on 3xx/mismatched-success. `c42f89d0` treats only 2xx as success. Both re-reviewers of `c42f89d0` marked the 3xx P2 fixed; no remaining P1/P2.

Residual P3s: replay-safe GET retries every Unavailable except `circuit_open` (including `redirect`); C9 expired-user / hang-partial / empty-2xx fixtures; denial-vs-breaker test issues one 403 rather than filling `minimumNumberOfCalls`; unused `HttpStatusCode` import.

**Phase C closed** on `c42f89d0`. Independent review: two adversarial passes on `bc2825e9`, two on `173d5465`, two on `c42f89d0`.

## D - Provisioning, cutover and real deployment integration

**Intent:** Exercise real certificate issuance, rollover and ingress for the existing runtime, with a declarative, reusable PKI foundation for future standalone/sharded deployments and no second JWT trust model on Compose.

- [x] Integrate pinned cert-manager and privileged one-time CA bootstrap into the existing local/deployment-shaped configuration. Provide protected root/trust distribution, approved signing-purpose and representative Transport leaf declarations, independent per-deployment material, readiness ordering, bounded renewal intervals and reload-compatible file mounts. Isolate disposable namespaces and trust; preserve existing persistent state on routine reconciliation.
- [x] Replace existing IAM/Group raw-key provisioning and wiring coherently across supported k3d and transitional Compose stacks. Trace release/image/CI configuration, host bootstrap and cleanup, smoke/bench fixtures, configuration settings and private/public material access. Preserve deployability and explicit non-destructive cutover; do not leave a fallback verification mode, obsolete image dependency or secret source that grants the wrong capability. Provide documented, bounded privileged Compose provisioning/renewal using the same file contract. Keep full transport conversion, Flux migration and cookie changes out of this phase.
- [x] Verify real developer/disposable stack behavior, PKI renewal without routine SSH, new/old signer semantics and root replacement with reissued leaves and actual withdrawal on all relevant consumers. The production overlay remains production-shaped until the separate deployment gate. Add/extend disposable smoke for real certificate-bearing browser traffic, representative service/delegated fixtures, denial paths and recovery. Confirm ordinary deployment preserves roots and data and no unintended authority/secret access is present.

**Gate:** C10–C13 deployed/recovery evidence and relevant infra tests; C1–C9 exercised at appropriate integrated boundaries; no permanent inconsistent runtime or unresolved cutover. If real platform execution is external, publish a reviewable handoff and stop before treating it as passed. Two-agent adversarial gate (reviewers must inspect both application and deployment integration, not just manifests).

**Agent-verified D (2026-12-22):** Predecessor `dce93173`. Candidates `cb9ceecc`, follow-ups `0c4ca678`, `72ac4851`, close `d0337587`. Pinned cert-manager `v1.21.4`. Per-namespace Credential Signing and Transport CAs (Secrets + public ConfigMaps); cert-manager Certificates issue IAM/Group/service-pattern/Transport leaves (`rotationPolicy: Always`, 7-day signing / 30-day Transport). Backend mounts directory Secret/ConfigMap files as `ca.pem`/`leaf.pem`/`active.pem`; CA private keys are not mounted; default SA cannot `get` the CA secret or `create` Certificates. k3d key-init Jobs/PVCs removed. Compose retains a shared CA (`credential-ca-init`, `ca.key` mode `0400`) and leaf jobs with `reissue` / `replace-ca`; public `ca.pem` must match the shared CA. Production overlay SAN-patches `iam-main`/`groups-main` and deletes unused service leaves. Authorization-smoke image includes the certificate factory it already called.

Verification:
- `python3 -m unittest deploy.tests.test_iam_keys deploy.tests.test_k3d_cluster deploy.tests.test_k3d_disposable deploy.tests.test_k3d_launch deploy.tests.test_k3d_versions deploy.tests.test_host_bootstrap deploy.tests.test_api_http_smoke` — OK.
- `./deploy/scripts/k3d.sh up` — cut over developer `sharewise` from key-init PVCs; Certificates Ready; repeat `up` preserved Credential CA UID `f6061d1e-57e0-49a5-9af2-2d01b4c4ba9e`.
- `./deploy/scripts/test-k3d.sh` on `d0337587` — success: origin HTTPS including 32KiB header budget, PKI mounts/isolation/in-place IAM leaf serial change without pod restart, IAM/Group/Finance API smoke with five distinct membership JWTs over max-count, C12 CA replace + HTTP 401 on a pre-replacement IAM JWT, persistence, authorization fixture, e2e job, teardown.
- `git diff --check` — clean.

Self-review: Live C10 count used five distinct `attest()` JWTs so Traefik+ingress hit `MAX_COUNT` rather than duplicate rejection. C12 requires HTTP 401 after root replacement. Compose established hosts fail closed with explicit `generate-if-absent` + `reissue` for both IAM and Groups.

Independent review of `cb9ceecc`: no P1; P2s on C10 dummy headers, C11 not in smoke, C12 openssl-only withdrawal, established Compose cutover. Follow-ups through `d0337587` closed those. Re-review of `d0337587`: both reviewers marked C10 distinct-count and C12 401 fixed; no remaining P1/P2.

Residual P3s at D close: C10 did not assert `len(set(distinct))==5` or pin `invalid_attestation`; no live four-scope at-limit combination; C12 IAM-only (no live old Group JWT) and Transport CA was `openssl verify` rather than a TLS handshake; C11 serial was the Secret API object; README `keys[]` rotation wording is Phase E; no daemon-free test for `replace_namespace_cas`.

**Phase D closed** on `d0337587`. Independent review: two adversarial passes on `cb9ceecc`, two on `0c4ca678`, two on `72ac4851`, two on `d0337587`.

H1-F later authorized and closed at `dd8dce64`. F5 closed the C10 `invalid_attestation` pin, C11 JWT `x5c` match against the renewed Secret, C12 same-session Group JWT withdrawal, hostname-verified Transport fixture, and daemon-free `replace_namespace_cas` tests. Remaining D items: README `keys[]` rotation (Phase E); full transport rollout (b5). C10 remains four same-scope membership JWTs rather than four distinct scopes.

## H1 - Aggregate implementation acceptance

Phases A–D, the `429186b2` follow-up, H1-F0 through H1-F6, and H1-G0 through H1-G6 are on the branch. Product F6 close is `dd8dce64`; G6-B product close is `6a0cc902` with residual `58f51a3b`. The 38 [PR #67](https://github.com/frederik-hoeft/min-favs-sharewise/pull/67) threads that were unresolved at H1-F0 are grouped into the H1-F batches below; those batches are closed on the branch. Original round-1 wording is in [h1-acceptance-review.md](h1-acceptance-review.md). The 18 threads still unresolved after the `bab039c0` re-review are in [h1-rereview.md](h1-rereview.md) and grouped as H1-G below; those product batches are closed. The 7 threads still unresolved after the `0fc2eb27` re-review are in [h1-round3-review.md](h1-round3-review.md) and grouped as H1-H below. Each implementation batch uses the two-agent adversarial gate.

Local H1 aggregate suites after G, two-agent review and live disposable k3d smoke are agent-verified. H1-H1 through H1-H4 and the JSON/FQCN follow-ups closed at `d2093b9b`. The maintainer accepted the implementation on 2026-12-23. Human CI review accompanied that acceptance. Phase E follows.

### H1 follow-up batches (PR #67)

- [x] **H1-F0 Archive:** Capture all unresolved PR #67 threads and the four review-summary bodies in [h1-acceptance-review.md](h1-acceptance-review.md). Record this grouping. Closed `647cc6b2` (predecessor `429186b2`). No product code.
- [x] **H1-F1 Contract and backlog ownership:** T09, T11, T21, and the D5/C12 Compose exception from T01. Specification D4/C9 and D5/C12 plus P9.2b1/b2/b3/b4 backlog entries record the split. Closed `af1b069b` (predecessor `647cc6b2`). Two adversarial reviews; P2 D5/P9.2b4 cutover wording and retry-copy drift fixed; re-review: no remaining P1/P2.
- [x] **H1-F2 PKIX / JWT correctness:** T02, T05, T07, T26, T28, T33, and T31 tests. Closed `aa030d8c` (predecessor `af1b069b`). Shared unit tests 160 passed; IAM/Groups client composition tests passed. Two adversarial reviews then a re-review: T26 factories moved out of shared main; `PkixTrust` no longer carries clock skew; signing snapshots use the validated path interval. No remaining P1/P2.
- [x] **H1-F3 Admission and claims structure:** T04, T16, T19, T20, T24. Closed `955e2524` (predecessor `aa030d8c`). One `Map<CredentialReference, RetainedCredential>`; supplementary collisions throw `SupplementaryCredentialRejected`; `findUniqueCredential` on IAM/Groups consumers. Two adversarial reviews: P1 stubs fixed; re-review no remaining P1. Residual P2: HTTP 401 `invalid_attestation` + no-entry-effect for two valid group JWTs that share issuer/profile/`jti` with different compact values.
- [x] **H1-F4 Destination HTTP outcomes:** T03, T22. Closed `716da7fc` (predecessor `955e2524`). Shared client reports Unavailable with wire status and a validated root `code`; 403 is not Denied; JsonMapper + `STRICT_DUPLICATE_DETECTION`; oversize bodies are not parsed. `DestinationHttpClientTests` 10 passed. Two adversarial reviews: no P1/P2. Residual P3: replay-safe GET still retries 403 Unavailable (classified retry is b2/b3); `Denied` remains 403-only for adapters.
- [x] **H1-F5 Deploy, k3d smoke, Compose cleanup:** T06, T38, T01 code, T08. Two commits. **F5-A** closed `a5b139bf` (predecessor `716da7fc`): `wait_reissued_leaves` proves CA/key/SAN before consumer restart; IAM/Groups JWT `x5c` matches renewed Secrets; C12 same-session refresh, unexpired Group `invalid_attestation`, group listing + Finance recovery, hostname-verified Transport fixture. Residual: live C9 delegated `DestinationHttpClient` and Service JWT issuance (service certs not mounted on this host); C10 is four same-scope membership JWTs. **F5-B** closed `695693fc` (predecessor `a5b139bf`): remove cross-format Compose rollback skip; `api-http-smoke.py` remains the entry; `http_smoke` holds runtime/http/credentials/groups/finance/cli with private workspace cleanup. `test_k3d_pki`, `test_api_http_smoke`, `test_deploy_script` passed. Two adversarial reviews then re-review: no P1/P2.
- [x] **H1-F6 Maintainability:** T10, T12–T15, T17, T18, T23, T25, T27, T29–T32, T34–T37, and T14 as the umbrella comment rule. Two commits after F2–F4. **F6-A** closed `70043dd2` (predecessor `695693fc`): FQCN → imports in admission, PKIX, signing and destination HTTP. **F6-B** closed `dd8dce64` (predecessor `70043dd2`): per-layer header-budget SSOT in `docs/stack/security.md#http-header-budgets`, shared `sharewise-http-headers.properties` imported by the modulith host, JavaDoc/inline rationale on PKIX, correlation and signer refresh. Compile of shared/IAM/modulith passed. Two adversarial reviews then re-review: no P1/P2. Residual: stale 4 KiB IAM bound in architecture/dev docs (Phase E); proxy header buffers not in the SSOT table.

**H1-F closed** on `dd8dce64`. Independent review: two adversarial passes, and re-review where required, on each F1–F6 increment. F0 had no product code.

Open residuals after F6 that the `bab039c0` re-review kept open were grouped as H1-G (closed below). Phase E (README rollback, proxy header buffers, stale 4 KiB docs), F4 GET-retry of 403 Unavailable and adapter-only `Denied` (b2/b3), and full transport (b5) remain.

Thread-to-batch map: [H1 follow-up grouping](h1-acceptance-review.md#h1-follow-up-grouping). Round-2 map: [H1-G follow-up grouping](h1-rereview.md#h1-g-follow-up-grouping).

### H1-G follow-up batches (PR #67)

- [x] **H1-G0 Archive:** Capture the 18 unresolved PR #67 threads and the two round-2 review-summary bodies in [h1-rereview.md](h1-rereview.md). Record this grouping. T38 is covered by F5 `wait_reissued_leaves` / `assert_leaf_material`; resolve that GitHub thread. Closed `b5248060` (predecessor `bab039c0`). No product code.
- [x] **H1-G1 Admission collision:** T04. Unattributed `SupplementaryCredentialRejected` for two valid Group JWTs that share issuer/profile/`jti` with different compact values. HTTP 401 `invalid_attestation` with no index, both header orders, no entry-service effect. Predecessor `b5248060`. `AuthorizationContextTests` 14 passed; `GroupAuthorizationHttpTests` 9 passed including both orders plus a destination membership token so a false admission would execute. Two adversarial reviews: no P1/P2.
- [x] **H1-G2 Destination HTTP bounds:** T22. Finite bound on successful `.body()` deserialization. Abort oversized error streams instead of draining on close. Tests: oversized otherwise-valid success JSON; chunked oversized error. Distinct from the b2/b3 monotonic budget. Predecessor `3e1563eb`. `DestinationHttpClientTests` 12 passed. Two adversarial reviews: no P1/P2.
- [x] **H1-G3 Signer names and JWT headers:** T26, T47. Move `CATEGORY_IAM`/`GROUPS` and `PURPOSE_ACCESS`/`MEMBERSHIP` to IAM/Groups. Shared keeps wire-format parse and Service protocol identity. Prefer an explicit supported-header allowlist if it preserves ES256 + typed header + leaf-first `x5c`. Predecessor `923afa2e`. Closed `0757abae`. `JwtCredentialCodecTests` 20, IAM/Groups client composition tests passed. Two adversarial reviews: no P1/P2. Follow-up `58f51a3b` moved `IamSignerNames`/`GroupSignerNames` into `identity.internal` and `groups.internal.authorization` so unnamed published-API inventories stay unchanged.
- [x] **H1-G4-A Smoke false-positive guards:** T39. Backend pod UID, container ID and restart count around C11 renewal; IAM/Group expiry immediately before and after each C12 negative request. Predecessor `0757abae`. `BackendIdentityTests` passed. Two adversarial reviews: no P1/P2.
- [x] **H1-G4-B Smoke acceptance remainder:** T06. C9 real admitted IAM through the real outbound client/service signer and recipient admission; C10 four distinct valid supplementary JWTs plus relevant primary/service/delegated proofs; C11/C12 representative Service JWT renewal and old-trust withdrawal via a cohesive test-only composition. No production verify endpoints and no b5 transport rollout. Predecessor `69c7f8e2`. `DestinationHttpClientTests` 15, `ReloadingServiceJwtCompositionTests` 2, `IamClientCompositionTests` 4, `BearerSourceAdmissionTests` 7, `GroupAuthorizationHttpTests` 10, `test_api_http_smoke` 37 passed. Two adversarial reviews then re-review: no remaining P1/P2. Residual P3: the two mediator guards are not independently pinned.
- [x] **H1-G5 Smoke tooling:** T40, T41. After G4. Outer private workspace for exported credentials, cleaned on failure even with `--keep`. Extract PKI lifecycle from `smoke.py`; keep `test-k3d.sh` as the entry; reuse `http_smoke` helpers. Preserve daemon-free tests. Predecessor `041cc878`. `test_k3d_disposable`, `test_k3d_pki`, `test_api_http_smoke` passed (87). Two adversarial reviews: no P1/P2. Residual P3: daemon-free `--keep` cleanup pin is a source grep.
- [x] **H1-G6 Maintainability:** T12, T42–T46, T48. Two commits after G2. **G6-A** closed `0afbdf72` (predecessor `cb7c520c`): remaining FQCNs in touched security/test code; `AGENTS.md` rule next to no-`var`; rename `PROBLEMS` to `JSON`. Focused tests passed. Two adversarial reviews: no P1/P2. **G6-B** closed `6a0cc902` (predecessor `0afbdf72`): inline rationale on `DefaultDestinationHttpClient` (including the 8192-byte body cap), `JwtCredentialClaims`, and `OperationDirectUserCredentialSource`. Two adversarial reviews then re-review: no remaining P1/P2.

**H1-G closed** on `58f51a3b` (G6-B product `6a0cc902`). Independent review: two adversarial passes, and re-review where required, on each G1–G6 increment. G0 had no product code.

Open residuals after G that the `0fc2eb27` re-review kept open were grouped as H1-H (closed above). Phase E owns README rollback, proxy header buffers and stale 4 KiB / configured-key docs. GET-retry of 403 Unavailable and adapter-only `Denied` stay b2/b3, as does the remaining composed operation-source → outbound client → recipient admission case (T06). Full transport stays b5. Recorded P3s: two mediator guards not independently pinned; daemon-free `--keep` cleanup is a source grep; Compose leftover raw-key volume wrap; `DefaultIdentityContext` service evidence via issuer prefix; C12 live IAM withdrawal does not pin `invalid_credential`.

Thread-to-batch map: [H1 follow-up grouping](h1-acceptance-review.md#h1-follow-up-grouping). Round-2 map: [H1-G follow-up grouping](h1-rereview.md#h1-g-follow-up-grouping). Round-3 map: [H1-H follow-up grouping](h1-round3-review.md#h1-h-follow-up-grouping).

### H1-H follow-up batches (PR #67)

- [x] **H1-H0 Archive:** Capture the 7 unresolved PR #67 threads and the round-3 review-summary body in [h1-round3-review.md](h1-round3-review.md). Record this grouping. T01 and T10 wait for Phase E. No product code. Closed `9355475e` (predecessor `0fc2eb27`).
- [x] **H1-H1 Strict outbound JSON:** T49. `StrictJson` is the shared deserialization policy for REST ingress (`StrictJsonConfiguration`) and destination HTTP (`DefaultDestinationHttpClient`). Rejects incorrect scalar types, lossy numeric conversion, unknown DTO properties, duplicates and null primitives. Malformed 2xx is Unavailable with preserved wire status. `DestinationHttpClientTests` 16, `StrictJsonTests` 1 passed. Two adversarial reviews: no P1/P2. Residual P3: host `spring.jackson.*` restates four of the flags. Closed `3685d4b6` (predecessor `9355475e`). Follow-up `1fde278b`: `EnumFeature.FAIL_ON_NUMBERS_FOR_ENUMS`, split malformed-success payloads, removed duplicate host `spring.jackson.*` flags. Two adversarial reviews: no P1/P2.
- [x] **H1-H2 FQCN final pass:** T12, T42. Named leftovers at `0fc2eb27` imported (`Set`/`Map`/`ArrayList`/`Arrays`/`ZoneId`/`SecureRandom`). Kept Nimbus vs JDK `Base64`. Also cleaned `ReloadingJwtSignerTests` and `FullApplicationIamIngressTests`. `JwtCredentialCodecTests` 20, `ReloadingJwtSignerTests` 7, `IamClientCompositionTests` 4 passed. Two adversarial reviews: no P1/P2. Residual P3: unnamed FQCNs in unrelated E2E/persistence tests. Closed `0002c1d9` (predecessor `3685d4b6`). Follow-up `d2093b9b`: remaining FQCNs in changed Java (HttpHeaders, ArrayList, JwtSignerPolicy, Jackson/Spring/Jakarta types, OptionalInt/ChronoUnit, ZoneOffset, Function, Collections). Kept `Class.forName` strings, `{@link}` FQCNs, and `java.util.Base64` next to Nimbus. Two adversarial reviews: no P1/P2.
- [x] **H1-H3 Renewal-fixture clock:** T50. Shared `MutableClock` on `ReloadingJwtSigner`, `DestinationHttpClients` and the recipient verifier. Original Service JWT is issued at `NOW+59s`, reload at `NOW+1m`; previous compact is still unexpired. `ReloadingServiceJwtCompositionTests` 2 passed. Two adversarial reviews: no P1/P2. Predecessor `0002c1d9`.
- [x] **H1-H4 b2/b3 composed-admission handoff:** T06. Recorded on P9.2b2/b3 and the discussion record: real remote adapters, exact original operation-admitted IAM forwarding, recipient capability and mediator provenance, no multi-hop, including negative paths. No extra DestinationHttpClient composition. Two adversarial reviews: no P1/P2. Predecessor `0be2ce58`.

### Aggregate checks

- [x] Review the complete branch against all D1–D5 decisions and C1–C13 acceptance cases, including all changes, unused/obsolete paths, and regressions through existing entry points. Run the full applicable suites with the configured worker count, client type/lint/tests/build/export as appropriate, CI, module/architecture checks, deployment and real PKI/TLS smoke. Use actual PostgreSQL E2E and real Kubernetes/Compose where required; record results separately from static/mock evidence.
- [x] Obtain two independent adversarial reviews of the complete integrated implementation as well as per-phase reports. Apply the same review/correction/re-review protocol until no unresolved substantive defect remains. The aggregate reviewers must trace whole-system call paths across phases, not rely on each phase's result.
- [x] Publish integrated diff and reproducible acceptance evidence. Human runs applicable external integration/CI, local deployment smoke and manual acceptance, reviews the integrated behavioral result and approves it (or directs corrections). Any new implementation follow-up requires the two-agent gate. Do not move to steady-state reconciliation until the implementation is accepted.

**Agent-verified H1 aggregate (2026-12-23):** Predecessor `2ace9919` (plan-status commit after F6-B `dd8dce64`). Candidate `32569865`. Merge-base with `origin/main`: `ce21957b`. The maintainer authorized local aggregate checks while re-reviewing PR #67 and CI.

Full Unit on `2ace9919` failed `PrimaryAccessTokenIssuerTests.issuedJwtRoundTripsThroughProductionVerifierAndCarriesCorrectPrimaryClaims`: the wrong-CA case constructed a signer (`Issued.signer`) so `PkixJwtSignatureService` threw `IllegalStateException` before `verifyPrimary`. `32569865` verifies the already-issued JWT with `Issued.verifier` against the foreign CA. Product signing/verification code is unchanged.

Verification (`testParallelism=24`):
- `./mvnw -B -ntp -Punit-tests -DtestParallelism=24 clean verify` from `src/backend/sharewise` — BUILD SUCCESS (shared 161, iam-client 3, iam 35, groups-client 8, groups 53, finance 214, modulith 494; 968 tests).
- `./mvnw -B -ntp -Pintegration-tests -DtestParallelism=24 clean verify` — BUILD SUCCESS (152 tests, PostgreSQL at `postgres:5432`).
- `./mvnw -B -ntp -Pe2e-tests -DtestParallelism=24 clean verify` — BUILD SUCCESS (325 tests, including `GroupHttpE2E` 16).
- `cd src/frontend && npm run lint && npm run typecheck && npm run test:typecheck && npm run test` — 0 eslint errors (4 pre-existing unused-var warnings in `finance-pages.test.tsx`); typecheck passed; 742 tests passed.
- `python3 -m unittest discover -s deploy/tests -p 'test_*.py'` — 290 tests OK, 7 skipped.
- `./deploy/scripts/k3d.sh up` — cluster ready at `https://localhost:28443` (cert-manager v1.21.4).
- `./deploy/scripts/test-k3d.sh` — passed: HTTPS origin, PKI mounts/isolation, IAM/Groups/Finance API, C12 CA replace with old IAM/Group withdrawal and recovery, persistence, private fixture, in-cluster e2e job, developer namespace unchanged, disposable namespaces removed.
- `git diff --check` — clean.

The first live smoke failed because kubelet had not yet projected a rotated `iam-signing` Secret into `/run/iam/private/leaf.pem`, then because Traefik had not yet served `/api/system/v1/health` after the C12 backend restart. Smoke now waits for mounted serials to match Secrets and retries origin health. Daemon-free `test_k3d_pki` and `test_k3d_disposable` ProjectedLeafMountTests / OriginHealthWaitTests passed.

CI and manual browser/deployment acceptance remain the human gate. Frontend `build` / `build:static` were not re-run (no UI/routing/export change in this increment).

Self-review: No product trust bypass. The Unit failure was a test constructing a signer against withdrawn trust; the product correctly refuses that construction. Reviewers A and B independently traced D1–D5 / C1–C13 on `ce21957b..2ace9919` and reported no blocking defect. Re-review of `32569865`: both marked the issuer-test correction as test-layer only; no remaining P1/P2. Residual P2/P3s after F6 are unchanged. Optional P3s from aggregate review (Compose leftover raw-key volume wrap in `init-jwt-keys.sh`; `DefaultIdentityContext` service evidence via issuer prefix) stay deferred.

Independent review: two adversarial passes on `ce21957b..2ace9919`, two re-reviews of `32569865`. Both: NO BLOCKING DEFECT.

Human H1 acceptance, CI and Phase E remain. Live disposable k3d smoke is agent-verified.

**Agent-verified H1 aggregate after H1-G (2026-12-23):** Predecessor `bab039c0`. Candidate `58f51a3b` (G6-B `6a0cc902`, G3 residual keeping signer names internal). Merge-base with `origin/main`: `ce21957b`. The maintainer authorized remaining H1-G batches and the post-G aggregate re-run.

Verification (`testParallelism=24`):
- `./mvnw -B -ntp -Punit-tests -DtestParallelism=24 clean verify` from `src/backend/sharewise` — BUILD SUCCESS (shared 168, iam-client 4, iam 35, groups-client 8, groups 53, finance 214, modulith 497; 979 tests).
- `./mvnw -B -ntp -Pintegration-tests -DtestParallelism=24 clean verify` — BUILD SUCCESS (152 tests, PostgreSQL at `postgres:5432`).
- `./mvnw -B -ntp -Pe2e-tests -DtestParallelism=24 clean verify` — BUILD SUCCESS (325 tests, including `GroupHttpE2E` 16).
- `cd src/frontend && npm run lint && npm run typecheck && npm run test:typecheck && npm run test` — 0 eslint errors (4 pre-existing unused-var warnings in `finance-pages.test.tsx`); typecheck passed; 742 tests passed.
- `python3 -m unittest discover -s deploy/tests -p 'test_*.py'` — 303 tests OK, 7 skipped.
- Existing developer cluster `sharewise-local-k3d` Ready at `https://localhost:28443` (cert-manager v1.21.4); `k3d.sh up` was not repeated.
- `./deploy/scripts/test-k3d.sh` — passed: HTTPS origin, PKI mounts/isolation, IAM/Groups/Finance API, C12 CA replace with old IAM/Group withdrawal and recovery, persistence, private fixture, in-cluster e2e job, developer namespace unchanged, disposable namespaces removed.
- `git diff --check` — clean.

CI and manual browser/deployment acceptance remain the human gate. Frontend `build` / `build:static` were not re-run (no UI/routing/export change in this increment).

Self-review: No product trust bypass. Unattributed same-`jti` collisions certify pre-entry and map to HTTP 401 `invalid_attestation` with no index. Destination HTTP caps success and error bodies at 8 KiB independently of inbound JWT budgets and does not retry `circuit_open`. IAM/Groups signer names stay in `*.internal`.

Independent review: two adversarial passes on `ce21957b..58f51a3b`. Both: NO BLOCKING DEFECT. No product follow-up; recorded P3s stay deferred.

Human H1 acceptance, CI and Phase E remain. Live disposable k3d smoke after G is agent-verified.

**H1 closed** on `d2093b9b` (H1-H4 product `c5674bdb`, JSON follow-up `1fde278b`, FQCN follow-up `d2093b9b`). The maintainer reviewed the implementation, including the JSON and FQCN follow-ups, and accepted it on 2026-12-23. Agent-verified aggregates after F6 and after G, plus focused H1-H checks, stand as the recorded suite evidence. Human CI review accompanied that acceptance. Phase E may start.

## E - Documentation reconciliation

**Intent:** Describe the actually implemented system and supported operating procedures, rather than duplicate the specification or narrate the migration history.

- [x] Follow the documentation skill and reconcile verified credentials, distributed authorization, security stack, app/DI/transaction boundaries and deployment/development/test/CI guidance where affected, including certificate/secret ownership, renewal/replacement, non-Kubernetes provisioning, header budgets and migration/rollback constraints. Remove stale configured-key/key-init, issuer profile, admission and trust descriptions; reconcile downstream Phase 9 consumers and acceptance contracts without marking their future behavior implemented. Cover actionable runbooks and exact commands verified against the actual deployment tooling.
- [x] Validate links, examples and consistency across the entire affected doc set; repeat any tests needed by further code/infra corrections. If this phase introduces implementation work, it too requires the two independent adversarial reviewers before closing.

**Gate:** Documentation accurately reflects accepted behavior, all changes reviewed and verification consistent. The implementation and steady-state docs do not contradict the intended downstream integration contracts.

**Agent-verified E (2026-12-23):** Predecessor `d2093b9b`. T01 qualifies `deploy/host/README.md` ordinary rollback as same-format PEM; the university Compose instance is playground data, K3s is the replacement platform, credentials need not survive, optional DB dump/restore only. T10 adds Compose Nginx `large_client_header_buffers 4 32k`, Traefik 1 MiB body buffering with no extra header cap, and static Nginx 16 KiB off the `/api` path to `docs/stack/security.md#http-header-budgets`, with backlinks in those files. Steady-state docs replace `keys[]` / 4 KiB IAM / configured-key rotation with PKIX CA+leaf PEM, 8192 IAM / 4096 service HTTP bounds, and exact Compose `reissue` / `replace-ca` commands plus backend restart for CA withdrawal. Phase 9 foundation records the D5/C12 Compose exception; P9.2b2/b3/b5 remain later work.

Verification: `git diff --check` clean. No product Java change; focused documentation/config comments only.

Self-review: Admission prose now matches untrusted `typ` routing, `@ApiAccess` modes, and service-only correlation. CA replacement claims withdrawal only after backend restart.

Independent review: two adversarial passes, then re-review of P2 corrections (bearer selection, security-stack admission, correlation, Compose replacement commands and restart). Both: NO BLOCKING DEFECT.

**Phase E closed** pending human review of this documentation increment. Do not start H2 until the maintainer accepts Phase E.

## H2 - Final independent review and merge authorization

- [x] Independent full merge-request review per the repository workflow on the exact integrated revision, including security, architecture, integration, deployment and test quality. The two-agent phase gates do not replace this separate final review. Resolve findings, obtain required re-reviews and revalidate affected checks; repeat implementation reviews for code corrections, acceptance for behavior changes, and documentation reconciliation as required.
- [x] Human verifies recorded acceptance, remaining risks and complete integrated diff, including the required real smoke/manual evidence or expressly authorized documented exception. Only then mark P9.2b1/b4 complete in a final reviewed commit and obtain explicit merge authorization.

## Phase evidence record

Record for every phase: predecessor and reviewed resulting revision/tree, scope and requirement/case coverage, exact verification commands and worker count, outcomes and unavailable checks, self-review findings/dispositions, both independent subagent reports with revision and follow-up evidence, remaining prerequisites and human gate status. In a patch-based environment publish durable clean-replay deltas with the repository's required digests/tree identities and ordered manifest. Keep test artifacts, secrets, extracted toolchains and ephemeral environment configuration outside the tracked changes.

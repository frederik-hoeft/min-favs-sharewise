# P9.2b6 - Implementation plan

**Status:** H0 named-client D1/D2 accepted. Phase C documentation reconciled for maintainer review; H2 pending. **Contract:** [Specification](specification.md). **Workflow:** [AI development workflow](../../../development/ai-development-workflow.md) **autonomous implementation extension**.

Implement on dedicated branch `task/p9.2b6-http-middleware` from accepted main containing P9.2b2/b3 (PR #69, `abc86a82`). Baseline product revision `fe16f133`. This is a standalone preparation for P9.6b, not part of Finance projection implementation. Keep the branch coherent and maintain existing authority behavior at every checkpoint.

**Autonomous authorization** (2026-12-29): the maintainer approved autonomous execution of Phases A and B through the H1 aggregate implementation-acceptance gate. **S0 named-client D1/D2** was accepted 2026-12-30; the maintainer authorized the established autonomous workflow through S1–S3, still stopping at H1 and H2. Phase C waits for H1. Two independent adversarial reviewers remain required after every implementation increment.

## Execution and verification

Before each increment open and follow the complete [AGENTS.md](../../../../AGENTS.md), [engineering quality](../../../../.agents/skills/engineering-quality/SKILL.md) and [autonomous review](../../../../.agents/skills/autonomous-review/SKILL.md) skill, and the [documentation](../../../../.agents/skills/documentation/SKILL.md) skill for documentation changes. Read the [HTTP architecture](../../../architecture/inter-service-http.md), [DI architecture](../../../architecture/dependency-injection.md), [b2/b3 specification](../p9.2b2-b3-remote-authority/specification.md), [P9 foundation](../../integration/phase-9-foundation.md) and relevant tests. Trace actual public factory/host composition, request capture, caller-thread guards, optional delegation, attempt classification, cancellation and per-destination cleanup, not only the changed dispatch classes. Favor the existing continuations and tested handlers over a replacement abstraction; maintain one client implementation. Seek approval for material deviations from the contract.

Unit tests belong in the owning Maven artifact; use controlled collaborators for ordering, retry, failure and lifecycle. Real HTTPS tests prove credential, transport and typed response guarantees; actual remote-authority E2E proves existing admission and persistence integration. Follow [test development guidance](../../../development/tests.md). Example narrow commands from `src/backend/sharewise`:

```bash
./mvnw -B -ntp -pl shared -am -Punit-tests -Dtest=DispatchHandlerTests \
  -Dsurefire.failIfNoSpecifiedTests=false -DrequireUnitTests=false clean verify
./mvnw -B -ntp -Pe2e-tests -Dit.test=RemoteAuthorityAcceptanceE2E,FinanceRemoteGroupAuthorizationE2E,GroupRemoteIdentityReconciliationE2E verify
```

Read the gitignored `.agents/local.toml` for the developer's `testParallelism` (ask and wait if missing/invalid). Run the [full-suite gate](../../../../.agents/skills/autonomous-review/SKILL.md#full-suite-gate) at unchanged baseline, aggregate acceptance and final review as applicable, and focused checks at every increment. Record unavailable checks separately from actual failures. Do not weaken tests, dependency versions or production behavior to accommodate incomplete tooling. Use synchronization/observed transport states for timing-sensitive tests, not subsecond cold-start assumptions; confirm representative regressions genuinely fail.

## H0 - Specification and plan approval

- [x] Maintainer approves the composer model (0..n logical factories with required next, exactly one adapter, at least one attempt factory, `Optional` next only on attempt factories, duplicate priorities rejected in a scope), independent worker-pool vs bulkhead sizing, the authority and service-delivery factory sets, and sequencing with P9.6b. Superseded for composition encoding by the named-client D1/D2 revision below.
- [x] Maintainer accepts the named-client D1/D2 revision (registrations own membership and order, templates replace `InterServicePipeline`, narrow SPI, T09–T11) before S1 removes the enum from Java. Accepted 2026-12-30; autonomous S1–S3 authorized.
- [x] Record approved revision, workflow authorization (autonomous A–B through H1), commit/publish approved documents to the task branch, configure local testing and validate unchanged baseline.
    Unchanged product baseline on predecessor `fe16f133`, `testParallelism=24`: shared HTTP/JWT Unit 93, remote-adapter Unit 55, admission/verify HTTP Unit 22, remote-authority E2E 14; all passed. Full-suite gate remains for H1.
- [x] Identify actual host composition and call sites; coordinate shared-library dependency, gateway identity and protocol requirements with P9.6b without implementing that host here. Call sites are `InterServiceHttpClients.create` (tests and remote adapters); production `ShareWiseApplication` does not register the client.

## Every implementation increment: mandatory independent adversarial review

Applies to A–C, S0–S3, all focused implementation follow-ups and any integration or documentation correction, whether or not autonomous execution is authorized. The gate is required for **each focused increment**, not merely after the combined implementation. The agent must:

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
   purpose and its place in inter-service HTTP and gateway integration; not a list of
   suspected defects or prescribed review targets>.

   Return concrete findings with severity, code location, triggering
   condition, consequence and suggested correction where possible.
   Distinguish demonstrated defects and missing contractual evidence
   from preferences, and state actual verification limitations.
   ```

4. Evaluate both reports independently against the code/contract and deduplicate only after receiving them. Address confirmed substantive findings, record evidence-based dispositions for other findings, add regression tests, rerun affected checks, and obtain **two fresh independent adversarial reviews of the revised candidate** whenever the candidate changes substantively to close the gate. They must review the revised integration, not only confirm the previously identified defects. Do not suppress new findings in re-review or defer a known substantive defect to an unrelated phase. A required acceptance check that is unavailable remains open; any explicitly agreed deferred gate must be recorded with the remaining evidence and dependencies.
5. Record predecessor/resulting revision, changes and covered acceptance IDs, commands and actual outcomes, self-review and both independent reports/dispositions, regression evidence, remaining limitations and approval status in the plan or linked task-local records. Commit and publish the reviewed increment. Provide an actual human-reviewable diff and status before beginning subsequent work. In the default workflow obtain human acceptance of each increment; with recorded autonomous authorization, successful agent gates permit continuation until a mandatory human gate. Either way stop for material decisions, unmet prerequisites or blocking defects.

For patch-based execution, provide an incremental binary-capable Git patch (intended commit message, predecessor/resulting source tree, SHA-256), verify clean replay against the predecessor and the resulting tree, keep incremental checkpoints recoverable, and supply cumulative diff/ordered manifest at human gates. Do not include toolchains, secrets, generated build outputs or gitignored local settings in patches. Never assume a rebased or externally revised tree matches the last checkpoint.

## Phase A - Composer and authority factory set, unchanged behavior

**Covers:** D1, D3; P92B6-T01, T02, T06, T08. **Prerequisite:** H0.

- [x] Extract chain construction from `DestinationRuntime` into a composer that sorts priority-ordered factories. Enforce only cardinality: zero or more logical handlers (required next), exactly one adapter, at least one attempt handler (`Optional` next). Duplicate IDs or duplicate priorities in a scope, two adapters, or zero attempt handlers fail at construction. Attempt factories enforce whether next must be present or empty. Worker pool size is independent of bulkhead permits. Preserve one resource-owning runtime per destination.
- [x] Split retry from the attempt gate and the once adapter so guards, interruption and attempt counting do not live on `RetryHandler`. Allocate a circuit breaker only from the breaker factory. Half-open probes that must not loop are non-retryable outcomes from the breaker handler.
- [x] Point `InterServiceHttpClients.create` at the authority factory set without changing observed behavior or requiring a Spring application context. Keep request capture on the client. Ensure invalid composition and partial construction cannot leak resources.
- [x] Add deterministic composition tests with shuffled registration, isolated factory `next` rules and controlled continuations; retain existing retry/breaker, cancellation, credential, concurrency and lifecycle coverage. Verify both real authority consumers still use the same path.

**Agent checkpoint (A):** predecessor `12553cfc`, resulting `a9660ecb` after review follow-ups. Two independent adversarial reviews at `4794c387` and two re-reviews at `6de588ea` / `84d944c8`. Confirmed findings fixed: factory-owned breaker allocation, half-open `NOT_RETRYABLE` evidence, gate-owned interrupt, duplicate logical ids. Remaining recorded gaps: worker-pool vs bulkhead is proven on the policy record, not a runtime executor probe; T05 concurrent mixed-group SERVICE_DELIVERY load is Phase B.

**Gate:** Shared Unit and real-HTTPS tests including `DispatchHandlerTests`, `InterServiceRetryBreakerTests`, `InterServiceConcurrencyTests`, `InterServiceLifecycleTests`, `InterServiceCredentialTests`, `InterServiceTimeoutTests`, `InterServiceResponseContractTests` and `ReloadingServiceJwtCompositionTests`; IAM/Groups client Unit/composition and focused remote authority E2E; module architecture checks and diff check. **Mandatory two-agent adversarial gate**, then human review unless explicitly authorized otherwise.

Suggested commit: `P9.2b6-A: Compose destination middleware with unchanged authority defaults`

## Phase B - Service-delivery factory set

**Covers:** D2–D3; P92B6-T03 to T08. **Prerequisite:** Accepted/checkpointed A.

- [x] Publish the service-delivery factory set (bulkhead, once adapter, attempt gate, prepared attempt) through `shared::http`. Do not add a disabled-breaker policy flag. A destination without retry or breaker simply omits those factories and their resources.
- [x] Expose service-only host composition through the existing shared public APIs without a relational context or dummy admitted user. Reuse PKIX signer, destination trust and strict response contracts; retain process/JVM startup requirements and host cleanup.
- [x] Verify T03–T07 with deterministic handlers and real HTTPS: one-attempt gate behavior, retry without a breaker factory, mixed healthy/failing groups on one URL with no circuit-open, independent destinations, and gateway-shaped signed calls. Do not treat this fixture as real gateway/shard/broker acceptance.
- [x] Audit existing host composition, caller APIs, architecture checks, cancellation, guard and response regressions. Leave gateway adapter, broker decisions and certificate/transport provisioning to P9.6b; document the public factory-set contract for that owner.

**Agent checkpoint (B):** resulting `caba08b4`. Two independent reviews of `444d3720` plus two re-reviews of `36d891c6`. Follow-ups: `DispatchRecipes` lists, once-attempt 503 (`hits==1`), capture then attempt-gate rejection, interrupt after client construction, JWT/JTI on `/v1/verify`, composer retry-without-breaker, problem `code` on 503. Remaining: T05 concurrent mixed-group/stall cancellation on SERVICE_DELIVERY (serial 8×503 then echo is locked); T04 HTTPS through a resource-owning runtime (composer-level retry-without-breaker is locked); T07 TLS/reload still evidenced on the AUTHORITY composition.

**Gate:** All Phase A suites affected by the new composition; focused new T03–T07 cases including real HTTPS, full existing remote-authority acceptance paths, module structure and diff checks. **Mandatory two-agent adversarial gate**, then human review unless authorized otherwise.

Suggested commit: `P9.2b6-B: Publish service-delivery HTTP factory set`

## H1 - Aggregate implementation acceptance

- [x] Agent: complete cumulative self-review and two independent adversarial reviews of A–B against the approved contract and existing system, fix findings, run full applicable suites with the maintainer's `testParallelism` and publish exact evidence.
    HEAD `caba08b4`, `testParallelism=24`: Unit `clean verify` 512 tests; Integration `clean verify` 152 tests; E2E `clean verify` 341 tests; all BUILD SUCCESS. Focused remote-authority E2E 14 tests also passed after Phase B. Frontend suites were not run (no UI change). Phase C documentation waits for maintainer H1.
- [x] PR #73 follow-up (breaker ownership, T04–T07/T06 evidence): two independent reviews plus two close-reviews. `CircuitBreakerHandlerFactory` owns config and a diagnostic `Supplier<String>`; `DestinationRuntime` no longer holds Resilience4j types. SERVICE_DELIVERY fixture is messaging-gateway + Finance audience with no user-credential source. T04 keeps composer forbidden-replay and one signed HTTPS retry without a third `InterServicePipeline`. Focused shared Unit 89 tests, `testParallelism=24`, BUILD SUCCESS.
- [x] PR #73 re-review follow-up: mixed SERVICE_DELIVERY isolation is separate from transport cancellation; `InterServiceTimeoutTests` cancellation (aborted peer write and permit restore) is parameterized for both factory sets; `retryWithoutBreaker` lives on an internal test fixture using a package-private `RuntimeFactory` seam; constructor rollback asserts the first runtime is closed; the wider destination admits a second in-flight call while the tight destination is saturated. Focused shared Unit 39 tests, `testParallelism=24`, BUILD SUCCESS.
- [x] Agent S0–S3: named-client implementation through the H1 aggregate. HEAD `b8bdc899`, `testParallelism=24`: Unit `clean verify` 512 tests; Integration `clean verify` 152 tests; E2E `clean verify` 341 tests including remote-authority 14 (`RemoteAuthorityAcceptanceE2E` 2, `GroupRemoteIdentityReconciliationE2E` 5, `FinanceRemoteGroupAuthorizationE2E` 7); all BUILD SUCCESS. Frontend suites were not run (no UI change). Phase C documentation waits for maintainer H1.
- [ ] Maintainer: after S0–S3, review implementation, run CI, relevant local k3d smoke and manual real-HTTPS/composition acceptance (including a destination that omits the breaker factory, two named clients, and qualified IAM/Groups bindings). The normal modulith smoke selects local authority ports, so supplement it with actual remote-provider evidence and do not claim smoke alone proves this change. Stop for mandatory human acceptance.

## S0 - Named-client specification

**Covers:** revised D1, D2; T09–T11 added. **Prerequisite:** PR #73 architectural follow-up (2026-12-30).

- [x] Rewrite D1/D2 for named clients, registration-level ordering, templates, destination-binding factory inputs and the narrow `shared::http` SPI. Align the plan, backlog P9.2b6 summary and P9.6b pointer. Do not leave the enum as the documented composition contract.
- [x] Two independent adversarial reviews of the specification/plan revision. Confirmed contract gaps fixed: published wrapper view versus unpublished `PreparedCall`/transport; assembler fail-fast in D1; per-client optional credentials; SPI publication in S1; T01 shuffle versus priority change; T06 policy slices versus two templates on one client; retire public enum in S1. Stop for maintainer acceptance before Java that removes `InterServicePipeline`.

**Gate:** Documentation skill, internal links, no contradictory factory-set contract in task docs. **Mandatory two-agent adversarial gate**, then **human acceptance**.

Suggested commit: `P9.2b6-S0: Specify named-client HTTP middleware composition`

## S1 - Registration composer, one standalone path

**Covers:** D1; T01–T04, T06 constructor/lifecycle. **Prerequisite:** Accepted S0.

- [x] Move id and priority onto registrations. Composer and `DestinationRuntime` consume resolved registration lists only. Introduce destination-binding inputs so factories stay stateless on both the Spring and standalone paths. Authority and delivery templates produce ordinary registrations. Publish the narrow `shared::http` SPI (client name/definition, registrations, factory interfaces without id/priority, continuations over the read-only call view, `AttemptOutcome`). Keep concrete handlers, `PreparedCall`, bearer material, signer/keys and `HttpClient` unpublished.
- [x] Retire `InterServicePipeline` and the pipeline overloads of `InterServiceHttpClients.create`. Fold `DispatchRecipes` into template helpers. Drop the special adapter/wrapper fallback and `RuntimeFactory` extra-handler path so production and tests share one registration list.
- [x] Retarget existing composer, dispatch, retry/breaker, delivery, timeout, lifecycle, credential and retry-without-breaker HTTPS tests onto that single path.

**Agent checkpoint (S1):** predecessor `d79f91fc`. Two independent adversarial reviews plus two close-review rounds. Confirmed findings fixed: public `retryWithoutBreaker` recipe removed (T04 uses generic lists / package-private helper); diagnostic mutation removed from published `DestinationBinding`; template id/priority constants and adapter identity published; T01 cross-scope/mixed-client/template-stamp tests; T06 retry-vs-once on one client with two destinations via `InterServiceClientDefinition`; definition `create` requires registration client names to match; empty attempt registrations fail at `DestinationRuntime` construction; breaker factory fail-fast without `DestinationResources`. Remaining recorded: `RuntimeFactory` is a construction-rollback seam only; `PreparedCall.require` documents that wrappers must forward the same instance; `AttemptOutcome` stays on the published SPI as specified; host-module SPI wrapper over a resource-owning client is S2 T09. Focused shared HTTP Unit 130+ tests across the listed classes, `testParallelism=24`, BUILD SUCCESS; IAM/Groups remote Unit 51 tests and `ApplicationModuleStructureTests` 16 tests BUILD SUCCESS.

**Gate:** Shared HTTP Unit listed above; IAM/Groups adapter Unit compile against the new create signature. **Mandatory two-agent adversarial gate**, then human review.

Suggested commit: `P9.2b6-S1: Compose named-client registrations without a pipeline enum`

## S2 - Spring named-client assembly

**Covers:** D1/D2 Spring path; T09, T10. **Prerequisite:** Accepted S1.

- [x] Client definition beans, registration beans, optional contribution-bundle flattening, startup assembler, fail-fast validation, named `InterServiceHttpClient` beans with `@InterServiceClient`.
- [x] One application context: two named clients, same destination/URL, both templates, an independent extra registration from a configuration that compiles against the published SPI, the same factory bean at two priorities, omitted handlers absent, unknown client and duplicate definition fail at startup.

**Agent checkpoint (S2):** predecessor `fc8bda5a`. Two independent reviews plus two close-review rounds. Confirmed findings fixed: HTTP clients and registration factories are no longer built inside a `BeanFactoryPostProcessor`; `InterServiceHttpClientsAssembly` uses constructor injection; the post-processor only registers qualified bean definitions from `@InterServiceClient` metadata on definition `@Bean` methods; `captureUserCredentials` on the definition so delivery omits the context credential source; HTTP composition excluded from `SharedInfrastructureConfiguration` scan; test inner configs use `@TestConfiguration`; extra logical handler at a lower priority than the shared factory so traces prove registration order. Remaining recorded: T10 duplicate-id / wrapper-terminal stay on the S1 composer path (startup *or* standalone); extra T09 wrapper lives in the shared test source set using only published SPI types. Focused shared Unit: assembler 5 + Spring 6 + composer 24, `testParallelism=24`, BUILD SUCCESS; `ApplicationModuleStructureTests` 16 and `TestComponentDiscoveryConventionTests` 1 BUILD SUCCESS.

**Gate:** New Spring composition tests plus S1 suites. **Mandatory two-agent adversarial gate**, then human review.

Suggested commit: `P9.2b6-S2: Assemble named InterServiceHttpClient beans from registrations`

## S3 - Isolation, host consumers, H1

**Covers:** T05–T08, T11. **Prerequisite:** Accepted S2.

- [x] Qualify IAM and Groups remote injection at both constructor and operation-scoped port factory. Prove mutable-handler isolation across two named clients to the same peer. Preserve mixed isolation, parameterized cancellation/permit restore, gateway-shaped service-only composition, constructor rollback and remote-authority E2E with IAM delegation invariants.

**Agent checkpoint (S3):** predecessor `2955ce8f`, resulting `b8bdc899`. Two independent reviews plus two close-review rounds. Confirmed findings fixed: T08 composition tests pin the operation-scoped factory to the authority instance (same protocol destination on both stubs, reflected `http` collaborator, constructor `requireDestination` counted on authority only) and assert delivery-only startup failure as missing `@InterServiceClient("authority")`; a stall-after-headers “worker pool” HTTPS probe was removed because JDK 25 `sendAsync` does not occupy `DestinationRuntime`’s executor after headers. Remaining recorded: concurrent executor saturation across named clients stays the Phase A residual (per-runtime pool sizes and `close()` isolation). Focused Unit then full H1 suites: see H1 agent S0–S3 row. PR #73 follow-up after `e5cb272b` wires remote-authority E2E through the Spring assembler (`captureUserCredentials=true`), validates qualifier/definition correspondence, moves `retryWithoutBreaker` to test sources, rejects contradictory service-only capture, and names the client in dispatch diagnostics.

**Gate:** S1–S2 tests, IAM/Groups composition tests, focused remote-authority E2E, then full Unit/Integration/E2E with `testParallelism` from `.agents/local.toml`. **Mandatory two-agent adversarial gate**, then maintainer H1. Phase C after that.

Suggested commit: `P9.2b6-S3: Qualify remote ports and isolate named HTTP clients`

## Phase C - Documentation reconciliation

**Prerequisite:** H1 accepted.

- [x] Reconcile the [inter-service HTTP architecture](../../../architecture/inter-service-http.md), affected DI/host composition and developer guidance with named clients, registration-level ordering, templates, lifetime and security invariants. Describe omitted handlers as absent registrations, not disabled instances. Update usage examples for the service-delivery template with pointers to canonical policy definitions. Preserve implemented versus planned distinctions and reconcile any affected neighboring task contracts.
- [x] Check links, terminology, approved scope and test evidence; record the exact revision P9.6b should integrate. Do not introduce planned gateway behavior into steady-state docs as if implemented.

**Integration baseline:** P9.6b should integrate the named-client behavior at PR #73 revision `767a88e3066634b5f83f22213bf58613412e9bfe` plus this documentation reconciliation, subject to H2 and the eventual merged revision. Use the steady-state [HTTP architecture](../../../architecture/inter-service-http.md#middleware-templates) and [developer composition example](../../../development.md#compose-inter-service-http-clients) as the handoff contract. This patch changes documentation only; the S0–S3 suite results above pertain to their recorded revisions, not a new suite execution at this baseline. Full final suites, smoke/manual acceptance and maintainer approval remain H2 evidence.

**Agent checkpoint (C):** Maintainer authorized Phase C on the latest remote baseline above. Reconciled the authoritative HTTP architecture, composition and transaction boundaries, developer examples, test limits, and P9.6b handoff. Two independent adversarial reviews identified only documentation refinements: matching Spring qualifier/definition names and the single signer, registration discovery versus factory construction and continuation rules, transaction guard applicability, at-most-one delivery attempt and illustrative gateway audience. All were addressed; both independent close reviews reported no remaining actionable findings. Relative links and heading targets introduced by the patch resolve; `git diff --check` passed. The documentation-only patch does not change application behavior or tests; no runtime suites or smoke were executed in this increment. Await maintainer documentation review and H2.

Suggested commit: `P9.2b6-C: Reconcile named inter-service HTTP documentation`

**Gate:** Documentation skill, links, diff check; **mandatory two-agent adversarial gate** against accepted behavior and affected documents; maintainer review.

## H2 - Final review and merge

- [ ] Two independent adversarial reviewers review the complete change and existing consumers, not only the latest phase. Resolve findings under the same increment gates and repeat affected checks. Run final applicable full suites, record actual smoke/manual acceptance and remaining limitations.
- [ ] Maintainer approves final behavior and documentation, marks P9.2b6 complete, authorizes standalone merge and communicates accepted revision to P9.6b. No gateway or P9.3c fixture may substitute for real provider acceptance in those tasks.

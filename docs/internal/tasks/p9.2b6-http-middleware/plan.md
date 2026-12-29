# P9.2b6 - Implementation plan

**Status:** Proposed for human review (H0). **Contract:** [Specification](specification.md). **Workflow:** [AI development workflow](../../../development/ai-development-workflow.md), human-gated.

Implement on a dedicated branch from accepted main containing P9.2b2/b3 (PR #69, `abc86a82`); record the actual baseline. This is a standalone preparation for P9.6b, not part of Finance projection implementation. Keep the branch coherent and maintain existing authority behavior at every checkpoint. No autonomous execution is authorized by this document; record explicit authorization, approved baseline, delegated phases, mandatory human gates and any patch-only exception before proceeding autonomously.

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

- [ ] Maintainer approves the proposed factory composition, ordering/mandatory lifecycle constraints and disabled breaker policy, and confirms the preparation task's scope and sequencing with P9.6b.
- [ ] Record approved revision, workflow authorization (default human-gated), commit/publish approved documents to the task branch, configure local testing and validate unchanged baseline (full applicable suites and relevant smoke).
- [ ] Identify actual host composition and call sites; coordinate shared-library dependency, gateway identity and protocol requirements with P9.6b without implementing that host here.

## Every implementation increment: mandatory independent adversarial review

Applies to A–C, all focused implementation follow-ups and any integration or documentation correction, whether or not autonomous execution is authorized. The gate is required for **each focused increment**, not merely after the combined implementation. The agent must:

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

## Phase A - Composable destination pipelines, unchanged behavior

**Covers:** D1, D3; P92B6-T01, T02, T06, T08. **Prerequisite:** H0.

- [ ] Extract the fixed chain construction from `DestinationRuntime` into a cohesive composer with injectable, typed logical-call and attempt middleware factories. Reuse existing continuations and implementation classes; give registrations stable IDs and numeric priorities and validate the resulting composition deterministically before client publication. Preserve one resource-owning runtime per destination, not per factory or request.
- [ ] Separate mandatory single-attempt lifecycle concerns from retry: initial and per-attempt guards, interruption, attempt counting and terminal dispatch must not depend on retries being enabled. Preserve current guard exceptions and circuit permission/accounting order.
- [ ] Compose existing authority defaults through the public host factory without changing observed behavior or requiring a Spring application context. Keep request capture and signing/transport/response security mandatory. Ensure invalid composition and partial construction cannot leak resources.
- [ ] Add deterministic policy/composition tests with shuffled registration, invalid ordering and controlled continuations; retain existing retry/breaker, cancellation, credential, concurrency and lifecycle regression coverage. Verify both real authority consumers still use the same path.

**Gate:** Shared Unit and real-HTTPS tests including `DispatchHandlerTests`, `InterServiceRetryBreakerTests`, `InterServiceConcurrencyTests`, `InterServiceLifecycleTests`, `InterServiceCredentialTests`, `InterServiceTimeoutTests`, `InterServiceResponseContractTests` and `ReloadingServiceJwtCompositionTests`; IAM/Groups client Unit/composition and focused remote authority E2E; module architecture checks and diff check. **Mandatory two-agent adversarial gate**, then human review unless explicitly authorized otherwise.

Suggested commit: `P9.2b6-A: Compose destination middleware with unchanged authority defaults`

## Phase B - Explicit optional resilience and gateway-compatible composition

**Covers:** D2–D3; P92B6-T03 to T08. **Prerequisite:** Accepted/checkpointed A.

- [ ] Extend the typed resilience policy with disabled breaker semantics (enabled by default) and preserve zero-additional-retry semantics. Omit optional middleware/resources when disabled, retain the bounded executor/bulkhead and mandatory terminal path; avoid dummy forced-state breakers. Ensure diagnostics describe disabled state rather than a fictitious closed circuit.
- [ ] Expose the service-only host composition through the existing shared public APIs without requiring a relational context or a dummy admitted user. Reuse PKIX signer, destination trust and strict response contract infrastructure; retain process/JVM startup requirements and host cleanup.
- [ ] Verify every supported retry/breaker combination and independent destination state with deterministic handlers and real HTTPS. Exercise repeated failures beyond the enabled threshold and interleaved successful requests to the same configured URL; prove the healthy calls actually reach the fixture. Verify signed gateway-shaped calls and typed response outcomes with no DB or user-context dependencies. Do not treat this fixture as real gateway/shard/broker acceptance.
- [ ] Audit existing host composition, caller APIs, architecture checks, cancellation, guard and response regressions. Leave gateway adapter, broker decisions and certificate/transport provisioning to P9.6b and its deployment owners; document the concrete public composition contract for that owner.

**Gate:** All Phase A suites affected by the new composition; focused new T03–T07 cases including real HTTPS, full existing remote-authority acceptance paths, module structure and diff checks. **Mandatory two-agent adversarial gate**, then human review unless authorized otherwise.

Suggested commit: `P9.2b6-B: Select destination retry and breaker middleware independently`

## H1 - Aggregate implementation acceptance

- [ ] Agent: complete cumulative self-review and two independent adversarial reviews of A–B against the approved contract and existing system, fix findings, run full applicable suites with the maintainer's `testParallelism` and publish exact evidence.
- [ ] Maintainer: review implementation, run CI, relevant local k3d smoke and manual real-HTTPS/composition acceptance (including a disabled-breaker destination). The normal modulith smoke selects local authority ports, so supplement it with actual remote-provider evidence and do not claim smoke alone proves this change. Stop for mandatory human acceptance even under autonomous execution.

## Phase C - Documentation reconciliation

**Prerequisite:** H1 accepted.

- [ ] Reconcile the [inter-service HTTP architecture](../../../architecture/inter-service-http.md), affected DI/host composition and developer guidance with actual middleware configuration, priority and lifetime, optional resilience and security invariants. Update usage examples for the service-only gateway composition with pointers to canonical policy definitions. Preserve implemented versus planned distinctions and reconcile any affected neighboring task contracts.
- [ ] Check links, terminology, approved scope and test evidence; record the exact revision P9.6b should integrate. Do not introduce planned gateway behavior into steady-state docs as if implemented.

**Gate:** Documentation skill, links, diff check; **mandatory two-agent adversarial gate** against accepted behavior and affected documents; maintainer review.

## H2 - Final review and merge

- [ ] Two independent adversarial reviewers review the complete change and existing consumers, not only the latest phase. Resolve findings under the same increment gates and repeat affected checks. Run final applicable full suites, record actual smoke/manual acceptance and remaining limitations.
- [ ] Maintainer approves final behavior and documentation, marks P9.2b6 complete, authorizes standalone merge and communicates accepted revision to P9.6b. No gateway or P9.3c fixture may substitute for real provider acceptance in those tasks.

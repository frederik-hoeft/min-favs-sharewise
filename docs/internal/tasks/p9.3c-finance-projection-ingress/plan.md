# P9.3c - Implementation plan

**Status:** Approved at H0 (2026-12-29), human-gated. **Contract:** [Specification](specification.md). **Workflow:** [AI development workflow](../../../development/ai-development-workflow.md), human-gated.

Implement on `task/p9.3c-finance-projection-ingress`. Alignment baseline: supplied branch at `86aed2cf`, containing the merged P9.2b2/b3 revision `abc86a82` and P9.1c platform. P9.3c remains one branch and one merge, potentially with dual ingress if the gateway is not yet ready. Real broker-only integration and retirement belong to whichever of P9.3c and P9.6b completes integration second (D6). Each coherent increment produces a focused reviewable commit. Default human gates remain in force. Autonomous execution is not authorized; if the maintainer opts in, record explicit authorization, exact approved baseline, delegated phases, mandatory human gates and any patch-only publication exception before continuing. Independent reviewer gates below apply in either mode.

## How to execute a phase

This is an intent-based plan, not a file-by-file coding recipe. Before each increment, read [AGENTS.md](../../../../AGENTS.md) and open and follow the complete [engineering quality](../../../../.agents/skills/engineering-quality/SKILL.md) and [autonomous review](../../../../.agents/skills/autonomous-review/SKILL.md) skills, and the [documentation](../../../../.agents/skills/documentation/SKILL.md) skill for documentation work. Trace the executed behavior and surrounding system rather than treating classes named here as an exhaustive change list. In particular, understand the Group producer transaction and stable fact/registry identities; both Finance ingress paths and operation-scope/transaction finalization; root/actor locks and retained revisions; verified caller/profile admission and JSON/problem mapping; the gateway's acknowledgment/correlation/retry responsibility and the rendered ingress, PKI and topology dependencies. Reuse established contracts and extract cohesive responsibilities only where justified. Avoid parallel validators, ad hoc exception classification, test-only production APIs or speculative generalizations. Keep each candidate coherent and buildable; do not bypass module, security, transaction or test gates for a temporary intermediate state. Material changes to the specification, trust, persistence or scope require maintainer approval before dependent work.

Select tests by the boundary a change can break, following the [backend test guide](../../../development/tests.md). Unit tests run in their owning artifact (`finance` or `hosts/modulith`); PostgreSQL Integration and E2E suites run from the reactor root with `-Dit.test`. For example, from `src/backend/sharewise`:

```bash
./mvnw -B -ntp -pl finance -am -Punit-tests -Dtest=MembershipTransitionPolicyTests \
  -Dsurefire.failIfNoSpecifiedTests=false -DrequireUnitTests=false clean verify
./mvnw -B -ntp -Pe2e-tests -Dit.test=FinanceProjectionServiceE2E,GroupEventListenerE2E verify
```

At each checkpoint record the exact revision, covered decisions/test IDs, commands and outcomes, self-review and independent findings/dispositions, regression evidence, integration limitations and acceptance status. Validate with the configured local `testParallelism`; read the gitignored `.agents/local.toml` (ask and wait if missing or invalid) before full-suite baseline and human gates. For all applicable full-suite commands run the [autonomous review full-suite gate](../../../../.agents/skills/autonomous-review/SKILL.md#full-suite-gate), including frontend checks as applicable and the deployment checks affected by the paired infrastructure change. Distinguish the smallest focused checks per increment from full-gate verification. Tests establish observable guarantees: controlled collaborators for policy/validation, real PostgreSQL and actual admitted HTTP for transaction/security effects, real RabbitMQ and gateway for delivery, and rendered/deployed ingress for private exposure. Synchronize on observable states, use isolated fixtures and generous bounded waits, not narrow sleep/deadline windows or test-only production behavior. Verify representative regressions fail; a green suite that exercises the wrong path is insufficient.

## H0 - Specification and plan approval

- [x] Maintainer agrees revised [OQ-1/OQ-3/OQ-5](specification.md#open-questions-and-deferrals) (2026-12-29): dual ingress until the second-ready task integrates and retires local listeners, coherent reset instead of migration, existing shared client/signer with P9.2b6 preparation.
- [x] Initial specification, plan and backlog link are present on the task branch.
- [x] Re-check the specification against dependent task specifications and plans. Alignment 2026-12-29: PR #69 is merged; P9.3a/b PR #71 at `dd18bde9` has both documents and implementation in review; P9.6a/b at `7a200caf1` has accepted H1 for A–C and pending integration. Re-check the actual final provider changes before D. The alignment patch is documentation only, not behavioral verification or human approval.
- [x] Communicate the agreed D6 and OQ-5 contracts to P9.3a/b and P9.6b owners.
- [ ] Reconcile the P9.3a/b and P9.6b plans (including earlier listener-preservation rules and dependency-minimal gateway assumption), choose the actual integration owner and paired schedule at H1. Fixture-backed A–C do not require P9.2b6 or real providers. No environment reset/rollout is authorized by this plan.
- [x] Maintainer approves this revised specification and plan (including the proposed 4 KiB projection request bound), chooses human-gated or explicitly authorized autonomous execution, and commits/publishes the approved artifacts. Record the approved revision and any amendments.
- [x] Prepare the baseline toolchain and dependencies, confirm local `testParallelism`, and verify unchanged baseline with applicable full suites and local smoke. Record exact commands, revision and any pre-existing failures or unsupported checks; do not alter product or dependencies just to make an incomplete environment pass. *Suites verified 2026-12-29, see the H0 record. The unchanged baseline itself was never smoke-tested; the k3d smoke first ran on the Phase C candidate and passed again in the maintainer's H1 run.*
- [x] Record merged dependencies: P9.2b1/b4 `9016e586` and P9.2b2/b3 `abc86a82` are present in the supplied branch; P9.1c Kubernetes-only platform is present.

**H0 record (2026-12-29):** dennis.block01 approved the specification and plan at `2331d3d3`, including the 4 KiB projection request bound, and chose human-gated execution. Autonomous execution is not authorized.

Unchanged-baseline verification ran on `2331d3d3` with local `testParallelism=4`, OpenJDK 25.0.5.1, Maven 3.10.0, Node 24.24.0 and the devcontainer's PostgreSQL 18:

| Check | Command | Outcome |
| --- | --- | --- |
| Unit | `./mvnw -B -ntp -Punit-tests -DtestParallelism=4 clean verify` | 1,131 passed |
| Integration | `./mvnw -B -ntp -Pintegration-tests -DtestParallelism=4 clean verify` | 152 passed |
| E2E | `./mvnw -B -ntp -Pe2e-tests -DtestParallelism=4 clean verify` | First run 340 of 341 passed; full rerun 341 passed |
| Frontend | `npm run lint`, `typecheck`, `test:typecheck`, `test` | Passed, 742 tests; `typecheck` passed on rerun |
| Deployment contracts | `python3 -m unittest discover -s deploy/tests` | 263 run, 6 skipped, no failures |
| k3d smoke | `./deploy/scripts/test-k3d.sh` | **Not run:** no infrastructure checkout on this machine |

- The first E2E run had one error: `ExpenseHttpE2E.evidenceThatDoesNotBelongToThisRequestNeverReachesFinanceState` could not start its embedded Tomcat (`Unable to create the directory [/tmp/tomcat.0...]`). The class passed alone and in the full rerun. The cause is not established; investigate if it recurs.
- The first `typecheck` run failed on stale, gitignored `.next/dev/types` output for routes that no longer exist. It passed after that directory was set aside.
- dennis.block01 authorized Phase A to start with the k3d smoke open and will provide the infrastructure checkout by Phase C. They also confirmed that the P9.3a/b and P9.6b owners have been informed of D6 and OQ-5.

## Every implementation increment: mandatory independent adversarial review

Applies to A–E, all focused implementation follow-ups and any integration or documentation correction, whether or not autonomous execution is authorized. The gate is required for **each focused increment**, not merely after the combined implementation. The agent must:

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
   purpose and its place in Finance projection and broker integration; not a list of
   suspected defects or prescribed review targets>.

   Return concrete findings with severity, code location, triggering
   condition, consequence and suggested correction where possible.
   Distinguish demonstrated defects and missing contractual evidence
   from preferences, and state actual verification limitations.
   ```

4. Evaluate both reports independently against the code/contract and deduplicate only after receiving them. Address confirmed substantive findings, record evidence-based dispositions for other findings, add regression tests, rerun affected checks, and obtain **two fresh independent adversarial reviews of the revised candidate** whenever the candidate changes substantively to close the gate. They must review the revised integration, not only confirm the previously identified defects. Do not suppress new findings in re-review or defer a known substantive defect to an unrelated phase. A required acceptance check that is unavailable remains open; any explicitly agreed deferred gate must be recorded with the remaining evidence and dependencies.
5. Record predecessor/resulting revision, changes and covered acceptance IDs, commands and actual outcomes, self-review and both independent reports/dispositions, regression evidence, remaining limitations and approval status in the plan or linked task-local records. Commit and publish the reviewed increment. Provide an actual human-reviewable diff and status before beginning subsequent work. In the default workflow obtain human acceptance of each increment; with recorded autonomous authorization, successful agent gates permit continuation until a mandatory human gate. Either way stop for material decisions, unmet prerequisites or blocking defects.

For patch-based execution, provide an incremental binary-capable Git patch (intended commit message, predecessor/resulting source tree, SHA-256), verify clean replay against the predecessor and the resulting tree, keep incremental checkpoints recoverable, and supply cumulative diff/ordered manifest at human gates. Do not include toolchains, secrets, generated build outputs or gitignored local settings in patches. Never assume a rebased or externally revised tree matches the last checkpoint.

## Phase A - Simplified membership contract and recovery retirement

**Covers:** D1, D2, D7; P93C-T01 to T05. **Prerequisites:** H0. No dependency on P9.2b1, P9.3a or P9.6b.

- [x] Replace `Duplicate`, `Stale` and `Contradiction` with one `Unchanged` transition in `MembershipTransitionPolicy`; reduce `MembershipOutcome` to `INSERTED`, `SUPERSEDED` and `UNCHANGED`. Log the equal-revision state mismatch once per observation at `WARN` from the operation inside the abstaining segment, without duplicating transition logic or logging raw payloads. Delete `ConflictingMembershipFactException` and update the listener's and service's contract documentation.
- [x] Adapt the policy, service, concurrency and listener tests: equal-revision mismatches abstain, keep the first committed state, complete their publication and emit the diagnostic. Keep the existing coverage of ordering, tombstones, lifecycle states, rollback and bystander isolation.
- [x] Delete `resolve_membership_contradiction.sql`, the `db/recovery` directory and `MembershipContradictionRecoveryE2E`, together with any test support used only by them.
- [x] Audit the Group producer tests named in D7 and add the missing cases for distinct revisions and matching publications under concurrent and failed changes.
- [x] Reconcile the documents that would otherwise describe removed behavior: remove the development runbook section and its mention in "Inspect and resubmit event publications"; rewrite the contradiction paragraphs and the verification paragraph of the messaging architecture; update the decision table and failure paragraph of the persistence architecture. Search for `ConflictingMembershipFactException`, `contradict`, `DUPLICATE` and `STALE` across `docs/` and the backend. Leave historical task records intact; reconcile any still-authoritative foundation contract that would otherwise conflict. Do not remove pending registry rows merely because mismatch recovery is retired.

**Gate:** Focused Unit tests for the policy, service and listener; E2E `FinanceProjectionServiceE2E`, `FinanceProjectionConcurrencyE2E`, `GroupEventListenerE2E`, `GroupFinanceDeliveryE2E`, `GroupMembershipE2E` and any new producer E2E; `ApplicationModuleStructureTests`; `git grep` for dangling references; `git diff --check`. **Mandatory two-agent adversarial gate**, then maintainer review unless explicitly authorized to continue autonomously.

Suggested commit: `P9.3c-A: Treat non-newer membership facts as no-ops and retire contradiction recovery`

**Phase A record (2026-12-29):** candidate `c7ad7cf5` on predecessor `24aa783b`, followed by the review corrections committed with this record. Agent-verified; accepted by dennis.block01 on 2026-12-30.

- **Coverage:** P93C-T01 in `MembershipTransitionPolicyTests`, `FinanceProjectionServiceTests` and `FinanceProjectionServiceE2E`; T02 in `FinanceProjectionConcurrencyE2E`; T03 in `GroupEventListenerE2E`; T04 by `git grep`, where only historical task records, this task's documents, the Phase 9 retirement text and the annotated P3.2 backlog entries name the removed procedure or outcomes; T05 in `GroupMembershipFactsE2E`.
- **D7 audit:** `GroupEventPublicationTests` already covers one fact per successful change, `GroupMembershipE2E` distinct revisions of concurrent joins, and `GroupFinanceDeliveryE2E` sequential facts and commit failures. Missing were concurrent changes of one user, the pairing of user, state and revision in the durable facts of concurrent changes, and a failed commit among concurrent changes. `GroupMembershipFactsE2E` adds these three cases.
- **Checks:** The focused classes ran with `testParallelism=4` on snapshots of the working tree. For the candidate, 47 Unit tests passed (policy, command, service, listener, publication, component discovery and `ApplicationModuleStructureTests`), as did 42 E2E tests (the five classes of the gate and `GroupMembershipFactsE2E`). After the corrections, `GroupMembershipFactsE2E` and `FinanceProjectionServiceE2E` passed again (15 tests). `git diff --check` is clean. Full suites were not run in this phase; they belong to H1.
- **Regression evidence:** Superseding on an equal revision fails the policy tests. Publishing a repeated revision, or swapping the revisions of two concurrent changes, fails `GroupMembershipFactsE2E`.
- **Independent reviews:** Two reviewers examined `c7ad7cf5` independently and found no production defect. Both demonstrated that the multi-user producer test did not check which user received which revision; it is now two tests with a determined queue order and exact expectations. Documentation findings are corrected: the mismatch log is described as the only signal, the listener-retirement rule is linked, the P3.2b backlog entry is annotated and the H0 coordination item is split. Declined as preferences: a shared helper for holding delivery and a direct Logback dependency in `test-support`. The corrections change only tests and documentation, so no second review round was run.

## Phase B - Private projection HTTP ingress

**Covers:** D3, D4 (including the full route inventory), overlap in D6; P93C-T06 to T14. **Prerequisites:** Phase A accepted/checkpointed under the authorized workflow; P9.2b1/b4 and b2/b3 merged (done). Fixture-backed, no broker consumer required yet.

- [x] Add the projection controller beside `GroupEventListener` in `finance.internal.events`, so that one package owns Group fact ingress and both adapters build the same commands. Declare the D4 service-only policy and explicit D3 routes, with a Finance-owned canonical protocol location for shared audience/principal values. Reuse the existing operation dispatcher and unchanged authority route-admission mechanism.
- [x] Implement typed MVC request/response DTOs and strict decoding: closed field sets, canonical UUIDs, lossless positive 64-bit revision, UTC `Z` `occurredAt`, path/body group correlation. Use the existing shared strict JSON mapper/scalars and common problems; make focused reusable extensions to shared ingress infrastructure where genuinely needed (e.g. opt-in bounded body consumption), configuring projection-specific limits locally and testing unaffected public routes. Do not pass JSON strings or introduce a competing parser or bespoke MVC pipeline. Map permanent input failures to `validation_failed` only within the projection boundary; verify real MVC binding/mapping, fixed/chunked body limits and unchanged ordinary ingress, not just DTO parsing. Do not reclassify persistence or operational exceptions.
- [x] Map operation outcomes to `COMMITTED` and `NO_OP`; return the correlated response with `no-store`. Let exceptions propagate to the existing problem handling so that they surface as `5xx` without a success claim.
- [x] Use the existing exact `SERVICE` principal/audience check in `ApiRouteAuthorizationManager`; do not expand route authorization infrastructure. Reconcile affected existing inventories (including `FullApplicationIamIngressTests`, `RestrictedCompositionRouteInventoryTests`) with the genuine new capability, without weakening existing restrictions.
- [x] Extend `TestServiceTokens` / its multi-profile verifier with the Finance audience. Test signed wrong-mode, wrong-principal and verified wrong-audience evidence (403), and missing/invalid/expired or unconfigured-profile evidence (401). Separately verify production-shaped single-audience configuration using the real `ServiceInboundVerificationConfiguration` and test CA material; don't treat the fixture bean as deployment evidence.
- [x] Add Unit tests for decoding and mapping and HTTP/PostgreSQL E2E for T06–T14 with real signed gateway credentials, existing Finance fixtures and statement capture. Exercise rollback versus committed-but-lost response; reuse existing transaction failure hooks and verify committed state outside the request.
- [x] Update `FinanceRouteAuthorizationE2E` in the same increment as the routes: exact reviewed map, effective annotation parity, existing `GROUP_MEMBER` challenge proof, cross-policy rejection with well-formed route-specific requests and real credentials, zero Finance statements/unchanged committed state, admitted positive controls for both policies. Do not leave an intentionally red inventory for the next phase.

**Gate:** Focused shared/Finance/host Unit tests; real HTTP E2E, projection suites and updated `FinanceRouteAuthorizationE2E`; affected IAM admission/inventory tests, `ApplicationModuleStructureTests`. All affected tests must be green together. **Mandatory two-agent adversarial gate**, then maintainer review unless authorized otherwise.

Suggested commit: `P9.3c-B: Expose private Finance projection routes for the Messaging Gateway`

**Phase B record (2026-12-30):** candidates `e61387f4` and `eb125c58` on predecessor `8fdf79a7`, followed by the documentation corrections committed with this record. Agent-verified; accepted by dennis.block01 on 2026-12-30, at revision `6930cf2c`. Phase C has not started; it waits for the maintainer's go-ahead.

- **Coverage:** P93C-T06, T07 and T09 to T11 in `GroupProjectionHttpE2E`; T08 there and in `GroupProjectionControllerTests`, which share one table of invalid bodies; T12 to T14 in `FinanceRouteAuthorizationE2E`; the single-audience production verifier of T13 in `GroupProjectionInboundTrustTests`. `MaxRequestBodyAdviceTests` covers the opt-in body limit added to `shared::web`.
- **Checks:** On the content of `eb125c58`, with `testParallelism=4`, the full Unit suite passed (1,146 tests). With 3 workers, 35 E2E tests passed: the two classes above, `GroupEventListenerE2E` and the three failure suites that use `FinanceFaultTriggers`. On `e61387f4`, 76 E2E tests of twelve affected classes passed, including the projection, delivery and remote-authority suites. The full Integration and E2E suites were not run; they belong to H1.
- **Regression evidence:** Admitting delegated callers, reporting a no-op as `COMMITTED`, accepting numeric UTC offsets, removing the body limit, and reporting a read failure as `validation_failed` each fail a test. The last is detected only by `GroupProjectionControllerTests`, because Tomcat replaces the controller's answer to a broken transfer.
- **Independent reviews:** Two reviewers examined `e61387f4` and two others `eb125c58`. None found a defect in admission, transactions, correlation or idempotency. Corrected from the first round: a Spring context and dispatcher mock shared with `GroupMembershipVerificationHttpTests`, which failed under parallel execution; an unacceptable `Accept` header rejected only after the commit; and statements that named a single caller or an existing edge exclusion. The full Unit suite then exposed the outdated route inventory in `FinanceCompositionTests`. The second round found only stale documentation, corrected with this record, so no third round was run.
- **Accepted as is:**
  - A request with an unsupported `Content-Type` or `Accept` header answers `415` or `406` before admission, even without a credential, because the unchanged route manager finds no matching route. Nothing is dispatched.
  - `occurredAt` accepts whatever `Instant.parse` accepts with a `Z` suffix, as the P9.6b decoder does. The field is diagnostic, and a stricter rule in Finance alone could dead-letter a valid fact.
  - The controller's input-error handlers would also match a `HttpMessageNotReadableException` or `ContentTooLargeException` raised inside an operation. The projection operations use only the database and cannot raise either.
- **For the P9.6b owner:** A `400` without a problem code, or a `408`, comes from the server for a broken or stalled transfer and must be retried. Only `400` with `validation_failed` is a permanent fact error.
- **For Phase C:** Percent-encoded unreserved characters in the path, such as `%30` for `0`, reach these handlers. Include encoded variants of `internal` in the edge tests. The infrastructure checkout is available at `cdf3cd0`; the k3d smoke of H0 remains open.
- **For Phase E:** The delivery section of the persistence architecture still describes only the listener path.

## Phase C - Private exposure and deployment alignment

**Covers:** D5; P93C-T15 and revalidation of D4 against actual deployment. **Prerequisites:** Phase B; P9.1c Kubernetes platform (present). Identify and pin the corresponding infrastructure checkout via `SHAREWISE_INFRA_CHECKOUT`; no automatic fetch, rebasing or application CI write to infrastructure.

- [x] Exclude the complete private prefix from every public Traefik forwarding path in the infrastructure developer/staging/production overlays and the application disposable origin/fixture ingresses. Review the rendered routes, priority, actual normalization and backend path handling; preserve existing public route, TLS, Host/forwarded-header and request-size contracts. Coordinate compatible application/infrastructure revisions and ensure the edge exclusion precedes activation of the routes in exposed environments.
- [x] Extend manifest checks and k3d smoke to establish canonical and ambiguous-path exclusion **before backend dispatch**, including with an otherwise valid gateway Service JWT, and positive public Finance forwarding. A backend 401/403/404 or a frontend fallback alone is not evidence that private forwarding was excluded.
- [x] Prove the internal endpoint is reachable by the intended gateway in the integrated topology. *Provided by the gateway deployment in [D1](#d1---real-integration-and-broker-only-evidence-execute-if-p93c-owns-d6).*
- [x] Identify the minimal gateway-to-backend internal NetworkPolicy and transport prerequisites with P9.2b5/P9.4a; actual verified reachability is required at the joint D6 integration gate. Do not reintroduce application Compose or relax the public edge to make internal delivery work.

**Gate:** `FinanceRouteAuthorizationE2E` and affected E2E; deployment-contract tests (`python3 -m unittest discover -s deploy/tests`), infrastructure manifest checks on the paired revision, script-mode check and `git diff --check`; real ingress smoke at H1. **Mandatory two-agent adversarial gate** covering both repos, then maintainer review unless authorized otherwise.

Suggested commit: `P9.3c-C: Keep projection ingress private across deployment overlays`

**Phase C record (2026-12-30):** application `79ba266d` and `61f543e1` on predecessor `391de2cc`, paired with infrastructure `3be2417` and `f0306a9` on `cdf3cd0`, branch `task/p9.3c-finance-projection-ingress` in both repositories. Agent-verified; accepted by dennis.block01 on 2026-12-30.

- **Exclusion:** Every public `/api` rule excludes paths with an `internal` segment, in the developer, staging and production overlays and in the disposable origin and fixture routes. Excluded requests fall through to the frontend, whose Nginx answers `404`. The rule covers any `internal` segment below `/api`, not only the Finance prefix, because an anchored rule misses spellings such as `/api;x/finance/...`. No public route uses that segment.
- **Traefik behavior:** Measured on 3.6.13, the version that the pinned K3s packages. It resolves dot segments, repeated slashes and encoded letters before matching, but forwards `%2F`, `%5C`, path parameters and case variants, which the rule therefore names. `%2569nternal` still reaches the backend; it does not decode to the segment.
- **Coverage:** P93C-T15 in `test_k3d_private_ingress.py`, the infrastructure `tests/test_overlays.py` and the k3d smoke. The smoke sends six canonical and 14 ambiguous paths with a certified gateway JWT and valid facts through the public origin. The backend's access log shows none of them, while it shows an ordinary Finance request and the direct deliveries. The same facts then commit when delivered directly. D4 is revalidated there with the production verifier: `401` without a credential and for the Groups audience.
- **Checks:** On `79ba266d`: 272 deployment contract tests (4 skipped, no local Nginx), 27 infrastructure tests, and 13 E2E tests of `FinanceRouteAuthorizationE2E` and `GroupProjectionHttpE2E`. On the content of `61f543e1`: `./deploy/scripts/test-k3d.sh --keep` and 63 tests of the three affected contract test files. Script modes, source encoding and `git diff --check` are clean. Full suites belong to H1.
- **Regression evidence:** With the exclusion removed from the live route, the smoke check fails, because the public origin answers the gateway's fact with `200`.
- **Independent reviews:** Two reviewers examined `79ba266d` and `3be2417`, one of them with 9,690 path spellings. Neither found a bypass or a blocking defect. Corrected: the smoke check ran before the PKI, API and persistence checks and so changed the backend configuration they test; its wait gave up on a transient connection failure; an invalid infrastructure checkout skipped the comparison instead of failing; and the rollout order was not documented. The corrections change only the smoke, tests and documentation, so no second review round was run.
- **Limits:** The staging, production and fixture routes are verified as rendered manifests only. Application CI has no infrastructure checkout, so the comparison of both repositories runs only locally. The smoke open since H0 first ran in this phase, not on the unchanged baseline.
- **Rollout order:** Reconcile the infrastructure exclusion before promoting a backend image with these routes or enabling `sharewise.service.inbound`. No overlay enables it yet, so the deployed routes admit nobody.

This phase left four prerequisites for the gateway's internal path to the D6 owner: a NetworkPolicy, verified HTTPS on the backend, the gateway's signing identity and the backend's inbound verifier. The gateway deployment in [D1](#d1---real-integration-and-broker-only-evidence-execute-if-p93c-owns-d6) provides them.

## H1 - Aggregate acceptance of A to C

- [x] Agent: cumulative self-review and two independent adversarial reviews of A–C against H0 (full diff and affected composition), address findings, run the full applicable suites with the maintainer's `testParallelism`, and publish aggregate evidence and exact paired revisions.
- [x] Maintainer: review the increments, run CI and the k3d smoke (`./deploy/scripts/test-k3d.sh`), and accept the implemented behavior or return findings for focused follow-up commits. Decide whether P9.3c owns D6 or hands it off to P9.6b based on real provider readiness; record the explicit ownership and acceptance path below.

**H1 record (2026-12-30):** candidate application `2a0013ba` against `2331d3d3`, paired with infrastructure `f0306a9` against `cdf3cd0`; review corrections in application `ab70c937` and infrastructure `c0f4bfd`. Accepted by dennis.block01 on 2026-12-30, who reported green CI in both repositories and a fully passing local smoke.

The full suites ran on snapshots of `2a0013ba` with `testParallelism=4`:

| Check | Command | Outcome |
| --- | --- | --- |
| Unit | `./mvnw -B -ntp -Punit-tests -DtestParallelism=4 clean verify` | 1,146 passed |
| Integration | `./mvnw -B -ntp -Pintegration-tests -DtestParallelism=4 clean verify` | 152 passed |
| E2E | `./mvnw -B -ntp -Pe2e-tests -DtestParallelism=4 clean verify` | 344 passed |
| Frontend | `npm run lint`, `typecheck`, `test:typecheck`, `test` | Passed, 742 tests |
| Deployment contracts | `python3 -m unittest discover -s deploy/tests` | 272 run, 4 skipped (no local Nginx), no failures |
| Infrastructure | `python3 -m unittest discover -s tests` | 27 passed; the overlay tests passed again on `c0f4bfd` |

- **Reviews:** The self-review of the cumulative production changes found nothing further. Two independent reviewers found no blocking defect in admission, decoding, transactions, idempotency or exposure. Both compared the routes with the P9.6b client at `7a200caf` and found paths, fields, outcomes and error classification compatible; that is a source comparison, not an integration run.
- **Corrected:** `security.md` still called the edge exclusion outstanding; two documents applied the membership challenge to every Finance route; the backlog kept the conditional D6 ownership beside the decision; and the infrastructure test accepted the HTTP redirect as the fallback for excluded HTTPS requests. The strengthened test fails when the HTTPS fallback is removed. The corrections change only documentation and one test, so the suites were not repeated and no second review round was run.
- **Accepted as is:** The Finance route inventory selects routes by the `/api/finance/` prefix; the exact route count in `ModulithCompositionTests` covers a route mapped elsewhere. `@MaxRequestBody` does not validate its limit, whose only use is the constant 4096.
- **Smoke:** The agent's last k3d smoke ran on the content of `61f543e1`; later commits do not change what it deploys or checks.

**D6 ownership (2026-12-30):** dennis.block01 decided that P9.3c owns D6 and executes D1 and D2, including P93C-T16 and T17. Nothing is handed off to P9.6b. H1 is accepted; the [provider state](#provider-state) records which Phase D prerequisites are met.

## Phase D - Joint broker integration and legacy ingress retirement (second-ready task)

**Covers:** D6; P93C-T16, T17. **Prerequisites for execution:** H1 human acceptance; pinned real P9.3a/b publication/topology, P9.2b6 shared client and P9.6b AMQP-to-HTTP candidate compatible with the reviewed A–C projection candidate (no circular merge dependency); provisioned credentials, verified transport, restricted internal reachability and agreed operator reset procedure. A–C cannot substitute for D's real providers.

### Ownership gate

- [x] At H1, record the actual owner's branch/PR and revisions. If P9.6b is ready, P9.3c performs D1–D2. If P9.3c completes A–C before the gateway is ready, keep local listeners, their meaningful coverage and the `groups::events` dependency; hand D1–D2 and T16/T17 to P9.6b, with acceptance of the handoff by both task owners and the remaining integration criteria in that plan/backlog. P9.3c can proceed to H2 and E with dual ingress. Mark D1–D2 as transferred/pending, not executed or passed; the broader broker integration gate remains open. Any transfer of work after review still uses the required independent and human gates.
- [ ] Do not deploy the listener-free host with local-only publication; no reset merely to make A–C or the handoff pass. The second-ready owner coordinates the actual cutover.

### Provider state

The providers reach `main` through their own merge requests. Until then Phase D builds on `task/p9.3-declarative-broker`, as dennis.block01 decided on 2026-12-30, and pins the unmerged revisions it uses. State inspected on 2026-12-30:

| Provider | Branch and revision | Available | Missing for D1 |
| --- | --- | --- | --- |
| P9.3a/b broker publication and topology | `task/p9.3-declarative-broker` at `a8d6e6c9` | Group fact externalization, wire codecs, golden vectors, `finance.group-projection` with its retry and dead-letter queues, broker identity `finance-messaging-gateway` | Plan approval (its H0), deployed smoke with the local Groups listener disabled |
| P9.3a broker infrastructure | infrastructure `task/p9.3-rabbitmq-broker` at `6e397fb` | Broker component and overlays | Encrypted staging Secrets; merge to `main` |
| P9.2b6 shared client | `task/p9.2b6-http-middleware` at `767a88e3` | Named clients and the service-delivery handler set | Maintainer H1 |
| P9.6b Messaging Gateway | `task/p9.6-finance-gateways` at `7a200caf` | Decoder, delivery classification, HTTP client, Dockerfile, test-only simulator | Its Phase D, implemented here in the [gateway record](#d1---real-integration-and-broker-only-evidence-execute-if-p93c-owns-d6); deployment |

D1 can therefore start with the broker integration, but T16 and D2 need a gateway that consumes from RabbitMQ. The local Finance listener stays until then.

The integration candidate lives on `task/p9.3c-broker-integration` in both repositories, so the P9.3c merge request does not carry unmerged provider commits. When the providers reach `main`, merge `main` instead and drop the pinned merges.

Points to settle with the provider owners before D1 completes:

- **Request failures under concurrency (P9.3a/b, blocks D1 acceptance):** `BrokerFactExternalizer.externalize` runs on the committing request thread, and Spring Modulith's registry update there takes a second database connection while the first is still held. A temporary probe with a pool of 3 connections and 12 concurrent Group creations produced connection timeouts and 54 failed creations with the broker enabled, and none without it. The production pool has Hikari's default of 10 connections. Annotating the method with `@Async`, like the local listeners, removed the failures in the same probe, and `BrokerPublicationE2E` still passed. According to the library code, an affected fact also stays `PUBLISHED` and reaches the broker only after the ten-minute staleness check. P9.3a/b OQ-4 already describes the asynchronous behavior. The correction and a regression test belong to the P9.3a/b owner; this candidate does not contain them.
- **Shared recovery window (P9.3a/b):** the local resubmitter reads the 50 oldest failed publications and only then discards externalized ones, so 50 older failed broker publications can keep a failed local Finance delivery from being retried until the backlog shrinks or the backend restarts. During dual ingress that is Finance's only delivery path. This follows from the source and was not reproduced.
- **Expired sends (P9.3a/b):** `ConfirmingFactTransport` does not cancel a queued send whose attempt timed out, so a slow broker outage can publish duplicates later. Consumers tolerate them. This was not reproduced either.
- **Topology guarantee (P9.3a/b):** every overlay enables publication unconditionally, so INV-7 depends on a failed definitions import stopping RabbitMQ. The P9.3a/b plan still lists that check as open, and P93A-T09 still describes the earlier gate.
- **Transport (P9.3a/b, P9.2b5):** the staging and production overlays use plaintext AMQP, and the client settings offer no SSL bundle. The foundation requires AMQPS there. Do not promote the broker to an exposed environment before that.
- **Broker file copies (P9.3a/b):** the infrastructure component cites application revision `fa0bfb74`, which does not exist in the application repository, and no test compares the copies.
- **Documentation (P9.3a/b):** the introduction of `messaging.md` and `docs/stack/overview.md` still call broker externalization planned, and `deployment.md` does not mention RabbitMQ.
- **Unused setting (P9.3a/b):** `sharewise.events.externalized-resubmission.batch-size` is validated but never read.
- **Retirement rule (P9.3a/b):** its D6 states that "disable, drain to zero, then delete" also answers this task's OQ-3. The agreed Finance cutover is the coherent reset in D6 of this specification, which P9.3a/b INV-8 already permits.
- **Queue growth:** every overlay enables publication, but only the local overlay and the smoke run the gateway. In staging and production, `finance.group-projection` therefore has no consumer, and it has no length limit or expiry either. The D6 reset must include this queue.
- **Staging Secrets:** staging has no encrypted `sharewise-broker-admin` and `sharewise-broker-identities`. New backend pods mount the latter, so the infrastructure candidate must not reach staging before an operator adds both. The infrastructure test `test_staging_provides_every_secret_its_workloads_reference` fails for this reason, on the provider branch as well.

### D1 - Real integration and broker-only evidence (execute if P9.3c owns D6)

- [ ] Reconcile the actual P9.3a/b and P9.6b changes with D3–D6 at pinned revisions. Verify durable broker obligations and topology, strict correlated outcomes and gateway retry classification. Confirm the gateway uses accepted P9.2b6 `InterServiceHttpClient`, its own PKIX signer, one attempt, disabled destination-wide breaker, bounded concurrency and service-only calls; no mock signer, disabled verification or unrelated remote authority activation in deployed acceptance.
- [ ] Coordinate certificate provisioning/renewal, verified internal HTTPS and restricted reachability. Enable the modulith's existing inbound verifier for Finance audience and gateway principal in the paired infrastructure composition.
- [ ] Run T16 with both paths active, then with the local Finance listener disabled/removed in a reviewed integration candidate. Establish independent broker delivery evidence for creation, add/remove/rejoin, duplicates, lost responses and unavailable receiver recovery, including that the local listener cannot mask broken delivery. Verify public exclusion and internal admission with actual credentials.

**D1 record, broker integration (2026-12-30):** application merge `9b7c772e` brings `a8d6e6c9` into `f04193ed`; infrastructure merge `6fa48ee` brings `6e397fb` into `c0f4bfd`. This covers only the broker part of the first D1 item. No gateway takes part, so it is no evidence for T16.

- **Merge:** six application conflicts and one infrastructure conflict, each combining both sides. Local delivery and broker publication are both active. The HTTP ingress is composed, but no overlay enables its Service JWT verifier yet. The broker files are identical in the two repositories.
- **Contract:** `GroupProjectionControllerTests.theRoutesAgreeWithTheBrokersGroupVectors` runs the broker's Group vectors through the projection routes. Valid bodies dispatch the fact that the producer's codec decodes; rejected bodies are permanent errors. The Group vectors lack several invalid forms that the IAM vectors have, such as duplicate fields, trailing tokens and noncanonical UUIDs; Finance tests those separately. Encodings are untested, and Finance is more lenient there than the codec: a temporary probe showed that the routes accept UTF-16 bodies and a UTF-8 byte order mark, which `FactJson` rejects. The gateway decodes strictly and encodes its own request, so no such body reaches Finance through it.
- **Dual ingress:** `BrokerPublicationE2E.financeConvergesLocallyWhileTheBrokerRefusesTheSameFacts` shows that a refusing broker does not delay a local Finance delivery that succeeds at its first attempt, and that local success does not settle the broker's obligation.
- **Reviews:** two independent reviewers examined `eabfaa4b` with `6fa48ee`. Neither found a defect in the merge. Both found the connection problem above and an overstated contract test, since corrected. Two fresh reviewers examined `f9fc3371` and again found no defect in the merge. Their findings on this candidate concerned the contract test's handling of envelope-only vectors and the wording of this record; both are corrected. The remaining provider findings are listed above.

| Check | Command | Outcome |
| --- | --- | --- |
| Unit, on the merge with the first version of the contract test | `./mvnw -B -ntp -Punit-tests -DtestParallelism=4 verify` | 1,206 passed |
| E2E, same content | `./mvnw -B -ntp -Pe2e-tests -DtestParallelism=4 -Dit.test='Broker*E2E,*Broker*E2E,GroupProjection*E2E,FinanceRouteAuthorizationE2E,EventPublication*E2E,*Remote*E2E,*Delivery*E2E' verify` | 57 passed in 12 classes |
| E2E, corrected candidate | same command with `-Dit.test=BrokerPublicationE2E` | 8 passed |
| Unit, corrected candidate | `-Punit-tests` with `-Dtest=GroupProjectionControllerTests` and one class for each other module | Passed |
| Deployment contracts, paired infrastructure | `python3 -m unittest discover -s deploy/tests` | 303 run, 4 skipped (no local Nginx), no failures |
| k3d smoke, paired infrastructure | `./deploy/scripts/test-k3d.sh` | Passed; it waits for RabbitMQ but does not inspect publications or queues |
| Infrastructure | `python3 -m unittest discover -s tests` | 33 run, 1 failure: the missing staging Secrets above |

The full suites on `f9fc3371` passed with `./mvnw -o -B -ntp -Pintegration-tests -DtestParallelism=4 verify` (152 tests) and `./mvnw -o -B -ntp -Pe2e-tests -DtestParallelism=4 verify` (361 tests). Later changes affect only documentation and `GroupProjectionControllerTests`, which passed again.

**Decisions (2026-12-31):** dennis.block01 accepted this broker integration. The P9.3a/b owner corrects the connection problem on their branch, and it is merged here afterwards. P9.3c takes over the missing part of P9.6b Phase D (AMQP listener, credential signer and P9.2b6 client), and the P9.6b owner agreed. D1 itself remains open.

**D1 record, Messaging Gateway (2026-12-31):** the candidate merges `767a88e3` (P9.2b6) and `7a200caf` (P9.6a/b) and implements the missing part of P9.6b Phase D in `hosts/finance-messaging-gateway`. It covers local evidence only: no environment deploys the gateway yet, so T16 stays open.

- **Consumer:** `GroupFactConsumer` settles each delivery manually according to the P9.6b classification. The host declares no topology. It is ready only while subscribed and stays alive otherwise.
- **HTTP and credentials:** the gateway calls Finance through the P9.2b6 client with the service-delivery template and signs with its own reloading PKIX signer. Its own HTTP client, the plaintext option, the switch that disabled authentication and the stub credential port are gone.
- **Decoder:** it now requires a content type, rejects all three Java type headers and runs the broker's golden Group vectors.
- **End-to-end:** `FinanceMessagingGatewayE2E` runs the packaged gateway as its own process against real RabbitMQ, PostgreSQL and the modulith's production security chain over HTTPS. One modulith has no local Finance listener, so only the broker path can change its Finance state. Covered are creation, join, leave and rejoin, a lost response, an unavailable group beside a healthy one, a malformed fact with a refused transfer, a lost broker connection, both paths together and termination during a delivery. Group commands use a fixture identity instead of a user token.
- **Limits chosen for P9.6b OQ-7:** 8 concurrent deliveries, prefetch 1, 2 s to connect and 13 s for each attempt, which exceeds P9.6a's own connect and read limits. They are provisional until P9.4e measures them.
- **Reactor check:** `test_backend_reactor.py` did not know the two gateway hosts and already failed at `7a200caf`; it now covers both.

Still open for D1:

- AMQPS. Tests cover the gateway's certificate and host name checks up to the first protocol bytes, but not a complete session, and no overlay offers a TLS listener.
- The P9.3a/b connection correction. Its owner also needs to know that `IamUserBrokerConsumer` leaves batch splitting enabled, rethrows an `Error` and cannot handle an unknown delivery mode, all of which this gateway corrects for itself. A shared implementation of the confirmed transfer would remove the duplication.
- The 30 s retry delay (P9.3a OQ-3), which the P9.6b plan wanted confirmed before Phase D. The implementation uses the broker's delay as it is.
- A bounded reason on each dead-lettered message, so that an operator can match it to its cause. Logs and metrics omit identifiers. This extends the P9.3a contract and needs its owner's agreement.
- Termination during a dead-letter transfer, which no test covers. The transfer counts towards the shutdown limit.
- P9.6a as the target of the real consumer. Only the simulator has run through its internal port, with verified HTTPS.
- The refresh of the offline Maven handoff for the new dependencies.
- The cause type of failed attempts in the gateway's log. The shared P9.2b6 client reduces a failure to `transport` before the gateway sees it, so this needs its owner.
- Two owner questions: whether a `422` without a known problem code should be dead-lettered (P9.6b D5 says so), and the P9.6a image, which starts without `jdk.httpclient.disableRetryConnect=true` and `jdk.httpclient.enableAllMethodRetry=false`. According to a reviewer's reading of the JDK, a refused shard connection is then tried twice, contrary to P9.6a D5. The parent POM sets the first flag for tests, so they do not show it.

| Check | Command | Outcome |
| --- | --- | --- |
| Unit at `f8576912` | `./mvnw -B -ntp -o -Punit-tests -DtestParallelism=4 clean verify` | 1,433 passed, none skipped |
| Integration at `f8576912` | `./mvnw -B -ntp -o -Pintegration-tests -DtestParallelism=4 clean verify` | 152 passed |
| E2E at `f8576912` | `./mvnw -B -ntp -o -Pe2e-tests -DtestParallelism=4 clean verify` | 370 passed, including 9 of `FinanceMessagingGatewayE2E` |
| Gateway module with the later test | `./mvnw -B -ntp -o -pl hosts/finance-messaging-gateway -am -Punit-tests -Dtest='de.hsh.favs.sharewise.messaging.**' -DrequireUnitTests=false -Dsurefire.failIfNoSpecifiedTests=false clean verify` | 95 passed |
| Gateway image | `docker build -f hosts/finance-messaging-gateway/Dockerfile .` | Built; without configuration the container exits with 1 |
| Repository checks | `python3 -m unittest discover -s scripts/ci/tests`, `check-source-encoding.py`, `check-script-modes.py` | Passed |

- **Reviews:** four pairs of independent reviewers examined `140de79b`, `6032b306`, `7adc0c17` and `f8576912`, each against `8dc0629a`. None found a Critical or High defect. The first three pairs led to the next revision. Corrected were batch splitting by the listener container, a hang after an `Error`, messages that the container could not convert, unbounded dead-letter transfers, a routing gateway test that clean builds skipped, and weak or missing tests. The fourth pair found no Medium defect in this gateway's production code. Its missing test for the transfer slots and its documentation findings are resolved after `f8576912` without changing production code, and the remaining findings are listed above.
- **Acceptance:** the maintainer accepted the gateway increment at `3da4a0d3` on 2026-12-31. D1 stays open for the points listed above.

**D1 record, gateway deployment (2026-12-31):** the candidate builds on `f0617b22` and is paired with infrastructure `5020815` and `3356dca` on `6fa48ee`. It deploys the gateway and provides the k3d evidence for T16.

- **Backend:** an optional second connector serves HTTPS on port 8443 with the reloading `transport-backend` certificate. Port 8080 stays for Traefik and the probes. Without the setting there is no second port.
- **Infrastructure:** the component `cluster/components/messaging-gateway` holds the workload with a termination grace period of 45 s, its signing Certificate, both NetworkPolicies, the backend's HTTPS port and its inbound verifier for the gateway's principal.
- **Scope:** only the local overlay and the disposable smoke namespace include the component. Staging and production need a published gateway image and AMQPS first, because the broker connection is plaintext.
- **Gateway:** the Low findings of the previous increment are corrected, except for the cause type listed above. The host now refuses to start if the configured deployment differs from the certificate's.
- **T16, both paths:** the smoke creates a group, joins, leaves and rejoins through the public API with real user tokens. Finance and Group Management agree after each step, and the backend's access log shows that the gateway delivered every fact as well. A pod without permission reaches neither the backend's HTTPS port nor the broker.
- **T16, broker only:** the smoke then runs a backend image that is built without `GroupEventListener`, so that only the broker path can change Finance. A recording proxy between the gateway and the backend shows that each fact of the journey is committed once. It loses one answer after the commit; the retry queue redelivers the fact about 30 s later and Finance answers `NO_OP`, as it does for a duplicate message. While the receiver is gone, the gateway attempts both facts and they wait in the retry queue. After a broker restart it attempts them again, and Finance still knows nothing. They commit once the receiver returns. The gateway logs no event, group or user identifiers.
- **Certificates:** the backend serves its renewed transport certificate without a restart. The running gateway signs with its renewed certificate, and Finance accepts it. The smoke's CA replacement covers both leaves as well.

| Check | Command | Outcome |
| --- | --- | --- |
| Unit at `f4ea1c41` | `./mvnw -B -ntp -o -Punit-tests -DtestParallelism=4 clean verify` | 1,441 passed |
| Integration at `78778d70` | `./mvnw -B -ntp -o -Pintegration-tests -DtestParallelism=4 clean verify` | 152 passed |
| E2E at `f4ea1c41` | `./mvnw -B -ntp -o -Pe2e-tests -DtestParallelism=4 clean verify` | 370 passed |
| k3d smoke, clean checkouts of `686585e5` and `3356dca` | `./deploy/scripts/test-k3d.sh` | Passed, including T16 |
| Deployment contracts, paired infrastructure | `python3 -m unittest discover -s deploy/tests` | 317 run, 4 skipped (no local Nginx), no failures |
| Infrastructure | `python3 -m unittest discover -s tests` | 36 run, 1 failure: the missing staging broker Secrets |

- **Reviews:** two independent reviewers examined `78778d70` with `5020815`. Neither found a Critical or High defect or a functional defect. Both found that the recorded smoke had run before the commit. They also found that the outage check did not prove a new attempt, that the lost answer could have been repeated by the HTTP client, that the renewal of the running gateway's certificate was unproven, and that Finance's admission codes were missing from the gateway's logs. All of these are corrected in `2fd4f24b`, with the smaller documentation and tooling findings. One finding needs no change: the pinned Kaniko skips unused build stages by default, so releases do not run the smoke-only build.
- **Second reviews:** two fresh reviewers examined `f4ea1c41` with `5020815`. Neither found a Critical, High or Medium defect. Their Low findings are corrected in `686585e5` and `3356dca`, which change only the k3d tooling, tests and documentation, so no third round was run. One remains: the gateway compares its deployment with the certificate only at startup, so a later certificate for another deployment would fail every delivery until it is corrected.
- **Acceptance:** dennis.block01 accepted the gateway deployment on 2026-12-31. D1 stays open for the points below.

- **Developer cluster (2026-12-31):** the maintainer ran `./deploy/scripts/k3d.sh up` at `20da85b2` with infrastructure `3356dca` on an existing developer namespace. The database volume was kept, and all five pods became ready without a new restart. The gateway's 8 consumers are subscribed, and all queues, including the dead-letter queues, are empty. RabbitMQ was new in this namespace, so the run does not show how the gateway handles an existing backlog.

Still open after the deployment:

- The P9.3a/b [connection correction](#provider-state) still blocks the acceptance of D1 as a whole.
- `InternalHttpsConfiguration` and P9.6a's `GatewayProxyConfiguration` build the same kind of TLS connector. A shared helper needs the P9.6a owner.
- A published gateway image and AMQPS, before staging or production can include the component.

**Gate:** Focused real protocol/provider suites and k3d journey with pinned source and infrastructure revisions; record exact commands and observed delivery/commit/acknowledgment evidence. **Mandatory two-agent adversarial gate** covering the real integration changes and configuration, then human acceptance of D1 evidence and authorized reset procedure before D2.

### D2 - Retire local Finance ingress and verify coherent reset (execute if P9.3c owns D6)

- [ ] Remove `GroupEventListener`, obsolete listener tests and IDs, and Finance's dependency on `groups::events`. Replace (rather than discard) meaningful producer-to-projection and recovery coverage with broker-backed evidence; update recovery/smoke tooling and check all host/fixture compositions for stale references. No Finance AMQP consumer or second projection operation.
- [ ] Apply the D6 reset contract in a disposable, explicitly authorized acceptance environment. Fence old writers and in-flight processing; reset the affected authoritative state, dependent projections, registries and all relevant broker queues including retries/dead letters, reseed via supported interfaces and verify topology before traffic resumes. Seed pre-reset obligations to prove they cannot enter the new dataset. No bespoke drain, transfer or selective cleanup migration; no normal reconciliation-triggered reset. Do not reset a live environment without operator authorization.
- [ ] Re-run T16 and T17 on the retiring candidate with the actual compatible provider artifacts. Record environment rollover/fencing, reset boundary and successful redelivery. Coordinate merge/promotion of the compatible pair; the final listener-free revision must never be activated in an environment still using local-only delivery.

**Gate:** Module structure, affected Unit/Integration/E2E, real deployed k3d evidence for T16/T17 and reset boundaries; no unresolved provider or data-safety gap. **Mandatory two-agent adversarial gate**, then maintainer review.

Suggested commit (when owned): `P9.3c-D: Retire local Finance listeners after broker verification and coherent reset`

## H2 - Aggregate acceptance of the owned scope

- [ ] Agent: complete branch cumulative self-review and two independent adversarial reviews against H0, full applicable suites with the maintainer's `testParallelism` and aggregate evidence. If P9.3c owns D6, maintainer runs CI, k3d smoke and broker-backed journey with real providers (including reset boundaries and negative paths), accepts the behavior or returns findings. If D6 is handed off, maintainer accepts the tested dual-ingress behavior and explicit P9.6b ownership of pending T16/T17; this does not accept or waive the joint broker gate. Stop at this mandatory human gate even under autonomous execution.

## Phase E - Documentation reconciliation

**Prerequisites:** H2 accepted.

- [ ] Reconcile the steady-state documents with the accepted behavior: dual ingress if D6 is handed off, otherwise the broker path as the only Finance projection ingress, its outcomes and the transition in the [messaging](../../../architecture/messaging.md) and [persistence](../../../architecture/persistence.md) architecture and the messaging design; the route policy and service-only capability in the [distributed authorization](../../../architecture/distributed-authorization.md) and [security](../../../stack/security.md) documents; operational guidance in [development.md](../../../development.md). If D6 is handed off, distinguish planned retirement from implemented behavior and link the remaining second-task acceptance gate. Point the P9.6b owner to D3/D4 and OQ-5 for its wire contract and shared client composition. Update the foundation only for agreed shared contracts.
- [ ] Search for superseded wording, including listener-specific guidance where retired, across `docs/` and verify local links.

**Gate:** Local links, stale contract search, diff check; **mandatory two-agent adversarial review** of documentation reconciliation against the accepted behavior and affected neighboring docs; maintainer review.

## H3 - Independent review and merge

- [ ] Two independent adversarial reviewers examine the complete merge request and paired infrastructure changes against the approved specification/plan and the entire system integration, not only the last phase. Resolve findings through focused increments under the same gate, re-verify affected behavior and repeat independent review of revised candidates. Run final applicable full suites and verify the actual owned revisions (including the real provider pair if owned; otherwise record the explicit pending joint gate).
- [ ] Maintainer runs the local smoke and manual acceptance, records the results, marks the owned P9.3c scope complete and authorizes the merge. If dual ingress remains, retain the outstanding D6 acceptance in the P9.6b entry with owner and handoff evidence; do not mark the overall broker integration gate complete.

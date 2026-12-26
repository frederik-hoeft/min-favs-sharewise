# P9.3c - Implementation plan

**Status:** Proposed for human review (H0). **Contract:** [Specification](specification.md). **Workflow:** [AI development workflow](../../../development/ai-development-workflow.md), human-gated.

Implement on `task/p9.3c-finance-projection-ingress`, branched from `main` at `ce21957b` and merged with `main` at `bdca77a6` (2026-12-26, bringing P9.2b1/b4 and the P9.3a/b specification). Each phase produces one focused commit, reviewed by the maintainer before the next phase starts. Autonomous execution is not authorized; if the maintainer opts in later, record the authorization, delegated phases and human gates here before continuing.

## How to execute a phase

Before editing, read [AGENTS.md](../../../../AGENTS.md), the [engineering quality](../../../../.agents/skills/engineering-quality/SKILL.md) and [autonomous review](../../../../.agents/skills/autonomous-review/SKILL.md) skills, and the [documentation](../../../../.agents/skills/documentation/SKILL.md) skill for any documentation change. Trace the affected call paths from ingress through operation scope, transaction segment and persistence, rather than treating the classes named here as a complete change list. The specification is the authoritative contract; a change to a decision returns to the specification before dependent work continues.

Select tests by the boundary a change can break, following the [backend test guide](../../../development/tests.md). Unit tests run in their owning artifact (`finance` or `hosts/modulith`); PostgreSQL Integration and E2E suites run from the reactor root with `-Dit.test`. For example, from `src/backend/sharewise`:

```bash
./mvnw -B -ntp -pl finance -am -Punit-tests -Dtest=MembershipTransitionPolicyTests \
  -Dsurefire.failIfNoSpecifiedTests=false -DrequireUnitTests=false clean verify
./mvnw -B -ntp -Pe2e-tests -Dit.test=FinanceProjectionServiceE2E,GroupEventListenerE2E verify
```

Each phase report lists the covered decisions and test cases, the exact commands and outcomes, a self-review record (severity, title, disposition, regression evidence, or "No review findings") and any unavailable checks. `.agents/local.toml` does not exist yet; the maintainer supplies `testParallelism` before the first full-suite gate.

## H0 - Specification and plan approval

- [x] Maintainer decides [OQ-1](specification.md#open-questions-and-deferrals): no split; one branch, one merge (2026-12-23).
- [x] Commit and push both documents and the backlog link to the task branch.
- [ ] Wait until P9.3a and P9.6b each have a task branch with a specification and plan, then re-check this specification against their contracts and revise it if needed. *2026-12-26:* P9.6b is approved and implemented through Phase C; P9.3a has a proposed specification but no plan. The specification was re-checked against P9.3a/b, P9.6a/b, P9.2b2/b3 and P9.1c production and revised (D3 status codes and decoding, D4 audience, D5 edge, D6 retirement, OQ-2 to OQ-5). Re-check once P9.3a has a plan.
- [ ] Maintainer decides [OQ-3](specification.md#open-questions-and-deferrals) (listener retirement under a single merge) and the ownership split of [OQ-5](specification.md#open-questions-and-deferrals).
- [ ] Maintainer approves the specification and plan.
- [x] Record whether P9.2b1 has merged into `main`: merged at `9016e586` and merged into this branch.

## Phase A - Simplified membership contract and recovery retirement

**Covers:** D1, D2, D7; P93C-T01 to T05. **Prerequisites:** H0. No dependency on P9.2b1, P9.3a or P9.6b.

- [ ] Replace `Duplicate`, `Stale` and `Contradiction` with one `Unchanged` transition in `MembershipTransitionPolicy`; reduce `MembershipOutcome` to `INSERTED`, `SUPERSEDED` and `UNCHANGED`. Log the equal-revision state mismatch once at `WARN` from `FinanceProjectionService`, inside the abstaining segment. Delete `ConflictingMembershipFactException` and update the listener's and service's contract documentation.
- [ ] Adapt the policy, service, concurrency and listener tests: equal-revision mismatches abstain, keep the first committed state, complete their publication and emit the diagnostic. Keep the existing coverage of ordering, tombstones, lifecycle states, rollback and bystander isolation.
- [ ] Delete `resolve_membership_contradiction.sql`, the `db/recovery` directory and `MembershipContradictionRecoveryE2E`, together with any test support used only by them.
- [ ] Audit the Group producer tests named in D7 and add the missing cases for distinct revisions and matching publications under concurrent and failed changes.
- [ ] Reconcile the documents that would otherwise describe removed behavior: remove the development runbook section and its mention in "Inspect and resubmit event publications"; rewrite the contradiction paragraphs and the verification paragraph of the messaging architecture; update the decision table and failure paragraph of the persistence architecture. Search for `ConflictingMembershipFactException`, `contradict`, `DUPLICATE` and `STALE` across `docs/` and the backend. Historical task and foundation documents stay unchanged.

**Gate:** Focused Unit tests for the policy, service and listener; E2E `FinanceProjectionServiceE2E`, `FinanceProjectionConcurrencyE2E`, `GroupEventListenerE2E`, `GroupFinanceDeliveryE2E`, `GroupMembershipE2E` and any new producer E2E; `ApplicationModuleStructureTests`; `git grep` for dangling references; `git diff --check`. Maintainer review.

Suggested commit: `P9.3c-A: Treat non-newer membership facts as no-ops and retire contradiction recovery`

## Phase B - Private projection HTTP ingress

**Covers:** D3, the route declaration and audience binding of D4, the dual path of D6; P93C-T06 to T11 and the audience cases of T13. **Prerequisites:** Phase A accepted; P9.2b1 merged (done); P9.2b2/b3 merged into `main` and merged into this branch, with affected tests re-run.

- [ ] Add the projection controller beside `GroupEventListener` in `finance.internal.events`, so that one package owns Group fact ingress and both adapters build the same commands. Declare `@ApiAccess(value = SERVICE, principals = "finance-messaging-gateway", audience = "urn:sharewise:api:finance")` and explicit `@PostMapping` routes under the D3 prefix.
- [ ] Implement strict request decoding with Finance-owned DTOs: closed field sets, canonical UUIDs, lossless positive 64-bit revision, UTC `Z` `occurredAt`, path/body group correlation. Reuse `CanonicalUuid` and the shared `validation_failed` problem rather than a second validation mechanism; check whether P9.2b1's `StrictJson` already provides the strict reader. Ensure unknown or duplicate fields fail regardless of the global JSON mapper configuration, and that malformed JSON yields `validation_failed`, not the framework's `malformed_request`.
- [ ] Map operation outcomes to `COMMITTED` and `NO_OP`; return the correlated response with `no-store`. Let exceptions propagate to the existing problem handling so that they surface as `5xx` without a success claim.
- [ ] Extend `ApiRouteAuthorizationManager` so that `SERVICE` admission requires a non-blank `@ApiAccess.audience` that exactly matches the verified profile audience, reusing P9.2b2/b3's `DELEGATED` check. Update the admission tests that currently assert `SERVICE` without audience (`BearerSourceAdmissionTests` probe route) and the `FullApplicationIamIngressTests` inventory assertion that only the verify routes declare an audience.
- [ ] Configure the modulith's test composition to verify Service JWTs for `urn:sharewise:api:finance` from the Messaging Gateway principal, using the P9.2b1 inbound configuration and `TestServiceTokens`. Cover a gateway token addressed to the Groups or IAM API on a host that verifies that audience.
- [ ] Add Unit tests for decoding and outcome mapping, and HTTP E2E tests for T06 to T11, using real signed gateway credentials and the existing Finance HTTP and statement-log fixtures. Inject the commit failure with the existing projection failure hooks rather than a new mechanism.

**Gate:** Focused Unit tests; E2E for the new HTTP suite, the projection suites and `FinanceRouteAuthorizationE2E` (which fails until Phase C classifies the routes, so Phases B and C may be reviewed together if the maintainer prefers a green intermediate state); `ApplicationModuleStructureTests`. Maintainer review.

Suggested commit: `P9.3c-B: Expose private Finance projection routes for the Messaging Gateway`

## Phase C - Exhaustive route policy and private exposure

**Covers:** D4 inventory, D5; P93C-T12 to T15. **Prerequisites:** Phase B; P9.1c production merged into `main` and into this branch, so the edge rules target the infrastructure repository (otherwise apply the D5 fallback).

- [ ] Turn `FinanceRouteAuthorizationE2E` into the D4 policy inventory: reviewed route-to-policy map, declared `@ApiAccess` check per route, existing `GROUP_MEMBER` challenge proof, and cross-policy rejection in both directions with real direct, delegated and service credentials. Assert no `finance` statement and unchanged committed state for every rejection, plus a positive control per policy. Check whether other route inventories, such as `RestrictedCompositionRouteInventoryTests`, need the new routes.
- [ ] Reject the private prefix at every Traefik route that forwards `/api`, on the normalized path: the developer, staging and production overlays in the infrastructure repository and `deploy/k3d/origin/ingress.yaml` and `fixture-ingress.yaml` here. Prefer excluding the prefix from the backend router so that the request falls through to the static frontend, which answers `404` for `/api/`; verify Traefik's path sanitization for encoded and duplicated separators. Deliver it as a compatible application/infrastructure pair. Extend the deployment-contract tests and the k3d smoke with public requests to the private prefix.
- [ ] Confirm that the backend's cluster-internal Service remains the only path for the gateway and record the NetworkPolicy follow-up for P9.4a.

**Gate:** `FinanceRouteAuthorizationE2E` and the other affected E2E suites; deployment-contract tests (`python3 -m unittest discover -s deploy/tests`) and the infrastructure repository's manifest checks for the paired revision; `python3 scripts/ci/check-script-modes.py`; `git diff --check`. Maintainer review.

Suggested commit: `P9.3c-C: Classify every Finance route and keep projection ingress private`

## H1 - Aggregate acceptance of A to C

- [ ] Agent: review the complete branch against the specification, run the full Unit, Integration and E2E suites with the maintainer's `testParallelism`, and publish the aggregate evidence.
- [ ] Maintainer: review the increments, run CI and the k3d smoke (`./deploy/scripts/test-k3d.sh`), and accept the implemented behavior or return findings for focused follow-up commits.

## Phase D - Broker path verification and listener retirement

**Covers:** D6; P93C-T16, T17. **Prerequisites:** P9.3a merged with Group facts externalized and the Finance subscription provisioned; P9.6b merged and deployable on k3d against the modulith, with its signing identity provisioned and its credential provider signing for `urn:sharewise:api:finance` (OQ-5); decision on OQ-3.

- [ ] Enable `sharewise.service.inbound` for the deployed modulith (principal `finance-messaging-gateway`, audience `urn:sharewise:api:finance`, Credential Signing CA) in the infrastructure repository, as OQ-5 assigns it.
- [ ] With both paths active, run the broker-backed journey on k3d: Group changes through the public API reach Finance through RabbitMQ and the gateway; a dropped response redelivers as `NO_OP`; a duplicate acknowledges without a second write.
- [ ] Remove `GroupEventListener`, its tests and listener IDs, and the `groups::events` entry in Finance's `allowedDependencies`. Account for residual registry rows of the retired listener IDs as decided in OQ-3 (proposed: the D6 precondition check in the runbook and a reviewed Flyway migration), and document the release procedure.
- [ ] Update the deployment smoke so that Finance projection is verified through the broker path, and confirm that no deployment still relies on the local listener.

**Gate:** Module structure tests; affected E2E suites; deployed k3d evidence for T16 and T17 recorded by the maintainer. Maintainer review.

Suggested commit: `P9.3c-D: Retire the local Finance listeners after verifying the broker path`

## H2 - Aggregate acceptance of D

- [ ] Agent: full suites with the maintainer's `testParallelism` and aggregate evidence. Maintainer: CI, k3d smoke and the broker-backed journey; accepts the behavior or returns findings.

## Phase E - Documentation reconciliation

**Prerequisites:** H2 accepted.

- [ ] Reconcile the steady-state documents with the accepted behavior: the broker path as the only Finance projection ingress, its outcomes and the transition in the [messaging](../../../architecture/messaging.md) and [persistence](../../../architecture/persistence.md) architecture and the messaging design; the route policy and service-only capability in the [distributed authorization](../../../architecture/distributed-authorization.md) and [security](../../../stack/security.md) documents; operational guidance in [development.md](../../../development.md). Update the Phase 9 foundation only where an agreed shared contract changed, and point the P9.6b owner to D3 for its OQ-3 and OQ-4.
- [ ] Search for superseded wording, including listener-specific guidance, across `docs/` and verify local links.

**Gate:** Documentation review by the maintainer.

## H3 - Independent review and merge

- [ ] Independent agent review of the complete merge request against the specification; resolve findings and re-verify affected behavior.
- [ ] Maintainer runs the local smoke and manual acceptance, records the results, marks P9.3c complete in the backlog and authorizes the merge.

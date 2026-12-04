# P4.5 - Downstream authorization integration: specification

**Status:** Draft for review, revision 2 (D2 revised after the P2.2e lessons); not yet approved. **Scope:** [P4.5](../backlog.md#phase-4---expenses-history-and-balances-vertical-slice). **Workflow:** [AI development workflow](../../../development/ai-development-workflow.md); see the [implementation plan](plan.md). **Contracts:** [distributed authorization](../../../architecture/distributed-authorization.md), [P2.5 specification](../p2.5-distributed-authorization/specification.md), [P2.2e specification](../p2.2e-authoritative-iam-lookup/specification.md), [Phase 4 foundation](../../integration/phase-4-foundation.md#mutation-authorization-and-failure-contracts) and [Phase 5 foundation](../../integration/phase-5-foundation.md#settlement-operations-and-authorization).

## Starting point

| Building block | State on `main` and open branches |
| --- | --- |
| P2.5 infrastructure | Implemented. Credential admission verifies and correlates evidence before application entry. `GroupAuthorizationContext.requireMember`/`requireAdministrator` answer from admitted, operation-scoped evidence without database access. `GroupAuthorizationPort.verifyCurrent(groupId)` performs an authoritative lookup outside a consumer transaction (`INELIGIBLE`/`UNAVAILABLE`). The frontend handles challenges with credential and requirement caches. |
| Expense mutations (P4.2) | Merged. `ExpenseMutationProtocol` calls `requireMember` directly, propagates the failure as `ExpenseFailure.NotAdmitted`, validates input and runs one write segment that locks the root and checks readiness, lifecycle and actor eligibility after the lock. `ExpenseProblems` maps the challenge with requirement ID `group-membership` and `path_affine` caching. |
| Reads (P4.3), Settlements (P5.1b/c), balances (P5.2), lifecycle (P5.3) | In progress or not started. Their authorization rules are fixed by the Phase 4 and 5 foundations. P5.1b evolves `ExpenseMutationProtocol` into the shared financial mutation workflow. |
| Frontend | `core/finance/finance-api.ts` sends Finance requests through the shared authenticated transport; a Vitest case proves challenge, issuance and replay against fixtures. Live behavior is unverified. |

P4.5 therefore adds no new authorization mechanism. It fixes uniform authorization **semantics** for all Finance routes, records the freshness decision per operation, consolidates the Finance HTTP mapping of authorization failures, closes frontend gaps, and proves the behavior live.

## Design principle (lesson from P2.2e)

P2.2e removed Group Management's `CallerAdmission` facade: it combined authentication forwarding with local projection checks as a universal preflight, which added database round trips, rejected callers during replication lag and hid the cost of each operation. The lesson for Finance: **centralize genuinely shared mechanisms, but do not merge authentication, authorization, replication readiness and business invariants into a universal preflight.** Uniform authorization semantics do not require a uniform admission component. A Finance actor is a replicated financial identity, not evidence of current Group membership, and Finance keeps its event-driven projection; an attestation never reconstructs a missing actor.

## Objectives

1. One authorization matrix for every Finance route, with one requirement ID and one HTTP mapping of authorization failures, and no route that can be merged without protection.
2. An explicit freshness decision for every operation class, matching the foundations and the P4.2 decision.
3. Frontend behavior for challenges, terminal denials, administrator-only actions and authority outages that never replays unsafely.
4. Live evidence: real Group-issued attestations, real HTTP ingress, deployed stack and manual multi-account acceptance.

## Out of scope

- IAM session freshness checks on Finance operations (`IdentityPort.verifyCurrent`): not required by any foundation, so decided against despite the backlog wording; D1 records the per-operation decision.
- New roles, a policy engine, remote verification or introspection, changes to Group issuance or attestation lifetime.
- A Finance admission facade over `GroupAuthorizationContext`/`GroupAuthorizationPort` (D2).
- The business rules of the operations (payer, party, lifecycle, revision checks) and the evolution of `ExpenseMutationProtocol` into the shared financial mutation workflow: P4.2, P4.3, P5.1–P5.3.
- Host provisioning: P2.6c/d. Deployed acceptance runs on that host when it exists, otherwise on the local production-style Compose stack (Q4).

## Decisions

### D1 - Authorization matrix

| Operation class | Group attestation | Active caller actor | Current Group verification | Denial outcomes |
| --- | --- | --- | --- | --- |
| **Financial reads**: expenses, detail, journal, history, actors, balances, Settlements (P4.3, P5.1c, P5.2) | Member (any role) for the group in the path | No; former actors without evidence are denied | No | Missing evidence `401 attestation_required`; invalid evidence `401 invalid_attestation`. |
| **Monetary mutations**: create, correct, remove expenses and Settlements (P4.2, P5.1b) | Member | Yes, checked under the root lock | No | As above; then the operation's own `409`/`403`/`404` codes. |
| **Close and reopen** (P5.3) | Administrator | Yes, under the root lock | No | Member-only evidence: terminal `403` (code see Q1), not a renewable challenge. |
| **Archive** (P5.3) | Administrator | Yes, under the root lock | Yes, before the Finance segment | `INELIGIBLE` or non-admin result: `403`. `UNAVAILABLE`: `503 finance_authority_unavailable`, no automatic replay. |

Attestation validity (120 s plus verification skew) and actor activity are **separate requirements**, not two authorities on organizational membership; both may be stale at the same time. Archive's current verification establishes point-in-time authority, not a lock or lease.

**Ordering.** External authorization (the attestation, and for archive the current verification) happens before protected Finance access. Local eligibility and invariants (root readiness and lifecycle, actor activity, payer or party rules, revisions) are checked **inside** the business transaction after the root lock, with fresh post-lock reads and cohesive, operation-oriented queries. There is no separate actor-existence or readiness preflight.

**Response codes.** A missing primary credential is `401 authentication_required`, an invalid one `401 invalid_credential`. Missing or invalid evidence is `401` (challenge); sufficient evidence with an insufficient role is `403`. Loss of scoped access (any `401`, or the administrator `403`) is distinguished from ordinary domain outcomes: `finance_expense_not_found` or `finance_payer_required` concern one entity and do not invalidate the workspace. **Non-disclosure** (Phase 4 foundation, API-06): before authorization, every scoped denial is one of the `401` challenges above, so an unauthorized caller learns nothing about group existence, readiness or entities.

### D2 - No admission facade; shared HTTP mapping only

Finance operations and their shared workflows call the published capabilities directly: `GroupAuthorizationContext.requireMember`/`requireAdministrator` for attestation evidence and `GroupAuthorizationPort.verifyCurrent` for archive. P4.5 adds **no** `FinanceAdmission` wrapper and does not move the check out of `ExpenseMutationProtocol`; a wrapper would only rename methods that already return typed outcomes and would hide that `verifyCurrent` is a remote lookup while the others are not.

What is genuinely shared is the **HTTP translation** of authorization failures. P4.5 consolidates it in one Finance web helper (working name `FinanceAuthorizationProblems`, package `finance.internal.api`) that owns:

- the challenge for `AttestationRequired` with requirement ID `group-membership` and `path_affine` caching (moved from `ExpenseProblems.MEMBERSHIP_REQUIREMENT`, wire behavior unchanged);
- `Unauthenticated` as `401 authentication_required`;
- `InsufficientPermissions` as the administrator `403` (Q1), replacing today's `IllegalStateException` branch;
- `UNAVAILABLE` as `503 finance_authority_unavailable` and `INELIGIBLE` as `403`.

`ExpenseProblems` and later the Settlement, read and lifecycle problem mappings delegate to it. Archive orchestration stays in the P5.3 lifecycle operation: it requires the administrator attestation, calls `verifyCurrent` **before** opening the Finance segment, checks that the authoritative result names the same caller and group and the `ADMIN` role, fails closed on denial and unavailability without falling back to the attestation, and revalidates mutable Finance predicates under the root lock. A reusable capability is extracted only if real duplication appears.

### D3 - One requirement ID for all Finance routes

All Finance routes ask for the same credential (Group, `membership`, scope = group ID). The role inside the attestation decides administrator operations, so a second requirement ID would only split the cache. Consequence: a just-promoted member keeps receiving `403` on administrator actions until the cached attestation expires (about two minutes) or the tab reloads; documented behavior (P2.5: "a valid member attestation when admin is required is a denial").

### D4 - Verification: route inventory plus operation tests

- **Route inventory guard** (`FinanceRouteAuthorizationE2E`): starts the real application with PostgreSQL, enumerates every handler mapping below `/api/finance/` and asserts that each route, called by a real member with an active actor and a valid bearer but without attestation, answers `401 attestation_required` with requirement ID `group-membership`, `path_affine` caching and `no-store`, and leaves the committed Finance state unchanged. New routes need no test fakes; an unprotected new route fails the build.
- **Application-operation tests:** missing or wrong-scope evidence prevents protected access; ordinary reads and mutations make **no** synchronous authority call; archive denial or outage opens no Finance segment; actor eligibility is checked within the business transaction.
- **Statement budgets:** representative SQL statement-count regressions for one read and one mutation detect redundant authorization or preflight queries.

### D5 - Frontend

Finance requests keep using the shared transport; feature code never handles tokens. P4.5 verifies and, where needed, completes:

- loss of scoped access (`401` after a failed replay, administrator `403`) clears inaccessible Finance data and disables the affected actions (Phase 4 foundation, API-07); entity-level `404`/`403` domain outcomes affect only that entity;
- administrator-only actions are offered only when the caller's role allows them, and a `403` on them shows an explanation instead of retrying;
- `503 finance_authority_unavailable` and uncertain mutation outcomes are shown as such and never replayed automatically;
- a challenge on a mutation is replayed at most once, through the shared protocol only.

### D6 - Live acceptance

- **Backend HTTP E2E** with real Group issuance for one read and one expense mutation: no attestation, attestation for another group, user or session, expired, tampered, removed member after the actor projection caught up. With P5.3: member on close, demoted admin and authority outage on archive.
- **Deployed smoke:** `deploy/scripts/api-http-smoke.py` gains a Finance flow (create a group, acquire an attestation, create and read an expense, read balances).
- **Manual acceptance:** two accounts in one group plus an outsider in a browser, following the checklist in the plan.

## Requirements and acceptance cases

| ID | Requirement / scenario | Expected | Level |
| --- | --- | --- | --- |
| FA-01 | Route inventory (D4). | Every Finance route challenges without attestation; no effect. | HTTP E2E |
| FA-02 | Read with member attestation, without Finance actor (new member before replication). | `200` on an activated root; no actor preflight. | HTTP E2E |
| FA-03 | Attestation for another group, another user or session, expired, tampered; missing and invalid bearer. | `401` with the codes of D1, no Finance information, no effect. | HTTP E2E |
| FA-04 | Removed member: attestation still valid, actor already removed. | Mutation rejected by the in-transaction actor check; read allowed until expiry. | E2E |
| FA-05 | Member attestation on close/reopen. | Terminal `403`, no challenge, no effect. | HTTP E2E (with P5.3) |
| FA-06 | Archive with stale admin attestation after demotion; with `UNAVAILABLE` authority; result for another caller or group. | `403` resp. `503 finance_authority_unavailable`; no Finance segment opened. | E2E (with P5.3) |
| FA-07 | Frontend: cold, warm and second-route requests. | 3, 1, 2 HTTP requests (DA-T10 for Finance). | Vitest |
| FA-08 | Frontend: loss of access, entity-level `404`/`403`, admin-only action as member, `503`, uncertain mutation. | Data cleared only on loss of access; explanation shown; no automatic replay. | Vitest |
| FA-09 | Deployed Finance smoke (D6). | Passes on the Compose acceptance stack and on the deployed host. | Deployment |
| FA-10 | Manual two-account browser acceptance. | Checklist in the plan completed by a human. | Manual |
| FA-11 | Application-operation tests (D4). | No synchronous authority call for reads and mutations; eligibility checked in the transaction. | Integration |
| FA-12 | Statement budgets (D4). | One read and one mutation keep their agreed statement counts. | Integration |

**Acceptance is staged.** P4.5 is *accepted for Phase 4* when FA-01 to FA-04 and FA-07 to FA-12 pass for the routes that exist, the pipeline is green, an independent review has no unresolved findings, and the [security design](../../../stack/security.md) and [distributed authorization](../../../architecture/distributed-authorization.md) documentation name Finance as an implemented consumer with this matrix. FA-05 and FA-06 are recorded as **pending P5.3** and verified when the lifecycle operations exist; until then no document claims archive verification.

## Coordination

| Counterpart | Agreement |
| --- | --- |
| P5.1b (Frederik) | Owns the evolution of `ExpenseMutationProtocol` into the shared financial mutation workflow and the migration of its Expense consumers; the workflow keeps calling the published authorization capabilities directly. P4.5 does not refactor it. Common failure contracts and merge order are agreed between the two branches. |
| P4.2 / P4.3 (Dennis) | Matrix D1; `ExpenseProblems` and the P4.3 read mappings delegate authorization failures to the shared helper (D2). Integration order with P4.3a agreed to avoid conflicts in `finance.internal.api`. |
| P5.3 owner | Archive orchestration per D2; administrator denial code (Q1). |
| P4.4c owner | P4.5 extends `api-http-smoke.py` (API level); P4.4c extends `src/frontend/tests/deployed` (browser) and the full workflow conformance. One shared manual session is enough. |
| P2.6c/d | Deployed acceptance on the eduDScloud host once it runs (Q4). |

## Open questions

| ID | Question | Proposal |
| --- | --- | --- |
| Q1 | Which code does the administrator denial use? | No HTTP mapping for `GroupAuthorizationFailure.InsufficientPermissions` exists yet; `ExpenseProblems` throws `IllegalStateException` for it. Proposal: `403` with code `finance_administrator_required` in the shared helper. The frontend already classifies `403` as a denial (`finance-problems.ts`); add the code to the P5 code table together with the P5.3 owner. |
| Q2 | Does P4.5 move the check out of `ExpenseMutationProtocol`? | No (D2). P5.1b owns the protocol's evolution. Resolved after the P2.2e review. |
| Q3 | Do reads need an actor? | No (foundation): authorized members read, including history before they joined. |
| Q4 | Deployed acceptance target if the eduDScloud host is not ready before the presentation? | Run FA-09 on the local production-style Compose stack and repeat on the host later. |
| Q5 | Should expense mutations use `verifyCurrent` after all? | No, keep P4.2 Q2b; only archive needs current authority. |
| Q6 | When does the shared helper land relative to P4.3a and P5.1b? | Proposal: right after P4.3a merges; P5.1b rebases onto it. To be agreed. |

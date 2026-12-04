# P4.5 - Downstream authorization integration: specification

**Status:** Draft for review; not yet approved. **Scope:** [P4.5](../backlog.md#phase-4---expenses-history-and-balances-vertical-slice). **Workflow:** [AI development workflow](../../../development/ai-development-workflow.md); see the [implementation plan](plan.md). **Contracts:** [distributed authorization](../../../architecture/distributed-authorization.md), [P2.5 specification](../p2.5-distributed-authorization/specification.md), [Phase 4 foundation](../../integration/phase-4-foundation.md#mutation-authorization-and-failure-contracts) and [Phase 5 foundation](../../integration/phase-5-foundation.md#settlement-operations-and-authorization).

## Starting point

| Building block | State on `main` and open branches |
| --- | --- |
| P2.5 infrastructure | Implemented: `GroupAuthorizationContext.requireMember`/`requireAdministrator`, `AttestationProblems`, `GroupAuthorizationPort.verifyCurrent(groupId)` with `INELIGIBLE`/`UNAVAILABLE`, Group issuance, frontend challenge handling with credential and requirement caches. |
| Expense mutations (P4.2) | On `task/p4.2-expense-mutations`: every route requires member evidence for the group in the path (EXM-A02) and answers `401 attestation_required` with requirement ID `group-membership` and `path_affine` caching. Mutations additionally require an active Finance actor under the root lock (EXM-A05). The P4.2 owner and P4.5 agreed: P4.2 protects its routes; P4.5 owns the frontend adapters and live and deployed authorization acceptance ([P4.2 Q2/Q2b](#coordination)). |
| Reads (P4.3), Settlements (P5.1b/c), balances (P5.2), lifecycle (P5.3) | Not implemented yet. Their authorization rules are fixed by the Phase 4 and 5 foundations. |
| Frontend | `core/finance/finance-api.ts` already sends Finance requests through the shared authenticated transport; a Vitest case proves challenge, issuance and replay against fixtures. Live behavior is unverified. |

P4.5 therefore does not invent a new mechanism. It makes the authorization of **all** Finance routes uniform, records the freshness decision per operation in one place, closes gaps in the frontend, and proves the behavior live: HTTP with real issuance, the deployed Compose stack and a two-account browser acceptance.

## Objectives

1. One Finance authorization policy for every Finance route, with one requirement ID, one problem mapping and no route that can be merged without protection.
2. An explicit freshness decision for every operation class, matching the foundations and the P4.2 decision.
3. Frontend behavior for challenges, terminal denials, administrator-only actions and authority outages that never replays unsafely.
4. Live evidence: real Group-issued attestations, real HTTP ingress, deployed stack and manual multi-account acceptance.

## Out of scope

- IAM session freshness checks on Finance operations (`IdentityPort.verifyCurrent`): not required by any foundation, so decided against despite the backlog wording; D1 records the per-operation decision.
- New roles, a policy engine, remote verification or introspection, changes to Group issuance or attestation lifetime.
- The business rules of the operations themselves (payer, party, lifecycle, revision checks): they stay with P4.2, P4.3, P5.1–P5.3.
- Host provisioning: P2.6c/d. P4.5's deployed acceptance runs on that host when it exists, otherwise on the local production-style Compose stack (Q4).

## Decisions

### D1 - Authorization matrix

| Operation class | Required evidence | Freshness | Denial outcomes |
| --- | --- | --- | --- |
| **Financial reads**: expenses, expense detail, journal, entity history, actors, balances, Settlements (P4.3, P5.1c, P5.2) | Member attestation (any role) for the group in the path. No Finance actor required; former actors without evidence are denied. | Attestation validity: 120 s plus verification skew. Reads are not consequential. | Missing evidence: `401 attestation_required`. Invalid evidence: `401 invalid_attestation`. |
| **Monetary mutations**: create, correct, remove expenses and Settlements (P4.2, P5.1b) | Member attestation **and** an active caller actor under the Finance root lock; party or payer rules on top. | Attestation plus the replicated actor (two independent barriers, P4.2 Q2b). No synchronous Group call. | As above; then the operation's own `409`/`403` codes after admission. |
| **Close and reopen** (P5.3) | Attestation with role `ADMIN` **and** an active caller actor. | Attestation validity. | Member-only evidence: terminal `403` (insufficient permission, not a renewable challenge; code see Q1). |
| **Archive** (P5.3) | Administrator attestation and an active caller actor, plus `GroupAuthorizationPort.verifyCurrent(groupId)` returning `ADMIN`, called **before** the Finance transaction segment. | Authoritative point-in-time check; a stale attestation never substitutes. | `INELIGIBLE` or non-admin role: `403`. `UNAVAILABLE`: `503 finance_authority_unavailable`, no automatic replay. |

Every check happens before any Finance read or effect. **Non-disclosing policy** (Phase 4 foundation, API-06): before admission, every scoped denial is `401 attestation_required` or `401 invalid_attestation`, and a missing or invalid bearer is `401 authentication_required`; `404`, not-ready and domain codes appear only after admission. An unauthorized caller learns nothing about group existence, readiness or entities.

### D2 - One shared Finance admission component

A small operation-scoped component in `finance.internal.authorization` (working name `FinanceAdmission`) wraps `GroupAuthorizationContext` and `GroupAuthorizationPort` with three methods: `member(groupId)`, `administrator(groupId)` and `currentAdministrator(groupId)` (the last one rejects an active segment, like the port). They return typed results, never HTTP. One HTTP helper maps the failures to `ProblemDetail` with the requirement ID `group-membership` and `path_affine` caching, because the group ID is part of every Finance path. P4.2's existing check (`ExpenseMutationProtocol`, `ExpenseProblems.MEMBERSHIP_REQUIREMENT`) is moved onto this component without changing its wire behavior, after P4.2 is merged (Q2). P4.3 and P5 use it from the start.

### D3 - One requirement ID for all Finance routes

All Finance routes ask for the same credential (Group, `membership`, scope = group ID). The role inside the attestation decides whether administrator operations are allowed, so a second requirement ID would only split the cache. Consequence: a member who was just promoted keeps receiving `403` on administrator actions until the cached attestation expires (at most about two minutes) or the tab reloads. This is documented user-facing behavior, not a defect (P2.5: "a valid member attestation when admin is required is a denial").

### D4 - Route inventory guard

An E2E test (`FinanceRouteAuthorizationE2E`) starts the real application with PostgreSQL, enumerates every handler mapping below `/api/finance/` and asserts that each route, called by a real member with an active actor and a valid bearer but without attestation, answers `401 attestation_required` with requirement ID `group-membership`, `path_affine` caching and `no-store`, and leaves the committed Finance state unchanged. Because it runs against the real beans, new routes need no test fakes. A new Finance route without authorization therefore fails the build, whoever adds it.

### D5 - Frontend

Finance requests keep using the shared transport; feature code never handles tokens. P4.5 verifies and, where needed, completes:

- terminal `401`/`403`/`404` after admission clears inaccessible Finance data and disables actions (Phase 4 foundation, API-07);
- administrator-only actions are offered only when the caller's role allows them, and a `403` on them shows an explanation instead of retrying;
- `503 finance_authority_unavailable` and uncertain mutation outcomes are shown as such and never replayed automatically;
- a challenge on a mutation is replayed at most once, through the shared protocol only.

### D6 - Live acceptance

- **Backend HTTP E2E** with real Group issuance: for one read, one expense mutation, and (when P5.3 exists) close and archive: no attestation, attestation for another group, for another user or session, expired, member instead of admin, removed member after the actor projection caught up, and authority outage for archive.
- **Deployed smoke:** `deploy/scripts/api-http-smoke.py` gains a Finance flow (create a group, acquire an attestation, create and read an expense, read balances) so the Compose acceptance and a deployed host exercise Finance authorization end to end.
- **Manual acceptance:** two accounts in one group plus an outsider in a browser, following the checklist in the plan.

## Requirements and acceptance cases

| ID | Requirement / scenario | Expected | Level |
| --- | --- | --- | --- |
| FA-01 | Route inventory (D4). | Every Finance route challenges without attestation; no effect. | HTTP E2E |
| FA-02 | Read with member attestation, without Finance actor (new member before replication). | `200` on an activated root; not-ready only after admission. | HTTP E2E |
| FA-03 | Attestation for another group, another user or session, expired, tampered. | `401` (`attestation_required` or `invalid_attestation`), no Finance information, no effect. | HTTP E2E |
| FA-04 | Removed member: attestation still valid, actor already removed. | Mutation rejected with the actor outcome; read allowed until expiry (documented D1). | E2E |
| FA-05 | Member attestation on close/reopen. | Terminal `403`, no challenge, no effect. | HTTP E2E (with P5.3) |
| FA-06 | Archive with stale admin attestation after demotion; with `UNAVAILABLE` authority. | `403` resp. `503 finance_authority_unavailable`; no segment opened. | E2E (with P5.3) |
| FA-07 | Frontend: cold, warm and second-route requests. | 3, 1, 2 HTTP requests (DA-T10 for Finance). | Vitest |
| FA-08 | Frontend: terminal denial, admin-only action as member, `503`, uncertain mutation. | Data cleared or explanation shown; no automatic replay. | Vitest |
| FA-09 | Deployed Finance smoke (D6). | Passes on the Compose acceptance stack and on the deployed host. | Deployment |
| FA-10 | Manual two-account browser acceptance. | Checklist in the plan completed by a human. | Manual |

P4.5 is accepted when FA-01 to FA-10 pass (FA-05/06 as soon as P5.3 exists), the pipeline is green, an independent review has no unresolved findings, and the [security design](../../../stack/security.md) and [distributed authorization](../../../architecture/distributed-authorization.md) documentation name Finance as an implemented consumer with this matrix.

## Coordination

| Counterpart | Agreement needed |
| --- | --- |
| P4.2 / P4.3 owner (Dennis) | Matrix D1 and the move of the P4.2 check onto `FinanceAdmission` after the P4.2 merge (Q2); P4.3 uses the component from the start. |
| P5 owners | P5.1b/c, P5.2 and P5.3 use `FinanceAdmission`; P5.3 implements archive with `currentAdministrator`. |
| P4.4c owner | Live acceptance overlaps: P4.5 delivers the authorization cases and extends `api-http-smoke.py` (API level); P4.4c extends `src/frontend/tests/deployed` (browser) and the full workflow conformance. One shared manual session is enough. |
| P2.6c/d | Deployed acceptance on the eduDScloud host once it runs (Q4). |

## Open questions

| ID | Question | Proposal |
| --- | --- | --- |
| Q1 | Which code does the administrator denial use? | No HTTP mapping for `GroupAuthorizationFailure.InsufficientPermissions` exists yet; P4.2's `ExpenseProblems` currently throws `IllegalStateException` for it, and the shared helper replaces that branch. Proposal: `403` with code `finance_administrator_required`. The frontend already classifies every `403` as a terminal denial (`finance-problems.ts`), so it needs no new branch; add the code to the P5 code table together with the P5.3 owner. |
| Q2 | Who moves the P4.2 check onto `FinanceAdmission`? | P4.5, in one small commit after P4.2 is merged, with a test that the wire behavior is unchanged. |
| Q3 | Do reads need an actor? | No (foundation): authorized members read, including history before they joined. |
| Q4 | Deployed acceptance target if the eduDScloud host is not ready before the presentation? | Run FA-09 on the local production-style Compose stack and repeat on the host later. |
| Q5 | Should expense mutations use `verifyCurrent` after all? | No, keep P4.2 Q2b; only archive is irreversible enough to need it. |

# P4.5 - Downstream authorization integration: implementation plan

**Status:** Revision 3, together with the [P4.5 specification](specification.md), whose [verification status](specification.md#verification-status) maps every acceptance case to its test. Checkboxes mark verified and human-approved work. **Workflow:** [AI development workflow](../../../development/ai-development-workflow.md).

## Baseline and prerequisites

- [x] P2.5 (attestations, `GroupAuthorizationContext`, `GroupAuthorizationPort`, frontend challenge protocol) is merged.
- [x] Specification and plan reviewed in the draft MR; matrix D1 confirmed by the P4.2/P4.3 owner and the P5 owners.
- [x] P4.2 merged into `main`.
- [x] Integration order of the `FinanceProblems` extension with P4.3a and P5.1b agreed (Q6).
- [x] P4.3 routes available (needed to complete Phase C); P5.3 available for FA-05/FA-06. P4.3a, P5.1b/c, P5.2, P5.3a and P5.3b are merged.
- [x] Validation per phase: `./mvnw clean verify`, frontend `npm test`, green GitLab pipeline.

Phases B to E follow the providers as they land; nothing in this task blocks P4.2, P4.3 or P5.

```mermaid
flowchart LR
    A["A: Spec, plan, agreement"] --> B["B: Route inventory + shared HTTP mapping"]
    B --> C["C: Adoption by P4.3 / P5 routes"]
    B --> D["D: Frontend gaps"]
    C --> E["E: Live + deployed acceptance"]
    D --> E
```

## Phase A - Specification and agreement (now)

- [x] Draft MR with specification and plan; post the matrix D1 in Discord for the P4.2/P4.3 owner and the P5 owners.
- [x] Revise D2 after the P2.2e lessons: no admission facade; P5.1b owns the mutation workflow (Q2 resolved).
- [x] Record the answers to Q1, Q4 and Q6 in the specification.

**Suggested commit:** `P4.5: Specify and plan Finance authorization integration`

## Phase B - Route inventory and shared HTTP mapping

**Scope:** D2, D3, D4; FA-01.

- [x] `FinanceRouteAuthorizationE2E`: enumerate all handler mappings below `/api/finance/` and assert the challenge without attestation and no effect. The inventory now equals the 16 reviewed routes, so a new route fails until it is reviewed against D1; `CommittedState` includes Settlements. Awaiting review.
- [x] Extend P4.3a's `FinanceProblems` (D2): administrator `403 finance_administrator_required` (Q1), `INELIGIBLE` `403`, `UNAVAILABLE` and mismatching results `503 finance_authority_unavailable`. The `403` is delivered by P5.3a; the `503` and `INELIGIBLE` mappings with `LifecycleProblemsTests` by P5.3b (Q6). Nothing left for P4.5.

**Suggested commits:** `P4.5-B: Guard every Finance route with a route inventory test`, `P4.5-B: Map every Finance authorization failure in FinanceProblems`

## Phase C - Adoption by the other Finance routes

**Scope:** D1 for reads, Settlements, balances and lifecycle; FA-02, FA-04, FA-11, FA-12; FA-05 and FA-06 when P5.3 exists.

- [x] P4.3 and P5 operations call `GroupAuthorizationContext`/`GroupAuthorizationPort` directly and delegate the HTTP mapping to the shared helper; P4.5 reviews each MR against matrix D1 (the route inventory test enforces the minimum automatically).
- [x] Application-operation tests (FA-11): `FinanceRemovedMemberHttpE2E` shows no Group statement for reads and mutations; `LifecycleServiceTests` (P5.3b) shows that only archival calls the port and that denial or outage opens no segment.
- [x] Statement-budget regressions for one read and one mutation (FA-12): already on `main` (see the verification status).
- [x] HTTP E2E with real issuance: read without actor (FA-02, on `main`), removed member (FA-04, `FinanceRemovedMemberHttpE2E`); member on close (FA-05, P5.3a), demoted admin and authority outage on archive (FA-06, P5.3b).

**Suggested commit:** `P4.5-C: Verify Finance read and lifecycle authorization`

## Phase D - Frontend

**Scope:** D5; FA-07, FA-08.

- [x] Vitest for Finance requests: cold/warm/second route (3/1/2 requests, added to `finance-api.test.ts`), terminal denial clears data and disables actions, administrator-only actions hidden for members and `403` explained, `503 finance_authority_unavailable` and uncertain outcomes without automatic replay (already in `finance-pages.test.tsx`).
- [x] Fix only what the tests show missing; no new transport or token handling in feature code.

**Suggested commit:** `P4.5-D: Complete Finance authorization handling in the workspace`

## Phase E - Live and deployed acceptance

**Scope:** D6; FA-03, FA-09, FA-10.

- [x] HTTP E2E for the credential cases of FA-03 against one read and one expense mutation.
- [x] Extend `deploy/scripts/api-http-smoke.py` with the Finance flow (`finance_lifecycle`, delivered); run `./deploy/scripts/test-compose.sh` (passed 06.12. on Windows/Docker Desktop, after collecting exec results through container files). The script only runs against disposable Compose projects; on the eduDScloud host, the P2.6 deployment smoke and the manual checklist cover acceptance (Q4).
- [x] Manual acceptance (below) with a human: passed 07.12., see the [result](#manual-acceptance-result).
- [x] Documentation: [security design](../../../stack/security.md) and [distributed authorization](../../../architecture/distributed-authorization.md) list Finance as an implemented consumer with matrix D1.
- [x] Staged acceptance: Phase 4 acceptance with FA-05/FA-06 recorded as pending P5.3; final acceptance after P5.3. No document claims archive verification before then. P5.3a and P5.3b are merged; FA-05, FA-06 and FA-10 are recorded.
- [x] Independent review of the complete MR; backlog checkbox only after merge.

**Suggested commit:** `P4.5-E: Accept Finance authorization live and deployed`

### Manual acceptance checklist

Accounts: A (group admin), B (member), C (not in the group). Browser profiles separate per account.

1. A creates a group and invites B; both open the Finance workspace. In DevTools, the first Finance request shows `401`, attestation issuance `200` and the replay `200`; the next request goes straight through.
2. B creates an expense; A sees it and the balances.
3. C opens the Finance URL of the group: no Finance data, no group name or existence leak.
4. A removes B. B's mutation attempt fails once the actor-removal projection has caught up (`409 finance_actor_inactive`), even while the old attestation is still valid; such an entity-level outcome keeps the workspace data (FA-04, FA-08). Credential expiry is lazy (no polling or proactive eviction): B's open tab may keep already loaded data until its next protected request. After the attestation has expired (120 s plus the 15 s verification skew), B navigates within the open tab to another Finance view without reloading: the request with the expired attestation is challenged, fresh issuance is denied, and that terminal denial clears the inaccessible data.
5. (With P5.3) B, re-added as member, cannot close the group (`403` explained); A can close and reopen; archive works only when all balances are zero.
6. No token, cookie or attestation appears in the UI, URLs or console output.

### Manual acceptance result

Run on 07.12.2026 by Katja Batra on the local production-style Compose stack (`https://localhost:8443`, branch `task/p5.3b-archive` at `6868d329`, Windows/Docker Desktop). P4.5 changes no production code beyond that branch (only tests, the smoke script and documentation), so the result applies to this branch after merging P5.3b. A and B in separate Firefox windows, C in Edge.

| Step | Observation | Result |
| --- | --- | --- |
| 1 | First Finance request `401`, attestation issuance `200`, replay `200`; later requests of the same route went straight through, a new route of the group started with one `401` and its replay `200` (the exact counts are FA-07). | Passed |
| 2 | B created a 10.00 € expense split equally; A saw it, balances A −5.00 €, B +5.00 €, revision 1. | Passed |
| 3 | C opened A's balances URL: page "Group not found", the console showed only the Group lookup `404`; no name, amount or existence leak. | Passed |
| 4 | B prepared an expense, A removed B, B's save failed and nothing was committed (revision stayed 1); B's pages then showed "Group not found". A still saw B as "Left" with +5.00 €. This run predates the lazy-expiry wording of step 4: B reloaded instead of navigating within the open tab after expiry. That path is covered by `FinanceRemovedMemberHttpE2E` (`401 invalid_attestation` after expiry) and FA-08 (terminal denial clears protected data). | Passed |
| 5 | B rejoined and saw the balances again; B was offered no lifecycle action (the member `403` on close itself is covered by FA-05 and the FA-09 smoke run). A's archive attempt with open balances was refused with `409` ("cannot be archived while balances remain unsettled"); close made the group read-only for both, reopen restored it; after balancing to zero, A archived (revision 5, read-only for both). A second group confirmed the Settlement path: A recorded a 5.00 € Settlement to B, both balances 0.00 €, total expenses unchanged. | Passed |
| 6 | URLs carry only group and entity IDs and `maxRevision`; the console lists only the `401` challenge URLs; Session Storage is empty; the only credential storage is the `__Host-sharewise-refresh` cookie, which the backend sets `HttpOnly`, `Secure`, `SameSite=Strict`. | Passed |

### Deployed host check

On 08.12.2026 Dennis Block checked release `0.1.896` (built from `main` after P4.5 and P5.3b were merged) on the eduDScloud host (`https://sharewise.internal`) in the browser: test02 created a group expense of 450.00 € shared with test01 (test01 group administrator, test02 member); test01's Balances showed financial revision 1, total expenses 450.00 €, test01 −225.00 € and test02 +225.00 €. A successful expense mutation and balance read in the browser imply attestation issuance with the host's configured Group keys, the Finance challenge and replay and the projection of both actors on the deployed configuration; network traffic was not inspected. Removal, lifecycle, foreign-attestation and Settlement paths were not repeated on the host; they were accepted on the production-style Compose stack above.

Observation without failure: the very first balances request of the session took about 11 s to receive its `401` (cold stack on Docker Desktop); its replay was cancelled when the tab changed and the page showed "Financial information unavailable". "Try again" and later loads succeeded; the behavior did not recur.

## Risks

| Risk | Mitigation |
| --- | --- |
| P4.3/P5 land close to the presentation | Route inventory test (Phase B) protects every new route automatically; Phase C reviews are small. |
| Deployment host not ready | Q4: accept on the local production-style Compose stack first. |
| Promoted member keeps a member attestation | Documented (D3); expiry within about two minutes, reload helps. |
| Competing refactors of the mutation workflow | P5.1b alone evolves `ExpenseMutationProtocol`; P4.5 only touches the HTTP mapping, in the order agreed for Q6. |
| P5.3 slips past the presentation | Staged acceptance; FA-05/FA-06 stay pending and are not claimed. |

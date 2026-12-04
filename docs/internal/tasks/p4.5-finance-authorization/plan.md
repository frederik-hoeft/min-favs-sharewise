# P4.5 - Downstream authorization integration: implementation plan

**Status:** Draft for review, together with the [P4.5 specification](specification.md). Checkboxes mark verified and human-approved work. **Workflow:** [AI development workflow](../../../development/ai-development-workflow.md).

## Baseline and prerequisites

- [x] P2.5 (attestations, `GroupAuthorizationContext`, `GroupAuthorizationPort`, frontend challenge protocol) is merged.
- [ ] Specification and plan reviewed in the draft MR; matrix D1 confirmed by the P4.2/P4.3 owner and the P5 owners.
- [ ] P4.2 merged into `main` (needed for Phase B).
- [ ] P4.3 routes available (needed to complete Phase C); P5.3 available for FA-05/FA-06.
- [ ] Validation per phase: `./mvnw clean verify`, frontend `npm test`, green GitLab pipeline.

Phases B to E follow the providers as they land; nothing in this task blocks P4.2, P4.3 or P5.

```mermaid
flowchart LR
    A["A: Spec, plan, agreement"] --> B["B: FinanceAdmission + route inventory"]
    B --> C["C: Adoption by P4.3 / P5 routes"]
    B --> D["D: Frontend gaps"]
    C --> E["E: Live + deployed acceptance"]
    D --> E
```

## Phase A - Specification and agreement (now)

- [ ] Draft MR with specification and plan; post the matrix D1 in Discord for the P4.2/P4.3 owner and the P5 owners.
- [ ] Record the answers to Q1, Q2 and Q4 in the specification.

**Suggested commit:** `P4.5: Specify and plan Finance authorization integration`

## Phase B - Shared admission and route inventory (after the P4.2 merge)

**Scope:** D2, D3, D4; FA-01.

- [ ] `finance.internal.authorization.FinanceAdmission` (operation-scoped): `member`, `administrator`, `currentAdministrator` with typed results; Unit tests with a fake `GroupAuthorizationContext`/`GroupAuthorizationPort`, including `currentAdministrator` inside an active segment (rejected).
- [ ] One HTTP helper for the Finance challenge and the denials (`group-membership`, `path_affine`; administrator `403` per Q1; `503 finance_authority_unavailable`).
- [ ] Move P4.2's membership check onto the component; the existing P4.2 controller and HTTP E2E tests must pass unchanged (wire behavior identical).
- [ ] `FinanceRouteAuthorizationE2E`: enumerate all handler mappings below `/api/finance/` and assert the challenge without attestation and no effect. Delivered first, independently of the refactoring (it only adds a test).

**Suggested commit:** `P4.5-B: Share Finance admission and guard every Finance route`

## Phase C - Adoption by the other Finance routes

**Scope:** D1 for reads, Settlements, balances and lifecycle; FA-02, FA-04 to FA-06.

- [ ] P4.3 and P5 owners use `FinanceAdmission`; P4.5 reviews each MR against matrix D1 (the route inventory test enforces the minimum automatically).
- [ ] HTTP E2E with real issuance: read without actor (FA-02), removed member (FA-04); with P5.3: member on close (FA-05), demoted admin and authority outage on archive (FA-06).

**Suggested commit:** `P4.5-C: Verify Finance read and lifecycle authorization`

## Phase D - Frontend

**Scope:** D5; FA-07, FA-08.

- [ ] Vitest for Finance requests: cold/warm/second route (3/1/2 requests), terminal denial clears data and disables actions, administrator-only actions hidden for members and `403` explained, `503 finance_authority_unavailable` and uncertain outcomes without automatic replay.
- [ ] Fix only what the tests show missing; no new transport or token handling in feature code.

**Suggested commit:** `P4.5-D: Complete Finance authorization handling in the workspace`

## Phase E - Live and deployed acceptance

**Scope:** D6; FA-03, FA-09, FA-10.

- [ ] HTTP E2E for the credential cases of FA-03 against one read and one expense mutation.
- [ ] Extend `deploy/scripts/api-http-smoke.py` with the Finance flow; run `./deploy/scripts/test-compose.sh` (and on the eduDScloud host once P2.6c/d runs, Q4).
- [ ] Manual acceptance (below) with a human, together with P4.4c if possible.
- [ ] Documentation: [security design](../../../stack/security.md) and [distributed authorization](../../../architecture/distributed-authorization.md) list Finance as an implemented consumer with matrix D1.
- [ ] Independent review of the complete MR; backlog checkbox only after merge.

**Suggested commit:** `P4.5-E: Accept Finance authorization live and deployed`

### Manual acceptance checklist

Accounts: A (group admin), B (member), C (not in the group). Browser profiles separate per account.

1. A creates a group and invites B; both open the Finance workspace. In DevTools, the first Finance request shows `401`, attestation issuance `200` and the replay `200`; the next request goes straight through.
2. B creates an expense; A sees it and the balances.
3. C opens the Finance URL of the group: no Finance data, no group name or existence leak.
4. A removes B. Within about two minutes B's open tab loses access; B's mutation attempt fails even while the old attestation is still valid.
5. (With P5.3) B, re-added as member, cannot close the group (`403` explained); A can close and reopen; archive works only when all balances are zero.
6. No token, cookie or attestation appears in the UI, URLs or console output.

## Risks

| Risk | Mitigation |
| --- | --- |
| P4.3/P5 land close to the presentation | Route inventory test (Phase B) protects every new route automatically; Phase C reviews are small. |
| Deployment host not ready | Q4: accept on the local production-style Compose stack first. |
| Promoted member keeps a member attestation | Documented (D3); expiry within about two minutes, reload helps. |

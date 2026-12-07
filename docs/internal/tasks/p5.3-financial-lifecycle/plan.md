# P5.3 - Financial lifecycle: implementation plan

**Status:** Draft for review, together with the [P5.3 specification](specification.md). Checkboxes mark verified and human-approved work. **Workflow:** [AI development workflow](../../../development/ai-development-workflow.md).

## Baseline and prerequisites

- [x] P3.4 root store, P4.1b ledger, P4.3a/P5.1c journal reads and P5.1b monetary lifecycle checks are merged.
- [ ] Specification reviewed in the draft MR; coordination items confirmed by P5.1b/P5.4b (Frederik).
- [x] P5.2 in-segment balance capability agreed (`BalanceReader`, merged with P4.3b/P5.2; needed for P5.3b only).
- [ ] Validation per phase: `./mvnw clean verify` in the dev container, green GitLab pipeline.

```mermaid
flowchart LR
    A["A: Spec + plan"] --> B["B: Store + journal subject"]
    B --> C["C: Lifecycle operation + REST"]
    C --> D["D: Acceptance + docs (P5.3a)"]
    D --> E["E: Archive (P5.3b, after P5.2)"]
```

## Phase A - Specification

- [ ] Draft MR with specification and plan; announce in Discord.

## Phase B - Root store transition and lifecycle journal subject

**Scope:** D4, D5; LC-09.

- [ ] `FinancialGroupStore.transition` and its jOOQ implementation (conditional update with `RETURNING`).
- [ ] `LifecycleChange` permitted by `FinancialChange`; ledger adapter writes the `group/update` row and checks the stored state.
- [ ] Integration tests for both store contracts.

## Phase C - Lifecycle operation and REST

**Scope:** D1–D3, D6; LC-01, LC-03, LC-04.

- [ ] `finance.internal.lifecycle`: `LifecyclePolicy`, `LifecycleCommand`, `LifecycleFailure`, `LifecycleService`.
- [ ] `LifecycleController` (`POST …/transitions`), field validation after admission, `LifecycleProblems`; `FinanceProblems` maps `InsufficientPermissions` to `403 finance_administrator_required` and owns the shared readiness, actor and archived mappings.
- [ ] Phase 5 foundation error table: `finance_administrator_required | 403`.
- [ ] Unit tests (policy), controller tests with recording stores.

## Phase D - P5.3a acceptance and documentation

**Scope:** LC-02, LC-05 to LC-08, LC-10 to LC-12.

- [ ] E2E: commit, rollback, concurrency, lifecycle effect on Expense/Settlement writes, journal and snapshots; HTTP E2E with real issuance.
- [ ] Route inventory lists the new route (on the P4.5 branch or after its merge).
- [ ] Persistence documentation; independent review; manual check with the P5.4b UI; backlog only after merge.

## Phase E - P5.3b archive

**Scope:** D7; after P5.2.

- [ ] `LifecyclePolicy` allows archival from open and closed; `LifecycleFailure` gains `AdministratorRevoked`, `AuthorityUnavailable`, `GroupUnsettled`.
- [ ] `verifyCurrent` after input validation and before the segment, with caller/group/role checks; balance guard under the lock at the locked head with coordinate check.
- [ ] `FinanceProblems.authorityUnavailable` (`503`), `LifecycleProblems` mappings and `LifecycleProblemsTests`.
- [ ] Unit tests LC-14 to LC-18; HTTP E2E LC-14 to LC-16, LC-19, LC-20.
- [ ] Persistence, security and status documentation; independent review; manual check with the P5.4b UI.

## Risks

| Risk | Mitigation |
| --- | --- |
| Parallel edits to `FinancialChange` and the ledger adapter (P5.1b follow-ups) | Small, additive change; coordinate merge order with Frederik. |
| Fresh Group check adds a Group segment to every archival | Only archival pays it; close and reopen stay attestation-only (D1). |
| Frontend contract drift | D6 checked against the implemented P5.4b client and fixture; the fixture's admin code is aligned; LC-11 checks it manually. |

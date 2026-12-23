# P9.3c - Finance projection HTTP ingress

**Status:** Proposed for human review (H0). Not approved for implementation. **Scope:** [P9.3c](../backlog.md#p93---broker-backed-integration). **Plan:** [Implementation plan](plan.md).

Finance keeps its group roots and retained actors in step with Group Management by applying Group creation and membership facts. Today the modulith delivers those facts in-process through Spring Modulith listeners. The [Phase 9 foundation](../../integration/phase-9-foundation.md#finance-partitioning-and-unified-ingress) replaces that path with RabbitMQ and the stateless Finance Messaging Gateway (P9.6b), which translates each fact into a private HTTP request to Finance. Finance itself never consumes AMQP, so its shards stay unaware of the broker and the broker stays unaware of shards.

P9.3c owns the Finance side of that boundary. It exposes private, group-scoped, typed projection routes that only the Messaging Gateway's Service Principal may call, correlates each response to the submitted fact, and reports a committed or idempotent outcome only after Finance's own transaction has physically committed or established a no-op. It simplifies the membership contract so that every non-newer revision is a successful no-op, which retires the modulith-only contradiction recovery script. It classifies every Finance route by admission policy, excludes the private routes from public ingress, and retires the in-process Finance listeners once the broker path is verified.

## Starting point

| Area | Current implementation |
| --- | --- |
| Application operations | `FinanceProjectionService.activate` and `applyMembershipChange` in `finance.internal.projection`. Each owns one transaction segment, takes the group root lock first, provisions an absent root and is idempotent with respect to committed state. |
| Membership policy | `MembershipTransitionPolicy` decides `Insert`, `Supersede`, `Duplicate`, `Stale` or `Contradiction`. A contradiction (same revision, other state) throws `ConflictingMembershipFactException`, rolls back and leaves the publication outstanding until a newer fact arrives or an operator runs the recovery script. |
| Ingress | `GroupEventListener` in `finance.internal.events`, three `@Async @TransactionalEventListener`s with persisted listener IDs `finance.group-activation.v1`, `finance.membership-added.v1` and `finance.membership-removed.v1`. Finance depends on `groups::events` for the record types. |
| Recovery | The operator script `hosts/modulith/src/main/resources/db/recovery/resolve_membership_contradiction.sql`, its runbook section "Resolve a contradicting membership fact" in the development guide, its contract in the [messaging architecture](../../../architecture/messaging.md#group-to-finance-membership-projection) and `MembershipContradictionRecoveryE2E`. |
| HTTP admission | `@ApiAccess` route metadata, evaluated by the modulith's `ApiRouteAuthorizationManager` against the actual MVC route table. All Finance routes are `AUTHENTICATED_IAM`; operations then require Group membership evidence before reading Finance state. |
| Route inventory | `FinanceRouteAuthorizationE2E` derives every Finance route from the handler mappings, requires an exact match with a reviewed list and proves that each challenges a non-attested caller before any Finance statement. |
| Public edge | Compose: the frontend Nginx forwards `location ^~ /api/` to the backend. k3d: Traefik routes `PathPrefix(/api)` to the backend. Neither distinguishes private Finance paths. |

## Dependencies

| Dependency | Status at H0 | Needed for |
| --- | --- | --- |
| P9.2b1 Service Principal admission: Service JWT profile, `ApiAccess.Mode.SERVICE` with `principals`, `ServicePrincipalContext`, caller-mode evaluation in the route manager and certificate test fixtures | Approved, implemented on `task/p9.2b1+4-cluster-local-pkix-jwts`, not merged | Phases B and C. Phase A does not depend on it. |
| P9.3a broker topology and Group fact externalization | Not started | Phase D (broker path verification and listener retirement) |
| P9.6b Finance Messaging Gateway | Proposed on `task/p9.6-finance-gateways`, not approved | Phase D. P9.3c answers its OQ-3 and OQ-4 in D3. |
| P9.2b4 deployment of the gateway's Service Credential signing identity | Patterns provided by P9.2b1/b4 | Deployed verification in Phase D |

Fixture-backed development does not substitute for real provider evidence; each phase states which providers its gate requires.

## Architectural solution

```mermaid
sequenceDiagram
    participant M as Finance Messaging Gateway
    participant A as Route admission
    participant C as Projection controller
    participant S as FinanceProjectionService
    participant D as Finance PostgreSQL
    M->>A: POST .../groups/{groupId}/internal/events/member-added + Service JWT
    A->>A: Service-only, principal finance-messaging-gateway
    A->>C: Admitted request
    C->>C: Strict decode, path/body correlation
    C->>S: ApplyMembershipChange (one operation)
    S->>D: Root lock, per-actor revision guard, commit or abstain
    S-->>C: INSERTED / SUPERSEDED / UNCHANGED
    C-->>M: 200 {eventId, groupId, outcome: COMMITTED | NO_OP}
```

### D1 - Simplified membership projection contract

For each `(groupId, userId)`, Finance inserts an unknown actor, supersedes a retained actor only with a strictly newer membership revision, and otherwise abstains successfully. The decision table becomes:

| Retained actor | Received fact | Effect | Outcome | Segment |
| --- | --- | --- | --- | --- |
| absent | any revision and state | insert with the received state and revision | `INSERTED` | commit |
| present | greater revision | supersede state and revision | `SUPERSEDED` | commit |
| present | equal or lower revision, any state | none | `UNCHANGED` | abstain |

`Duplicate`, `Stale` and `Contradiction` collapse into one `Unchanged` transition, and `MembershipOutcome` becomes `INSERTED`, `SUPERSEDED` and `UNCHANGED`, mirroring `ActivationOutcome`. No consumer distinguishes a duplicate from a stale fact; both mean committed state already reflects the fact. `ConflictingMembershipFactException` is removed.

When the retained actor has the received revision but a different state, the operation logs one `WARN` diagnostic naming group, user, revision, retained state and received state, then abstains like any other unchanged fact. The retained revision and state are never overwritten by an equal or older fact, the caller sees an ordinary success, and nothing is retried. The diagnostic identifies a Group producer defect, because Group Management owns the one-state-per-revision invariant (D7).

*Alternative considered:* keep `DUPLICATE` and `STALE` as distinct successes and add a third for the mismatch. That retains a distinction nobody consumes and leaves a mismatch-specific outcome that callers could be tempted to handle. The log is the only intended consumer of the mismatch.

### D2 - Retire the contradiction recovery procedure

With D1, a contradicting pair no longer leaves an outstanding publication, so the operator script has nothing to resolve. P9.3c deletes `db/recovery/resolve_membership_contradiction.sql` (and the then-empty `db/recovery` directory), `MembershipContradictionRecoveryE2E`, the development runbook section and the contradiction resolution paragraphs of the messaging architecture. No distributed replacement, special recovery API or manual repair protocol is introduced. A logged mismatch is a producer defect to fix in Group Management; Finance keeps the first applied state at that revision until a newer fact supersedes it. P9.2a must not carry the procedure into service-owned baselines.

### D3 - Private typed projection routes

Finance exposes three routes under the private prefix `/api/finance/v1/groups/{groupId}/internal/events/`. Each route accepts exactly one V1 Group fact; a future incompatible fact version gets a new route, so the route identifies both the logical type and its version. This confirms the paths proposed by P9.6b (its OQ-3).

| Route | Logical type | Request body (all fields required) | Operation |
| --- | --- | --- | --- |
| `POST .../internal/events/group-created` | `groups.group-created.v1` | `eventId`, `groupId`, `occurredAt` | `activate` |
| `POST .../internal/events/member-added` | `groups.member-added.v1` | `eventId`, `groupId`, `userId`, `membershipRevision`, `occurredAt` | `applyMembershipChange` with `ACTIVE` |
| `POST .../internal/events/member-removed` | `groups.member-removed.v1` | as `member-added` | `applyMembershipChange` with `REMOVED` |

The request is a Finance-owned JSON contract that mirrors the fact's semantic fields; Finance does not deserialize Group's Java records. Decoding is strict and happens after admission:

- `Content-Type: application/json`; a JSON object with exactly the listed fields. Unknown, duplicate or missing fields are rejected, and no scalar coercion occurs.
- `groupId` in the path and in the body, `eventId` and `userId` are canonical lowercase hyphenated UUIDs (the existing `CanonicalUuid` rule). The body's `groupId` must equal the path's; a mismatch is rejected.
- `membershipRevision` is a JSON integer in `[1, 2^63-1]`, decoded losslessly. Strings, fractions, exponent notation and out-of-range values are rejected.
- `occurredAt` is an RFC 3339 instant. It is diagnostic only and never influences ordering or outcome.

Each request dispatches exactly one projection operation through the request's ingress dispatcher. The controller owns no transaction, so the response is written only after `Transactions` has physically committed or abstained. Success is always `200 OK` with `Cache-Control: no-store`:

```json
{
  "eventId": "01900000-0000-7000-8000-000000000001",
  "groupId": "01900000-0000-7000-8000-000000000002",
  "outcome": "COMMITTED"
}
```

`eventId` and `groupId` echo the submitted fact for correlation. `outcome` is `COMMITTED` for `ACTIVATED`, `INSERTED` and `SUPERSEDED`, and `NO_OP` for `UNCHANGED`. Finance does not persist event IDs; idempotency comes from the root lifecycle guard and the per-actor revision guard, so a redelivered fact after a lost response returns `NO_OP`.

Finance answers a fact with the following statuses; the third column is the Messaging Gateway's resulting decision under the proposed P9.6b classification.

| Condition | Response | Gateway decision |
| --- | --- | --- |
| Fact applied or already reflected | `200` with `COMMITTED` or `NO_OP` | acknowledge |
| Malformed JSON, invalid or missing field, noncanonical identifier, invalid revision, path/body group mismatch | `400 validation_failed` problem; no Finance statement | dead letter |
| Missing, invalid or expired credential | `401` problem from shared admission | retry, operator-visible |
| Admitted caller whose mode or principal the route does not permit | `401`/`403` problem from shared admission (exact status per the merged P9.2b1 contract) | retry, operator-visible |
| Persistence, lock or commit failure, including an uncertain commit | `5xx` problem; no claim about whether anything committed | retry |

A valid fact never yields `404`, `409` or `422`: an unknown group root is provisioned, membership facts apply in every lifecycle state and activation leaves a non-provisioning root unchanged. This confirms P9.6b's OQ-4. A `404` therefore only arises from an unmapped path, which is a deployment or gateway defect.

### D4 - Service-only admission and exhaustive route policy

The projection controller declares service-only admission for the logical principal `finance-messaging-gateway`, using the P9.2b1 `@ApiAccess` extension (`value = SERVICE`, `principals = "finance-messaging-gateway"`, no `also` modes). The route manager admits only a Service JWT for the Finance API audience whose certified logical principal is the Messaging Gateway. Direct users (with or without Group attestations), delegated users, anonymous callers and other Service Principals, including Finance's own deployments, are rejected before the controller runs.

The projection operations do not inspect `ServicePrincipalContext`. Route policy is the single admission mechanism (P9.2b1 D3), the operations have no principal-dependent behavior, and they remain reachable only from Finance's own ingress adapters inside the module. Business operations behind user routes keep their membership checks unchanged.

`FinanceRouteAuthorizationE2E` becomes a policy inventory. It derives every Finance route from the running application's handler mappings and requires an exact match with a reviewed map from route to admission policy:

| Policy | Routes | Declared admission | Admitted callers |
| --- | --- | --- | --- |
| `GROUP_MEMBER` | Every existing Finance route | `AUTHENTICATED_IAM` (direct user only) | Direct IAM user; the operation then requires Group membership evidence |
| `PROJECTION` | The three D3 routes | `SERVICE`, principal `finance-messaging-gateway` | Messaging Gateway Service Principal only |

A route that is missing from the map, or whose declared `@ApiAccess` differs from its policy's declaration, fails the test. For each policy the test proves both directions of cross-policy rejection with real credentials and verifies that no statement touches the `finance` schema and committed Finance state is unchanged. A positive control proves the statement log observes admitted requests.

### D5 - Private exposure at the public edge

Application admission is the authoritative control, but the private routes must not be publicly reachable either. Both public edges reject any request whose path lies under `/api/finance/v1/groups/{groupId}/internal` before it reaches the backend, with a `404` that discloses nothing about the private routes: the frontend Nginx template (Compose) and the Traefik routes of the k3d workload tree, including the fixture ingress. The rule matches the edge's normalized path, so encoded or duplicated separators cannot slip past it into a backend that normalizes differently. In the broker-backed modulith, the Messaging Gateway reaches the backend through its cluster-internal Service, never through the public edge. After extraction, P9.6a's port-based route classification takes over the same responsibility in front of Finance.

### D6 - Transition from local listeners to the broker path

The HTTP adapter and `GroupEventListener` invoke the same application operations with the same commands, so both paths can run at the same time and any interleaving of the same fact converges on one write. The listener is retired only after the broker path is verified end to end with real providers: Group facts published by P9.3a to RabbitMQ, consumed by the P9.6b gateway and applied through these routes on the deployed modulith.

Retirement removes `GroupEventListener`, its tests and listener IDs, and Finance's `groups::events` module dependency. Outstanding registry rows for the three Finance listener IDs must be completed before the release that removes the listener, or explicitly covered by a reviewed coherent reset; rows for a listener that no longer exists would otherwise remain outstanding forever. How residual rows are accounted for depends on when P9.3a starts externalizing facts ([OQ-3](#open-questions-and-deferrals)). No pre-retirement message may reapply stale state after a reset, and no Finance AMQP consumer is introduced at any stage.

### D7 - Producer guarantees

D1 relies on Group Management assigning one membership state per revision. Group's transactional revision allocation and in-segment publication already provide it. P9.3c audits the existing producer evidence (`GroupMembershipE2E`, `GroupEventPublicationTests`, `GroupFinanceDeliveryE2E`) and adds the missing cases: concurrent membership changes of the same user and of different users commit distinct revisions, and each committed change leaves exactly one publication whose user, state and revision match the committed membership at that revision; rolled-back or failed-commit attempts leave neither a revision nor a publication.

## Invariants

- **INV-1 (Monotonic actor):** An actor's retained revision never decreases, and an equal or older fact never changes its state.
- **INV-2 (Acknowledgment after commit):** `COMMITTED` and `NO_OP` are returned only after the operation's segment has physically committed or abstained. Every exception yields a non-`2xx` response.
- **INV-3 (Correlation):** A success echoes the submitted fact's `eventId` and the group of both path and body. A path/body group mismatch is rejected before dispatch.
- **INV-4 (Idempotency):** Repeating a fact, concurrently or after a lost response, writes at most once; later attempts return `NO_OP`.
- **INV-5 (Admission before effect):** No Finance statement runs for a request that route admission rejects, on any Finance route.
- **INV-6 (Exhaustive classification):** Every Finance route has exactly one reviewed admission policy; an unclassified route fails the build's E2E suite.
- **INV-7 (Private exposure):** Public edges never forward the private prefix to the backend; application admission rejects it independently.
- **INV-8 (Single operation path):** Listener and HTTP ingress dispatch the same operations; no fact type has a second implementation of its effect.
- **INV-9 (No lost obligations):** Local listeners are retired only with drained or explicitly reset obligations.

## Acceptance criteria and test cases

Use Unit tests for the policy and decoding, PostgreSQL E2E for transaction, concurrency and HTTP-to-database guarantees, and real RabbitMQ, gateway and deployed ingress for the broker path.

| ID | Setup | Action | Expected outcome | Verification |
| --- | --- | --- | --- | --- |
| P93C-T01 | Retained actor at revision 5, `ACTIVE`. | Apply revisions 4 and 5 in both states, and 6 `REMOVED`. | 4 and 5 are `UNCHANGED` with the actor row untouched (`updated_at` unchanged); 5 `REMOVED` logs one mismatch diagnostic; 6 supersedes. | Unit (policy, service) + E2E |
| P93C-T02 | Same revision, two states, queued on one root lock. | Commit both concurrently. | The first committed state stays; the second returns `UNCHANGED` and logs the mismatch; nothing rolls back or is retried. | E2E |
| P93C-T03 | In-process listener path. | Publish a contradicting pair through the registry. | Both publications complete; no outstanding row; one mismatch diagnostic. | E2E |
| P93C-T04 | Repository after Phase A. | Search sources, resources and docs. | No contradiction script, exception, recovery E2E or runbook; no dangling references. | Review + `git grep` |
| P93C-T05 | Concurrent Group membership changes of one user and of several users. | Commit them, including a failing commit. | Distinct consecutive revisions; one publication per committed change matching its user, state and revision; nothing for the failed attempt. | E2E |
| P93C-T06 | Each route with a valid gateway Service JWT. | Deliver `group-created`, `member-added` and `member-removed` for a new group, then repeat each. | First delivery `200 COMMITTED`, repeat `200 NO_OP`, correlated `eventId`/`groupId`, `Cache-Control: no-store`; root and actors match the facts. | E2E (HTTP + PostgreSQL) |
| P93C-T07 | Fresh groups. | Deliver creation and membership facts in every order, including removal before addition and membership before activation. | Converged root and actors, including removed tombstones, identical for every order. | E2E (HTTP) |
| P93C-T08 | Valid credential. | Malformed JSON, unknown, missing or duplicate field, noncanonical UUIDs, revision `0`, `-1`, `"5"`, `5.0`, `1e3` and `2^63`, path/body group mismatch. | `400 validation_failed`; no Finance statement; committed state unchanged. `2^63-1` is accepted losslessly. | Unit (decoding) + E2E |
| P93C-T09 | Injected failure after the actor write, and an armed commit failure. | Deliver a membership fact. | `5xx`; nothing committed; redelivery returns `COMMITTED` exactly once. | E2E |
| P93C-T10 | Committed fact whose response is discarded by the client. | Redeliver the identical request. | `200 NO_OP`; one write in total. | E2E |
| P93C-T11 | Two concurrent identical requests, and one fact delivered through both the listener and HTTP. | Deliver. | One write; the other path reports a no-op. | E2E |
| P93C-T12 | Live route table. | Compare with the reviewed policy map. | Exact match; each route's declared `@ApiAccess` equals its policy; an added unclassified route fails. | E2E |
| P93C-T13 | `PROJECTION` routes. | Anonymous; direct member user with valid attestation; delegated gateway + member; Service JWT of another principal (e.g. a Finance deployment or Groups); gateway JWT with wrong audience, expired or untrusted. | Rejected by shared admission; no Finance statement; committed state unchanged. | E2E |
| P93C-T14 | `GROUP_MEMBER` routes. | Gateway Service JWT alone; delegated gateway + member user. | Rejected before dispatch; no Finance statement; committed state unchanged. Existing direct-user challenges unchanged. | E2E |
| P93C-T15 | Compose Nginx template and k3d Traefik routes. | Public requests to `.../{groupId}/internal`, `.../internal/events/member-added`, with encoded and duplicated separators and mixed case. | Edge `404`; backend not reached. Ordinary Finance routes still proxied. | Deployment contract tests + k3d smoke |
| P93C-T16 | k3d with RabbitMQ (P9.3a), Messaging Gateway (P9.6b) and the modulith. | Create a group, join, leave and rejoin through the public API; drop one gateway response after commit; deliver a duplicate. | Finance actors match Group through the broker path; the lost response redelivers as `NO_OP` and acknowledges; no Finance write uses the local listener once it is retired. | Deployed integration (human-run) |
| P93C-T17 | Release that removes the local listener. | Check the registry before rollout; deploy. | No outstanding Finance listener rows remain (or a reviewed coherent reset was applied); module tests pass without `groups::events`; journeys work. | Integration + deployed smoke |

Human acceptance after Phase C: the full Unit, Integration and E2E suites, CI and the k3d smoke. After Phase D: the broker-backed journey (P93C-T16, T17) on k3d.

## Open questions and deferrals

- **OQ-1 - Delivery split (resolved by the maintainer, 2026-12-23).** No split. P9.3c is implemented in one go on one branch and merged once, including listener retirement. Implementation starts only after the dependent tasks (P9.3a, P9.6b) have a task branch with a specification and plan, so that the contracts P9.3c relies on are agreed; the remaining open questions may stay open until then.
- **OQ-2 - Audience binding per route (owner: P9.2b1, with P9.2b2/b3).** The modulith serves several logical APIs. P9.3c configures it to accept Service JWTs for the Finance API audience only. Once it also admits Groups or IAM audiences for b2/b3, admission must bind the token's audience to the API that owns the route, so that a Groups-audience token cannot reach a Finance route. Confirm whether the merged P9.2b1 mechanism already binds audience per route or whether P9.3c adds it.
- **OQ-3 - Residual local publications at retirement (owner: maintainer with P9.3a).** If P9.3a externalizes every Group fact committed after a known point while the local listener still runs, residual local Finance rows older than that point complete normally and later ones are duplicates of broker deliveries. Decide between draining to zero before the retiring release (preferred), a reviewed migration that deletes rows of the retired listener IDs after verified externalization, or a coherent demo reset.
- **OQ-4 - Compose after retirement (owner: maintainer with P9.3a/P9.6b).** P9.2b1 freezes the live university Compose instance on its existing release until K3s replaces it. Confirm that retiring the local listener does not require RabbitMQ and the Messaging Gateway in the Compose definition, or that Compose receives them as part of P9.3a/P9.6b.

**Deferrals:** Projection metrics and alerting on logged mismatches belong to P9.4c. NetworkPolicies restricting the backend's internal Service belong to P9.4a. Persistence-level event-ID deduplication (an inbox) is unnecessary because both operations are idempotent with respect to committed state.

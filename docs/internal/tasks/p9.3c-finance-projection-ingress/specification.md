# P9.3c - Finance projection HTTP ingress

**Status:** Proposed for human review (H0), revised 2026-12-26 against `main` at `bdca77a6` and the P9.2b2/b3, P9.6a/b and P9.1c production branches. Not approved for implementation. **Scope:** [P9.3c](../backlog.md#p93---broker-backed-integration). **Plan:** [Implementation plan](plan.md).

Finance keeps its group roots and retained actors in step with Group Management by applying Group creation and membership facts. Today the modulith delivers those facts in-process through Spring Modulith listeners. The [Phase 9 foundation](../../integration/phase-9-foundation.md#finance-partitioning-and-unified-ingress) replaces that path with RabbitMQ and the stateless Finance Messaging Gateway (P9.6b), which translates each fact into a private HTTP request to Finance. Finance itself never consumes AMQP, so its shards stay unaware of the broker and the broker stays unaware of shards.

P9.3c owns the Finance side of that boundary. It exposes private, group-scoped, typed projection routes that only the Messaging Gateway's Service Principal may call, correlates each response to the submitted fact, and reports a committed or idempotent outcome only after Finance's own transaction has physically committed or established a no-op. It simplifies the membership contract so that every non-newer revision is a successful no-op, which retires the modulith-only contradiction recovery script. It classifies every Finance route by admission policy, excludes the private routes from public ingress, and retires the in-process Finance listeners once the broker path is verified.

## Starting point

| Area | Current implementation |
| --- | --- |
| Application operations | `FinanceProjectionService.activate` and `applyMembershipChange` in `finance.internal.projection`. Each owns one transaction segment, takes the group root lock first, provisions an absent root and is idempotent with respect to committed state. |
| Membership policy | `MembershipTransitionPolicy` decides `Insert`, `Supersede`, `Duplicate`, `Stale` or `Contradiction`. A contradiction (same revision, other state) throws `ConflictingMembershipFactException`, rolls back and leaves the publication outstanding until a newer fact arrives or an operator runs the recovery script. |
| Ingress | `GroupEventListener` in `finance.internal.events`, three `@Async @TransactionalEventListener`s with persisted listener IDs `finance.group-activation.v1`, `finance.membership-added.v1` and `finance.membership-removed.v1`. Finance depends on `groups::events` for the record types. |
| Recovery | The operator script `hosts/modulith/src/main/resources/db/recovery/resolve_membership_contradiction.sql`, its runbook section "Resolve a contradicting membership fact" in the development guide, its contract in the [messaging architecture](../../../architecture/messaging.md#group-to-finance-membership-projection) and `MembershipContradictionRecoveryE2E`. |
| HTTP admission | `@ApiAccess` route metadata, evaluated by the modulith's `ApiRouteAuthorizationManager` against the actual MVC route table. All Finance routes are `AUTHENTICATED_IAM`; operations then require Group membership evidence before reading Finance state. The merged P9.2b1 mechanism also supports `SERVICE` and `DELEGATED` with `principals`; `SERVICE` admission checks the verified logical principal only. Inbound Service JWT verification (`sharewise.service.inbound.*`) accepts one configured host audience and is disabled in every deployment. Rejection by admission is `401` for a missing, invalid or expired credential and `403` for a verified caller whose mode or principal the route does not permit. |
| Route inventory | `FinanceRouteAuthorizationE2E` derives every Finance route from the handler mappings, requires an exact match with a reviewed list and proves that each challenges a non-attested caller before any Finance statement. |
| Public edge | Compose: the frontend Nginx forwards `location ^~ /api/` to the backend. k3d: Traefik routes `PathPrefix(/api)` to the backend. Neither distinguishes private Finance paths. P9.1c production (in review) retires the Compose deployment and moves the cluster manifests to the infrastructure repository; see D5. |
| Service signing identities | P9.2b4 provisions Credential Signing certificates for the `finance` and `groups` Service Principals only. No Finance API audience is defined yet; the existing service audiences are `urn:sharewise:api:groups` and, on the P9.2b2/b3 branch, `urn:sharewise:api:iam`. |

## Dependencies

Status as of 2026-12-26, after merging `main` at `bdca77a6`.

| Dependency | Status | Needed for |
| --- | --- | --- |
| P9.2b1 Service Principal admission: Service JWT profile, `ApiAccess.Mode.SERVICE` with `principals`, `ServicePrincipalContext`, caller-mode evaluation in the route manager and certificate test fixtures (`TestServiceTokens.messagingGateway()`) | Merged into `main` (`9016e586`) | Phases B and C. Phase A does not depend on it. |
| P9.2b2/b3 capability audience: `@ApiAccess.audience`, matched exactly against the verified Service JWT profile, currently enforced for `DELEGATED` only | H1 follow-up on `task/p9.2b2+b3-remote-authority` (PR #69), not merged | Phase B (D4 audience binding) |
| P9.3a broker topology and Group fact externalization | [Specification](../p9.3ab-broker-publication-and-groups-consumer/specification.md) proposed on `main`, not approved; plan pending | Phase D (broker path verification and listener retirement). Its D6 proposes the shared listener retirement rule used in D6. |
| P9.6b Finance Messaging Gateway | Approved at H0 (2026-12-25) on `task/p9.6-finance-gateways`; Phases A–C implemented and accepted at its H1; Phase D (AMQP, P9.3c and signer integration) open | Phase D. Its D4 and D5 adopt the D3 routes, response and status contract (its OQ-3 and OQ-4). |
| P9.1c production: Compose retirement and infrastructure repository | H5 review on `task/p9.1c-prod-k3s` (PR #68), not merged | Phase C (D5 edge rules in the infrastructure repository) and OQ-4 |
| Messaging Gateway signing identity and modulith inbound Service JWT configuration in the deployment | Not provisioned; owner open ([OQ-5](#open-questions-and-deferrals)) | Deployed verification in Phase D |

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

Finance exposes three routes under the private prefix `/api/finance/v1/groups/{groupId}/internal/events/`. Each route accepts exactly one V1 Group fact; a future incompatible fact version gets a new route, so the route identifies both the logical type and its version. P9.6a and P9.6b use the same prefix and sub-paths (P9.6a OQ-4, P9.6b OQ-3).

| Route | Logical type | Request body (all fields required) | Operation |
| --- | --- | --- | --- |
| `POST .../internal/events/group-created` | `groups.group-created.v1` | `eventId`, `groupId`, `occurredAt` | `activate` |
| `POST .../internal/events/member-added` | `groups.member-added.v1` | `eventId`, `groupId`, `userId`, `membershipRevision`, `occurredAt` | `applyMembershipChange` with `ACTIVE` |
| `POST .../internal/events/member-removed` | `groups.member-removed.v1` | as `member-added` | `applyMembershipChange` with `REMOVED` |

The request is a Finance-owned JSON contract that mirrors the fact's semantic fields; Finance does not deserialize Group's Java records. Decoding is strict and happens after admission:

- `Content-Type: application/json`; a JSON object with exactly the listed fields. Unknown, duplicate or missing fields are rejected, and no scalar coercion occurs.
- `groupId` in the path and in the body, `eventId` and `userId` are canonical lowercase hyphenated UUIDs (the existing `CanonicalUuid` rule). The body's `groupId` must equal the path's; a mismatch is rejected. Finance does not require UUIDv7 group IDs: the gateways enforce that rule for the traffic they carry (P9.6b OQ-6), while Finance validates group IDs as its public routes do.
- `membershipRevision` is a JSON integer in `[1, 2^63-1]`, decoded losslessly. Strings, fractions, exponent notation and out-of-range values are rejected.
- `occurredAt` is an ISO-8601 UTC instant with the `Z` designator, as in the P9.3a wire contract. It is diagnostic only and never influences ordering or outcome.
- Every decoding failure, including malformed JSON, yields the `validation_failed` problem rather than the framework's generic `malformed_request`. P9.6b dead-letters only `400 validation_failed` and retries every other `400`, so any other code would make an undeliverable request retry forever.

Each request dispatches exactly one projection operation through the request's ingress dispatcher. The controller owns no transaction, so the response is written only after `Transactions` has physically committed or abstained. Success is always `200 OK` with `Cache-Control: no-store`:

```json
{
  "eventId": "01900000-0000-7000-8000-000000000001",
  "groupId": "01900000-0000-7000-8000-000000000002",
  "outcome": "COMMITTED"
}
```

`eventId` and `groupId` echo the submitted fact for correlation. `outcome` is `COMMITTED` for `ACTIVATED`, `INSERTED` and `SUPERSEDED`, and `NO_OP` for `UNCHANGED`. Finance does not persist event IDs; idempotency comes from the root lifecycle guard and the per-actor revision guard, so a redelivered fact after a lost response returns `NO_OP`.

Finance answers a fact with the following statuses; the third column is the Messaging Gateway's resulting decision under P9.6b's approved D5 classification.

| Condition | Response | Gateway decision |
| --- | --- | --- |
| Fact applied or already reflected | `200` with `COMMITTED` or `NO_OP` | acknowledge |
| Malformed JSON, invalid or missing field, noncanonical identifier, invalid revision, path/body group mismatch | `400 validation_failed` problem; no Finance statement | dead letter |
| Missing, invalid or expired credential | `401` problem from shared admission | retry, operator-visible |
| Verified caller whose mode, principal or audience the route does not permit | `403` problem from shared admission | retry, operator-visible |
| Persistence, lock or commit failure, including an uncertain commit | `5xx` problem; no claim about whether anything committed | retry |

A valid fact never yields `404`, `409` or `422`: an unknown group root is provisioned, membership facts apply in every lifecycle state and activation leaves a non-provisioning root unchanged. P9.6b therefore treats `404` as a recoverable misconfiguration (its OQ-4). A `404` only arises from an unmapped path, which is a deployment or gateway defect. Framework rejections before decoding, such as `405` or `415`, are gateway defects as well and are retried.

### D4 - Service-only admission and exhaustive route policy

The projection controller declares service-only admission for the logical principal `finance-messaging-gateway` and the Finance API audience `urn:sharewise:api:finance`: `@ApiAccess(value = SERVICE, principals = "finance-messaging-gateway", audience = "urn:sharewise:api:finance")`, no `also` modes. P9.3c defines this audience, following the existing `urn:sharewise:api:<api>` names; the Messaging Gateway requests it for every projection call (P9.6b OQ-5). The route manager admits only a Service JWT whose certified logical principal is the Messaging Gateway and whose verified profile audience is exactly the Finance API audience. Direct users (with or without Group attestations), delegated users, anonymous callers and other Service Principals, including Finance's own deployments, are rejected before the controller runs.

Audience binding is part of route admission, not of host configuration. The merged P9.2b1 verifier accepts one host audience, but P9.2b2/b3 lets a co-hosted modulith verify Service JWTs for several logical APIs and binds `DELEGATED` routes to their capability audience through `@ApiAccess.audience`. It leaves `SERVICE` routes unbound because none existed in production. The projection routes are the first, so P9.3c extends the same exact-match rule to `SERVICE`: a `SERVICE` route requires a non-blank `audience`, and a Messaging Gateway token addressed to the Groups or IAM API is rejected with `403`, even on a host that verifies those audiences.

The projection operations do not inspect `ServicePrincipalContext`. Route policy is the single admission mechanism (P9.2b1 D3), the operations have no principal-dependent behavior, and they remain reachable only from Finance's own ingress adapters inside the module. Business operations behind user routes keep their membership checks unchanged.

`FinanceRouteAuthorizationE2E` becomes a policy inventory. It derives every Finance route from the running application's handler mappings and requires an exact match with a reviewed map from route to admission policy:

| Policy | Routes | Declared admission | Admitted callers |
| --- | --- | --- | --- |
| `GROUP_MEMBER` | Every existing Finance route | `AUTHENTICATED_IAM` (direct user only) | Direct IAM user; the operation then requires Group membership evidence |
| `PROJECTION` | The three D3 routes | `SERVICE`, principal `finance-messaging-gateway`, audience `urn:sharewise:api:finance` | Messaging Gateway Service Principal only |

A route that is missing from the map, or whose declared `@ApiAccess` differs from its policy's declaration, fails the test. For each policy the test proves both directions of cross-policy rejection with real credentials and verifies that no statement touches the `finance` schema and committed Finance state is unchanged. A positive control proves the statement log observes admitted requests.

### D5 - Private exposure at the public edge

Application admission is the authoritative control, but the private routes must not be publicly reachable either. Every public edge rejects any request whose path lies under `/api/finance/v1/groups/{groupId}/internal` before it reaches the backend, with a `404` that discloses nothing about the private routes. The rule matches the edge's normalized path, so encoded or duplicated separators cannot slip past it into a backend that normalizes differently. P9.1c production keeps this obligation at the edge ("never expose private technical routes") and leaves the route inventory to the owning task.

After P9.1c production, packaged Traefik is the only public HTTP edge. Its `/api` routes live in two places: the workload tree in the GitLab infrastructure repository (developer, staging and production overlays) and the disposable origin and fixture ingresses in this repository's `deploy/k3d/origin/`. D5 is therefore a compatible application/infrastructure change pair. The static frontend Nginx already answers `404` for `/api/`, and the Compose Nginx template is retired, so neither needs a rule. If P9.1c production has not merged when Phase C starts, the Compose template and the in-repository cluster tree receive the same rule instead.

In the broker-backed modulith, the Messaging Gateway reaches the backend through its cluster-internal Service, never through the public edge. After extraction, P9.6a's port-based route classification takes over the same responsibility in front of Finance: a `PRIVATE_EVENT` path is served only on its internal port (P9.6a INV-7).

### D6 - Transition from local listeners to the broker path

The HTTP adapter and `GroupEventListener` invoke the same application operations with the same commands, so both paths can run at the same time and any interleaving of the same fact converges on one write. The listener is retired only after the broker path is verified end to end with real providers: Group facts published by P9.3a to RabbitMQ, consumed by the P9.6b gateway and applied through these routes on the deployed modulith.

Retirement removes `GroupEventListener`, its tests and listener IDs, and Finance's `groups::events` module dependency. Incomplete registry rows for the three Finance listener IDs must not be silently lost: rows for a listener that no longer exists would remain outstanding forever, and deleting a row whose fact has no broker obligation would lose that fact. No pre-retirement message may reapply stale state after a reset, and no Finance AMQP consumer is introduced at any stage.

P9.3a D6 proposes one retirement rule for every local listener: overlap, verify, disable the listener by configuration in one release, drain its rows to zero, then delete it in a later release. P9.3c merges once (OQ-1), so it has no intermediate release in which the Finance listener is merely disabled. The proposed accounting instead relies on P9.3a's guarantee that, from its first deployed release on, every committed Group fact also has a broker obligation (P9.3a D1, INV-1):

1. **Precondition:** the environment already runs a release that externalizes Group facts, and no incomplete row of the three Finance listener IDs predates that release's first rollout. A runbook SQL check verifies this before rollout. Any residual row is then a duplicate of a broker delivery that the idempotent operations absorb.
2. **Rollout:** the retiring release contains a reviewed Flyway migration that deletes the incomplete rows of exactly those three listener IDs. The backend Deployment is a single-replica `Recreate` workload, so no pod of the old release creates rows after the migration has run.
3. **Fallback:** an environment that fails the precondition, including one that never ran a P9.3a release, is upgraded only with a reviewed coherent reset. P9.1c already installs the university production cluster fresh.

Whether this replaces P9.3a's disable-then-delete sequence for Finance is [OQ-3](#open-questions-and-deferrals).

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
| P93C-T08 | Valid credential. | Malformed JSON, unknown, missing or duplicate field, noncanonical UUIDs, revision `0`, `-1`, `"5"`, `5.0`, `1e3` and `2^63`, path/body group mismatch. | `400 validation_failed` for every case, including malformed JSON (never `malformed_request`); no Finance statement; committed state unchanged. `2^63-1` is accepted losslessly. | Unit (decoding) + E2E |
| P93C-T09 | Injected failure after the actor write, and an armed commit failure. | Deliver a membership fact. | `5xx`; nothing committed; redelivery returns `COMMITTED` exactly once. | E2E |
| P93C-T10 | Committed fact whose response is discarded by the client. | Redeliver the identical request. | `200 NO_OP`; one write in total. | E2E |
| P93C-T11 | Two concurrent identical requests, and one fact delivered through both the listener and HTTP. | Deliver. | One write; the other path reports a no-op. | E2E |
| P93C-T12 | Live route table. | Compare with the reviewed policy map. | Exact match; each route's declared `@ApiAccess` equals its policy; an added unclassified route fails. | E2E |
| P93C-T13 | `PROJECTION` routes. | Anonymous; direct member user with valid attestation; delegated gateway + member; Service JWT of another principal (e.g. a Finance deployment or Groups); gateway JWT that is expired or untrusted; gateway JWT addressed to the Groups or IAM API on a host that verifies that audience. | `401` without or with an invalid credential, `403` for a verified caller of the wrong mode, principal or audience; no Finance statement; committed state unchanged. | E2E |
| P93C-T14 | `GROUP_MEMBER` routes. | Gateway Service JWT alone; delegated gateway + member user. | Rejected before dispatch; no Finance statement; committed state unchanged. Existing direct-user challenges unchanged. | E2E |
| P93C-T15 | Traefik routes of the infrastructure workload tree and of `deploy/k3d/origin/` (or, before P9.1c production merges, the Compose Nginx template and in-repository cluster tree). | Public requests to `.../{groupId}/internal`, `.../internal/events/member-added`, with encoded and duplicated separators and mixed case. | Edge `404`; backend not reached. Ordinary Finance routes still proxied. | Deployment contract tests + k3d smoke |
| P93C-T16 | k3d with RabbitMQ (P9.3a), Messaging Gateway (P9.6b) and the modulith. | Create a group, join, leave and rejoin through the public API; drop one gateway response after commit; deliver a duplicate. | Finance actors match Group through the broker path; the lost response redelivers as `NO_OP` and acknowledges; no Finance write uses the local listener once it is retired. | Deployed integration (human-run) |
| P93C-T17 | Environment running a release that externalizes Group facts, with incomplete Finance listener rows created after externalization started. | Run the precondition check; deploy the retiring release. | The check passes; the migration removes exactly the rows of the three Finance listener IDs; their facts arrive through the broker path as `NO_OP` or `COMMITTED`; module tests pass without `groups::events`; journeys work. A row predating externalization fails the check. | Integration + deployed smoke |

Human acceptance after Phase C: the full Unit, Integration and E2E suites, CI and the k3d smoke. After Phase D: the broker-backed journey (P93C-T16, T17) on k3d.

## Open questions and deferrals

- **OQ-1 - Delivery split (resolved by the maintainer, 2026-12-23).** No split. P9.3c is implemented in one go on one branch and merged once, including listener retirement. Implementation starts only after the dependent tasks (P9.3a, P9.6b) have a task branch with a specification and plan, so that the contracts P9.3c relies on are agreed; the remaining open questions may stay open until then. *Status 2026-12-26:* P9.6b is approved and implemented through its Phase C. P9.3a has a proposed specification on `main` but no plan yet, so the condition is not yet met.
- **OQ-2 - Audience binding per route (resolved by D4).** The merged P9.2b1 mechanism checks only the principal for `SERVICE` routes and verifies one host audience. P9.2b2/b3 adds `@ApiAccess.audience` and binds it for `DELEGATED` only; P9.3c extends the same exact match to `SERVICE` and defines `urn:sharewise:api:finance`. Phase B depends on P9.2b2/b3 having merged. If it stalls, the maintainer decides whether P9.3c introduces the attribute itself.
- **OQ-3 - Residual local publications at retirement (owner: maintainer with P9.3a).** P9.3a D6 proposes disable by configuration, drain to zero, then delete, which needs a release between disabling and deleting. Under OQ-1 there is none. Decide between (a) the D6 migration with a verified precondition and a coherent-reset fallback (proposed), (b) a configuration switch for the Finance listener that ships before P9.3c's merge, for example with P9.3a's switch for the Groups listener, followed by a drain, or (c) a coherent reset for every environment.
- **OQ-4 - Compose after retirement (resolved by P9.1c production, pending its merge).** P9.1c production retires the application Compose deployment from active source. The frozen university Compose host is not operated from this tree and is replaced by a fresh K3s installation, so no Compose definition needs RabbitMQ or the Messaging Gateway. This also answers P9.3a OQ-2.
- **OQ-5 - Deployed gateway identity and Finance inbound verification (owner: maintainer with P9.6b).** P9.2b4 provisions signing certificates only for `finance` and `groups`, and no deployment enables `sharewise.service.inbound`. The broker-backed journey needs a certificate for `urn:sharewise:signer:service:finance-messaging-gateway:finance-messaging-gateway-main` in the infrastructure repository's PKI tree, a gateway credential provider that signs for `urn:sharewise:api:finance` (P9.6b Phase D; its host has no reactor dependency on the shared signer), and modulith inbound configuration with that principal, audience and the Credential Signing CA. Proposed split: P9.6b provisions and uses the gateway identity; P9.3c configures the modulith's inbound verification.

**Deferrals:** Projection metrics and alerting on logged mismatches belong to P9.4c. NetworkPolicies restricting the backend's internal Service belong to P9.4a. Persistence-level event-ID deduplication (an inbox) is unnecessary because both operations are idempotent with respect to committed state.

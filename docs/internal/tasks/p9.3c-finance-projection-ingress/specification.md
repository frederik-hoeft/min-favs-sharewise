# P9.3c - Finance projection HTTP ingress

**Status:** Approved at H0 (2026-12-29) for human-gated implementation; alignment revision 2026-12-29 (including agreed dual-ingress/reset cutover and shared-client reuse) against the supplied task branch at `86aed2cf` (includes P9.2b2/b3 merge `abc86a82`), P9.3a/b PR #71 at `dd18bde9`, and P9.6a/b at `7a200caf1`. **Scope:** [P9.3c](../backlog.md#p93---broker-backed-integration). **Plan:** [Implementation plan](plan.md).

Finance keeps its group roots and retained actors in step with Group Management by applying Group creation and membership facts. Today the modulith delivers those facts in-process through Spring Modulith listeners. The [Phase 9 foundation](../../integration/phase-9-foundation.md#finance-partitioning-and-unified-ingress) replaces that path with RabbitMQ and the stateless Finance Messaging Gateway (P9.6b), which translates each fact into a private HTTP request to Finance. Finance itself never consumes AMQP, so its shards stay unaware of the broker and the broker stays unaware of shards.

P9.3c owns the Finance side of that boundary. It exposes private, group-scoped, typed projection routes that only the Messaging Gateway's Service Principal may call, correlates each response to the submitted fact, and reports a committed or idempotent outcome only after Finance's own transaction has physically committed or established a no-op. It simplifies the membership contract so that every non-newer revision is a successful no-op, which retires the modulith-only contradiction recovery script. It classifies every Finance route by admission policy, excludes the private routes from public ingress, and temporarily retains the in-process Finance listeners until the broker path is verified. Whichever of P9.3c and P9.6b completes the real integration removes the old ingress; no data-preservation migration is required.

## Starting point

| Area | Current implementation |
| --- | --- |
| Application operations | `FinanceProjectionService.activate` and `applyMembershipChange` in `finance.internal.projection`. Each owns one transaction segment, takes the group root lock first, provisions an absent root and is idempotent with respect to committed state. |
| Membership policy | `MembershipTransitionPolicy` decides `Insert`, `Supersede`, `Duplicate`, `Stale` or `Contradiction`. A contradiction (same revision, other state) throws `ConflictingMembershipFactException`, rolls back and leaves the publication outstanding until a newer fact arrives or an operator runs the recovery script. |
| Ingress | `GroupEventListener` in `finance.internal.events`, three `@Async @TransactionalEventListener`s with persisted listener IDs `finance.group-activation.v1`, `finance.membership-added.v1` and `finance.membership-removed.v1`. Finance depends on `groups::events` for the record types. |
| Recovery | The operator script `hosts/modulith/src/main/resources/db/recovery/resolve_membership_contradiction.sql`, its runbook section "Resolve a contradicting membership fact" in the development guide, its contract in the [messaging architecture](../../../architecture/messaging.md#group-to-finance-membership-projection) and `MembershipContradictionRecoveryE2E`. |
| HTTP admission | `@ApiAccess` route metadata, evaluated by the modulith's `ApiRouteAuthorizationManager` against the actual MVC route table. All Finance routes are `AUTHENTICATED_IAM`; operations then require Group membership evidence before reading Finance state. Merged P9.2b2/b3 requires both an explicit principal allowlist and an exact capability audience for `SERVICE` and `DELEGATED` alike. The verifier can register multiple issuer/audience profiles, while the production properties-based composition (`sharewise.service.inbound.*`) still selects one audience with a list of principals and is not enabled by the existing deployment. Missing, invalid, expired or unconfigured-profile evidence yields `401`; verified evidence of a disallowed mode, principal or audience yields `403`. |
| Route inventory | `FinanceRouteAuthorizationE2E` derives every Finance route from the handler mappings, requires an exact match with a reviewed list and proves that each challenges a non-attested caller before any Finance statement. |
| Public edge | P9.1c production is integrated in the supplied baseline: packaged Traefik forwards `PathPrefix(/api)` to the backend; application Compose is retired. The shared infrastructure repository owns workload ingress; disposable origin/fixture ingresses live here. See D5 and the [deployment architecture](../../../architecture/deployment.md). |
| Service signing identities | P9.2b4 provisions Credential Signing certificates for the `finance` and `groups` Service Principals only. No Finance API audience is defined yet; the merged authority protocols use `urn:sharewise:api:groups` and `urn:sharewise:api:iam`. |

## Dependencies

Status against the revisions identified above. Contract dependencies permit fixture-backed preparation; provider integration and deployment acceptance require the actual compatible provider implementations.

| Dependency | Status | Needed for |
| --- | --- | --- |
| P9.2b1 Service Principal admission: Service JWT profile, `ApiAccess.Mode.SERVICE` with `principals`, `ServicePrincipalContext`, caller-mode evaluation in the route manager and certificate test fixtures (`TestServiceTokens.messagingGateway()`) | Merged into `main` (`9016e586`) | Phases B and C. Phase A does not depend on it. |
| P9.2b2/b3 capability admission, strict JSON and [inter-service HTTP](../../../architecture/inter-service-http.md) | Merged into `main` at `abc86a82` (PR #69) and present in this branch | Phase B reuses the established admission and JSON infrastructure; no route-manager extension or HTTP-client rework |
| P9.3a broker topology and Group fact externalization | [Specification](../p9.3ab-broker-publication-and-groups-consumer/specification.md) and plan on [PR #71](https://github.com/frederik-hoeft/min-favs-sharewise/pull/71), implementation under review; final producer contract and evidence pending | Real integration (D6); reconcile its earlier preservation-oriented retirement protocol with the selected reset-only cutover before integration |
| P9.6b Finance Messaging Gateway | [Specification](https://github.com/frederik-hoeft/min-favs-sharewise/blob/7a200caf1c061092e4b57e8ff01d4d46ca2f34ac/docs/internal/tasks/p9.6b-finance-messaging-gateway/specification.md) and [plan](https://github.com/frederik-hoeft/min-favs-sharewise/blob/7a200caf1c061092e4b57e8ff01d4d46ca2f34ac/docs/internal/tasks/p9.6b-finance-messaging-gateway/plan.md), Phases A–C accepted at H1; Phase D (AMQP, real projection routes and signer integration) pending | Phase D uses compatible, reviewable candidates from both tasks; P9.6b D4/D5 agree on D3's routes and outcomes. Neither task must merge before the other can test its real provider |
| [P9.2b6 HTTP middleware preparation](../p9.2b6-http-middleware/specification.md) | Proposed, independent shared-client extension | P9.6b real outbound composition; not a prerequisite for P9.3c A–C |
| P9.1c production: Kubernetes-only application deployment and infrastructure repository | Present in the supplied baseline; native university rollout remains separate | Phase C (D5 edge rules in application and infrastructure repositories) |
| P9.2b5 verified internal transport, P9.4a/b deployment composition | Not delivered by b2/b3; coordinate the gateway-to-modulith Transport CA/DNS identity, internal Service and NetworkPolicy with their owners | Phase D deployed acceptance; isolated test plaintext only if explicitly limited to that profile, never a production fallback |
| Messaging Gateway signing identity and modulith inbound Service JWT configuration in the deployment | Not provisioned; ownership and shared-library reuse agreed ([OQ-5](#open-questions-and-deferrals)) | Real-integration verification (D6) |

Fixture-backed development does not substitute for real provider evidence. P9.3c may finish and merge its dual-ingress implementation while the gateway is still in preparation; D6 remains an explicit open integration gate assigned to the second task. The agreed P9.3a/b and P9.6a/b branches have specifications and plans, satisfying document availability, not real provider acceptance. Reconcile the actual provider revisions and their plans before the dependent integration; neither task must merge before the other can test its real provider.

## Architectural solution

```mermaid
sequenceDiagram
    participant M as Finance Messaging Gateway
    participant A as Route admission
    participant C as Projection controller
    participant S as FinanceProjectionService
    participant D as Finance PostgreSQL
    M->>A: POST .../groups/{groupId}/internal/events/member-added + Service JWT
    A->>A: SERVICE, gateway principal, Finance audience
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

`Duplicate`, `Stale` and `Contradiction` collapse into one `Unchanged` transition, and `MembershipOutcome` becomes `INSERTED`, `SUPERSEDED` and `UNCHANGED`, mirroring `ActivationOutcome`. No consumer needs separate outcomes for a duplicate and a stale fact. Both mean the retained state already reflects or supersedes that revision; an equal-revision contradiction is intentionally acknowledged without claiming the received state was applied. `ConflictingMembershipFactException` is removed.

When the retained actor has the received revision but a different state, the operation logs one `WARN` diagnostic for that observation naming group, user, revision, retained state and received state, then abstains like any other unchanged fact. This is not a permanent event-level deduplication guarantee for repeated deliveries; it must not log bearer material or the raw payload. The retained revision and state are never overwritten by an equal or older fact, the caller sees an ordinary success, and nothing is retried. The diagnostic identifies a Group producer defect, because Group Management owns the one-state-per-revision invariant (D7).

*Alternative considered:* keep `DUPLICATE` and `STALE` as distinct successes and add a third for the mismatch. That retains a distinction nobody consumes and leaves a mismatch-specific outcome that callers could be tempted to handle. The log is the only intended consumer of the mismatch.

### D2 - Retire the contradiction recovery procedure

With D1, a contradicting pair alone no longer leaves an outstanding publication after successful processing, so the operator script has nothing to resolve. Existing contradictory outstanding publications can complete by ordinary resubmission; do not delete them as part of this policy change. P9.3c deletes `db/recovery/resolve_membership_contradiction.sql` (and the then-empty `db/recovery` directory), `MembershipContradictionRecoveryE2E`, the development runbook section and the contradiction resolution paragraphs of the messaging architecture. No distributed replacement, special recovery API or manual repair protocol is introduced. A logged mismatch is a producer defect to fix in Group Management; Finance keeps the first applied state at that revision until a newer fact supersedes it. P9.2a must not carry the procedure into service-owned baselines.

### D3 - Private typed projection routes

Finance exposes three routes under the private prefix `/api/finance/v1/groups/{groupId}/internal/events/`. Each route accepts exactly one V1 Group fact; a future incompatible fact version gets a new route, so the route identifies both the logical type and its version. P9.6a and P9.6b use the same prefix and sub-paths (P9.6a OQ-4, P9.6b OQ-3).

| Route | Logical type | Request body (all fields required) | Operation |
| --- | --- | --- | --- |
| `POST .../internal/events/group-created` | `groups.group-created.v1` | `eventId`, `groupId`, `occurredAt` | `activate` |
| `POST .../internal/events/member-added` | `groups.member-added.v1` | `eventId`, `groupId`, `userId`, `membershipRevision`, `occurredAt` | `applyMembershipChange` with `ACTIVE` |
| `POST .../internal/events/member-removed` | `groups.member-removed.v1` | as `member-added` | `applyMembershipChange` with `REMOVED` |

The Finance-owned typed request DTOs mirror P9.3a D2's semantic fields. The Messaging Gateway likewise owns typed transport DTOs and the explicit mapping from decoded broker facts to the HTTP contract. JSON is the wire encoding only: use the shared serialization and MVC binding infrastructure, not JSON strings or untyped maps passed between application components. Finance does not depend on Group event record deserialization; neither side imports the other's application module or introduces a shared artifact solely for these small DTOs.

Decode only after route admission, with the merged shared strict JSON policy and projection-specific validation. Extend the existing shared infrastructure where a generally reusable capability is missing (for example opt-in bounded request-body consumption); configure the projection limit locally. Avoid a bespoke request-processing pipeline or a parallel JSON parser. The HTTP payload cap is 4 KiB (the broker's fact-body limit), enforced before unbounded buffering or decoding, including chunked requests. Preserve unrelated public ingress behavior and limits; any broad validation change must be intentionally reviewed against existing consumers:

- `Content-Type: application/json`; exactly one JSON object with exactly the listed fields, all non-null. Reject unknown, duplicate, missing or null fields, trailing JSON values and scalar coercion. Shared `StrictJson` is the baseline; explicitly enforce any projection-specific constraints it does not already provide.
- `groupId` in the path and in the body, `eventId` and `userId` are canonical lowercase hyphenated UUIDs (the existing `CanonicalUuid` rule). The body's `groupId` must equal the path's; a mismatch is rejected. Finance does not require UUIDv7 group IDs: the gateways enforce that rule for the traffic they carry (P9.6b OQ-6), while Finance validates group IDs as its public routes do.
- `membershipRevision` is a JSON integer in `[1, 2^63-1]`, decoded losslessly. Strings, fractions, exponent notation and out-of-range values are rejected.
- `occurredAt` is an ISO-8601 UTC instant with the `Z` designator, as in the P9.3a wire contract. It is diagnostic only and never influences ordering or outcome.
- Every permanent fact-input failure detected at the admitted projection boundary, including malformed JSON and an oversized fact, yields `400 validation_failed` rather than the framework's generic `malformed_request`. P9.6b distinguishes this code from operational `400` failures. Scope the mapping to projection input errors (including binding if used), not arbitrary exceptions from dispatch or persistence, and do not change unrelated public API error contracts. A truncated/disconnected exchange or infrastructure failure is not proof of an invalid fact.

Each valid admitted request dispatches exactly one projection operation through the request's ingress dispatcher; malformed input dispatches none. The controller owns no transaction, so the response is written only after `Transactions` has physically committed or abstained. Success is always `200 OK` with `Cache-Control: no-store`:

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
| Fact applied or deliberately superseded/unchanged | `200` with `COMMITTED` or `NO_OP` | acknowledge |
| Malformed or oversized JSON, invalid or missing field, noncanonical identifier, invalid revision, path/body group mismatch | `400 validation_failed` problem; no Finance statement | dead letter |
| Missing, invalid or expired credential | `401` problem from shared admission | retry, operator-visible |
| Verified caller whose mode, principal or audience the route does not permit | `403` problem from shared admission | retry, operator-visible |
| Persistence, lock or commit failure, including an uncertain commit | `5xx` problem; no claim about whether anything committed | retry |

A valid fact dispatched to the intended operation never yields a domain `404`, `409` or `422`: an unknown group root is provisioned, membership facts apply in every lifecycle state and activation leaves a non-provisioning root unchanged. P9.6b therefore treats `404` as a recoverable path/deployment misconfiguration (its OQ-4). Other unmatched-route, framework, proxy or transport rejections do not establish a permanent fact error. P9.6b owns classification, correlation and durable acknowledgment/retry; Finance never acknowledges a broker delivery itself. A timeout/cancellation or failure after physical commit does not undo the operation. Safe redelivery uses the same fact, independent of the failed HTTP attempt.

### D4 - Service-only admission and exhaustive route policy

The projection controller declares service-only admission for the logical principal `finance-messaging-gateway` and the Finance API audience `urn:sharewise:api:finance`: `@ApiAccess(value = SERVICE, principals = "finance-messaging-gateway", audience = "urn:sharewise:api:finance")`, no `also` modes. P9.3c defines this audience, following the existing `urn:sharewise:api:<api>` names; the Messaging Gateway requests it for every projection call (P9.6b OQ-5). The route manager admits only a Service JWT whose certified logical principal is the Messaging Gateway and whose verified profile audience is exactly the Finance API audience. Direct users (with or without Group attestations), delegated users, anonymous callers and other Service Principals, including Finance's own deployments, are rejected before the controller runs.

Route admission reuses the merged `ApiRouteAuthorizationManager` unchanged: both `SERVICE` and `DELEGATED` require nonempty principals and one exact declared audience. Define the Finance projection audience and principal in a canonical Finance-owned protocol location (the receiver and its test fixtures reuse it); the gateway has its own canonical constants referencing this documented contract; do not introduce a second filter or an operation-level principal check. The cross-language/independent-gateway contract is D3/D4, not a requirement for a gateway dependency on the Finance implementation. The verifier selects and fully verifies a registered issuer/audience profile before route admission. A valid gateway token addressed to Groups or IAM is `403` on a host that verifies that exact profile; on the deployed Finance-only verification configuration it is unconfigured and therefore `401`. Exercise both distinctions.

For the broker-backed modulith, enable the existing `sharewise.service.inbound.enabled`, `audience`, `principals` and `trust-anchor-file` configuration with Finance audience, gateway principal and Credential Signing CA. This composition needs no outbound signer or remote authority port; the host continues selecting local IAM and Group ports. The multi-profile test verifier is not proof of multi-audience production configuration. When a later co-hosted topology actually needs multiple audiences, explicitly configure profiles with least privilege; do not widen trust or introduce speculative profile infrastructure in P9.3c.

The projection operations do not inspect `ServicePrincipalContext`. Route policy is the single admission mechanism (P9.2b1 D3), the operations have no principal-dependent behavior, and they remain reachable only from Finance's own ingress adapters inside the module. Business operations behind user routes keep their membership checks unchanged.

`FinanceRouteAuthorizationE2E` becomes a policy inventory. It derives every Finance route from the running application's handler mappings and requires an exact match with a reviewed map from route to admission policy:

| Policy | Routes | Declared admission | Admitted callers |
| --- | --- | --- | --- |
| `GROUP_MEMBER` | Every existing Finance route | `AUTHENTICATED_IAM` (direct user only) | Direct IAM user; the operation then requires Group membership evidence |
| `PROJECTION` | The three D3 routes | `SERVICE`, principal `finance-messaging-gateway`, audience `urn:sharewise:api:finance` | Messaging Gateway Service Principal only |

A route that is missing from the map, or whose effective method/controller `@ApiAccess` differs from its policy's declaration (including `also`, principals, audience and custom policy), fails the test. For each policy the test proves both directions of cross-policy rejection with real credentials and verifies that no statement touches the `finance` schema and committed Finance state is unchanged. Use well-formed route-specific requests so a binding error cannot falsely establish admission. Positive controls prove the statement log observes admitted requests on both policies; existing direct-user membership challenge semantics remain unchanged.

### D5 - Private exposure at the public edge

Application admission is authoritative, but private routes must not be public either. Every public edge excludes the segment `/api/finance/v1/groups/{groupId}/internal` and its descendants from backend forwarding, regardless of credential or method, with a non-disclosing `404` for canonical paths. Ambiguous or malformed variants may instead be rejected at the edge with `400`; neither response may originate from the backend. Verify the actual Traefik normalization and routing behavior (encoded separators, repeated separators, dot segments, case variants and path parameters) against the backend path interpretation; do not assume a string match on the raw URL establishes this guarantee.

Packaged Traefik is the public HTTP edge for developer, staging and production, including requests through Cloudflare Tunnel. Its `/api` routes live in the [infrastructure workload tree](https://github.com/frederik-hoeft/min-favs-sharewise-infra) and disposable origin and fixture ingresses here under `deploy/k3d/origin/`. Deliver a compatible application/infrastructure change pair; apply and verify the edge exclusion before activating the private endpoints in an exposed deployment. The static frontend Nginx already answers `404` for `/api/`. The retired application Compose deployment is not extended. Verify the rendered routes and their priority in every overlay, with an admitted gateway token at the public edge and a positive ordinary Finance request; prove the backend did not receive the excluded request rather than relying on status alone.

In the broker-backed modulith, the Messaging Gateway reaches the backend's internal Service, never through the public edge. Coordinate explicit NetworkPolicy reachability (the existing default-deny policies do not grant the new gateway access) and certificate/hostname-verified internal HTTPS with P9.2b5/P9.4a. Credentials are never sent through a plaintext production fallback. The receiver verifies the separate Credential Signing CA; transport trust is the Transport CA. After extraction, P9.6a's port-based route classification takes over the same responsibility in front of Finance: a `PRIVATE_EVENT` path is served only on its internal port (P9.6a INV-7).

### D6 - Dual ingress, integration ownership and reset-based cutover

**Ownership decided 2026-12-30:** P9.3c owns this integration. The conditional rules below record how ownership was to be determined.

The HTTP adapter and `GroupEventListener` invoke the same application operations with the same commands, so both paths can run at the same time and any interleaving of the same valid fact converges on one write. Keep dual ingress until the Finance endpoints and real Messaging Gateway are both ready. The transition does not require either task to merge before the other can exercise a compatible candidate.

The task owner who completes the real integration (P9.3c or P9.6b, whichever is ready second) owns broker-only verification, removal of Finance's local ingress and coordination of the reset. If P9.3c finishes first, its own merge may retain `GroupEventListener` and its meaningful tests; record the explicit outstanding D6 acceptance/evidence and its P9.6b owner in the plan/backlog handoff. If P9.6b finishes its gateway-side preparation first, P9.3c owns D6. The earlier task must not be required to remove a working ingress or declare real integration complete against a fixture. Reconcile both plans and the P9.3a owner with this split; any earlier task-specific gate adjustments require that task's maintainer's approval.

Before retirement, verify the integrated real path: Group facts published by P9.3a to RabbitMQ, consumed by the P9.6b gateway using the P9.2b6 shared client and applied through the admitted private routes on the deployed modulith. Test overlap and then an intermediate candidate with the local Finance listeners disabled/removed, including an independently observed broker delivery and recovery. Overlap alone cannot prove broker correctness. Use pinned compatible application, gateway, broker and infrastructure revisions. Remove `GroupEventListener`, its obsolete tests and persisted listener IDs, and Finance's dependency on `groups::events`; preserve meaningful producer-to-projection coverage via the broker-backed path. Finance does not acquire an AMQP consumer or a second projection operation at any stage.

**Cutover is reset-based, not a history-preserving migration.** The current data is disposable. Follow the [Phase 9 reset contract](../../integration/phase-9-foundation.md#cutover-and-reset): with operator authorization, fence old writes and processing, reset the affected authoritative data, dependent projections, publication registries, broker queues (including retry/dead-letter queues) and incompatible session state coherently; establish ready topology, reseed via supported contracts and verify the listener-free candidate before reopening traffic. No pre-reset delivery may populate the new dataset. No bespoke drain/transfer procedure, timestamp/ID-based publication-row cleanup migration, preservation guarantee or automatic destructive GitOps reconciliation is required. Do not remove listeners from an exposed deployment that still relies on local-only delivery, nor reset any live environment without explicit authorization. The frozen Compose environment is outside the release. The second task records and obtains human acceptance of this joint integration gate; until then the broader P9.3/Finance Messaging Gateway integration remains open.

### D7 - Producer guarantees

D1 relies on Group Management assigning one membership state per revision. Group's transactional revision allocation and in-segment publication already provide it. P9.3c audits the existing producer evidence (`GroupMembershipE2E`, `GroupEventPublicationTests`, `GroupFinanceDeliveryE2E`) and adds the missing cases: concurrent membership changes of the same user and of different users commit distinct revisions, and each committed change emits exactly one logical membership fact whose user, state and revision match the committed membership at that revision, with one durable obligation per participating listener/externalizer as applicable. A confirmed rollback leaves neither the revision nor its obligations. Distinguish an injected pre-commit rollback from an exception with an uncertain commit; the latter does not prove that no state or obligation committed. P9.3a owns broker externalization and durable publish evidence; do not introduce a second producer or assume one registry row across overlap.

## Invariants

- **INV-1 (Monotonic actor):** An actor's retained revision never decreases, and an equal or older fact never changes its state.
- **INV-2 (Acknowledgment after commit):** `COMMITTED` and `NO_OP` are returned only after the operation's segment has physically committed or abstained. An operation/finalization exception never yields a success response; a response lost after commit remains an uncertain delivery.
- **INV-3 (Correlation):** A success echoes the submitted fact's `eventId` and the group of both path and body. A path/body group mismatch is rejected before dispatch.
- **INV-4 (Idempotency):** Repeating the same fact, concurrently or after a lost response, writes at most once; after a committed application, redelivery returns `NO_OP`. If an attempt rolled back, a subsequent delivery may commit. Ordering remains per actor, not a group-wide watermark.
- **INV-5 (Admission before effect):** No Finance statement runs for a request that route admission rejects, on any Finance route.
- **INV-6 (Exhaustive classification):** Every Finance route has exactly one reviewed admission policy; an unclassified route fails the build's E2E suite.
- **INV-7 (Private exposure):** Public edges never forward the private prefix to the backend; application admission rejects it independently.
- **INV-8 (Single operation path):** Listener and HTTP ingress dispatch the same operations; no fact type has a second implementation of its effect.
- **INV-9 (No lost obligations):** Local listeners are retired only after real broker-only verification. The retiring deployment uses the explicitly authorized coherent reset; no old message/registry obligation can enter the new dataset and no silent deletion or automatic reset occurs.

## Acceptance criteria and test cases

Use Unit tests for the policy and decoding, PostgreSQL E2E for transaction, concurrency and HTTP-to-database guarantees, and real RabbitMQ, gateway and deployed ingress for the broker path.

| ID | Setup | Action | Expected outcome | Verification |
| --- | --- | --- | --- | --- |
| P93C-T01 | Retained actor at revision 5, `ACTIVE`. | Apply revisions 4 and 5 in both states, and 6 `REMOVED`. | 4 and 5 are `UNCHANGED` with the actor row untouched (`updated_at` unchanged); 5 `REMOVED` logs one mismatch diagnostic; 6 supersedes. | Unit (policy, service) + E2E |
| P93C-T02 | Same revision, two states, queued on one root lock. | Commit both concurrently. | The first committed state stays; the second returns `UNCHANGED` and logs the mismatch; nothing rolls back or is retried. | E2E |
| P93C-T03 | In-process listener path. | Publish a contradicting pair through the registry. | Both publications complete; no outstanding row; one mismatch diagnostic. | E2E |
| P93C-T04 | Repository after Phase A. | Search sources, resources and docs. | No contradiction script, exception, recovery E2E or runbook; no dangling references. | Review + `git grep` |
| P93C-T05 | Concurrent Group membership changes of one user and of several users. | Commit them, including a failing commit. | Distinct consecutive membership revisions for the successful changes; one logical fact per committed change with matching user/state/revision, obligations per active listener; none for a confirmed rollback. | E2E |
| P93C-T06 | Each route with a valid gateway Service JWT. | Deliver `group-created`, `member-added` and `member-removed` for a new group, then repeat each. | First delivery `200 COMMITTED`, repeat `200 NO_OP`, correlated `eventId`/`groupId`, `Cache-Control: no-store`; root and actors match the facts. | E2E (HTTP + PostgreSQL) |
| P93C-T07 | Fresh groups. | Deliver creation and a valid sequence of membership facts with distinct revisions for each actor in every order, including removal before addition and membership before activation. | Converged root and actors, including removed tombstones, identical for every order. | E2E (HTTP) |
| P93C-T08 | Valid credential. | Malformed JSON, additional JSON value, unknown/missing/null/duplicate field, over-limit fixed/chunked body, noncanonical UUIDs, invalid or non-UTC-`Z` timestamps, revision `0`, `-1`, `"5"`, `5.0`, `1e3` and `2^63`, path/body group mismatch. | `400 validation_failed` for every case, including malformed JSON (never `malformed_request`); no Finance statement; committed state unchanged. `2^63-1` is accepted losslessly. | Unit (decoding) + E2E |
| P93C-T09 | Injected failure after the actor write, a confirmed failed commit, and a failure after successful physical commit. | Deliver a membership fact. | No success claim; for confirmed rollback, state untouched and redelivery returns `COMMITTED` once; for a committed-but-unacknowledged case, redelivery returns `NO_OP`. Observe persisted state independently of the exception. | E2E |
| P93C-T10 | Committed fact whose response is discarded by the client. | Redeliver the identical request. | `200 NO_OP`; one write in total. | E2E |
| P93C-T11 | Two concurrent identical requests, and one fact delivered through both the listener and HTTP. | Deliver. | One write; the other path reports a no-op. | E2E |
| P93C-T12 | Live route table. | Compare with the reviewed policy map. | Exact match; each route's declared `@ApiAccess` equals its policy; an added unclassified route fails. | E2E |
| P93C-T13 | `PROJECTION` routes. | Anonymous; direct member user with valid attestation; delegated gateway + member; Service JWT of another principal (e.g. a Finance deployment or Groups); gateway JWT that is expired or untrusted; gateway JWT addressed to the Groups or IAM API on a host that verifies that exact profile, and one unconfigured-profile token under the deployment-shaped verifier. | `401` without or with an invalid credential, `403` for a verified caller of the wrong mode, principal or audience; no Finance statement; committed state unchanged. | E2E |
| P93C-T14 | `GROUP_MEMBER` routes. | Gateway Service JWT alone; delegated gateway + member user. | Rejected before dispatch; no Finance statement; committed state unchanged. Existing direct-user challenges unchanged. | E2E |
| P93C-T15 | Rendered Traefik routes of developer/staging/production workload overlays and `deploy/k3d/origin/` (including fixture ingress). | Public requests to `.../{groupId}/internal` and all projection paths, including valid gateway Service JWTs and ambiguous path variants from D5. | Edge `404` for canonical paths (malformed variants may be `400`); independent evidence of no backend dispatch. Ordinary Finance routes still proxied. | Deployment contract tests + k3d smoke |
| P93C-T16 | k3d with RabbitMQ (P9.3a), Messaging Gateway (P9.6b) and the modulith. | Exercise create/join/leave/rejoin with real providers first in overlap and then with local Finance listener disabled/removed; drop one gateway response after commit; deliver a duplicate. | Finance roots and actors match Group through the independently evidenced broker path; the lost response redelivers as `NO_OP` and acknowledges; an unavailable receiver leaves a durable retry, and no local listener can mask broker failure in the broker-only run. | Deployed integration (human-run) |
| P93C-T17 | Disposable deployment with pre-reset data, outstanding local and broker obligations, including delayed/dead-letter messages. | Execute the authorized coherent reset and listener retirement on pinned compatible revisions; verify preconditions and reseed. | Old writes/processing fenced, old data/obligations cannot reappear, no automatic or partial reset; broker-only journeys work after retirement and module tests pass without `groups::events`. | Integration + deployed smoke (second task) |

Human acceptance after Phase C: full Unit, Integration and E2E suites, CI and k3d smoke. The task completing real integration owns the broker-backed journey (P93C-T16, T17) on k3d and its independent reviews and human acceptance. A first-finishing task records T16/T17 as transferred and pending, never as passed.

## Open questions and deferrals

- **OQ-1 - Delivery split (revised and agreed 2026-12-29).** One P9.3c branch and merge; dual ingress may remain when the gateway is not yet ready. The second-ready task owns D6 and the final listener-free acceptance. No circular merge dependency; use compatible integration candidates and make the handoff explicit.
- **OQ-2 - Audience binding per route (resolved by merged P9.2b2/b3).** Reuse the existing `SERVICE` exact principal/audience admission; P9.3c adds the Finance capability declaration and appropriate verification composition, not a shared route-policy redesign.
- **OQ-3 - Deployment cutover (resolved 2026-12-29).** Preserve neither current playground data nor its pending deliveries across the listener-retirement cutover; use only the authorized coherent reset in D6. No bespoke migration/drain/transfer tooling. Coordinate the earlier P9.3a retirement plan with its owner; the actual reset still needs operator authorization.
- **OQ-4 - Compose after retirement (resolved in supplied P9.1c baseline).** Application Compose is retired; the frozen university host is not upgraded from this tree. Coordinate P9.3a's stale Compose question with that task's owner.
- **OQ-5 - Gateway credentials, transport and deployment (shared-client approach agreed 2026-12-29).** P9.6b imports the existing `sharewise-shared` Maven artifact, explicitly composes the PKIX signer/reload and `InterServiceHttpClient` from its public entry points, and provisions its own certified identity `urn:sharewise:signer:service:finance-messaging-gateway:finance-messaging-gateway-main` under the Credential Signing CA. Use the Finance audience, service-only intent, verified HTTPS, bounded workers/bulkhead and timeout, no user delegation or transaction guard, zero additional HTTP attempts and an explicitly disabled destination-wide circuit breaker. [P9.2b6](../p9.2b6-http-middleware/specification.md) supplies the middleware extension independently; P9.6b owns the real client composing it and its correlated response contract and broker retry/acknowledgment. Import the artifact, not the relational host's full component scan. No new library or duplicated signer/transport. P9.3c owns the Finance receiver and admission; coordinate actual provisioned identities, TLS and restricted NetworkPolicy with P9.6b/P9.2b5/P9.4a before real integration.

**Deferrals:** Projection metrics and alerting on logged mismatches belong to P9.4c. Broader distributed NetworkPolicies belong to P9.4a; the actual broker-backed integration must explicitly establish the necessary restricted gateway reachability. Persistence-level event-ID deduplication (an inbox) is unnecessary because both operations are idempotent with respect to committed state.

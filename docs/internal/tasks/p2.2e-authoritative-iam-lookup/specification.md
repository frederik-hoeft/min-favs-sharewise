# P2.2e: Authoritative IAM lookup on local miss

**Status:** Approved specification; implementation accepted at aggregate human gate 1. The requirements below retain the agreed task contract. Final independent review and merge authorization remain open. [Implementation plan](plan.md) · [Backlog](../backlog.md).

## Context and scope

IAM owns accounts and sessions; Group Management owns organizational membership and its local registry of IAM user IDs. [P2.1d](../p2.1d-iam-eligibility/specification.md) supplies `IdentityPort.verifyCurrent()` and [P2.4a](../p2.4a-iam-user-events/specification.md) supplies durable registration-event delivery and idempotent Group provisioning. The supplied baseline contains both mechanisms, but a newly registered caller may reach Group Management before its registration event. Existing `CallerAdmission`, `AdmittedCaller` and `GroupOutcomes` couple business operations to local projection availability and transaction outcome translation.

This task integrates the two identity mechanisms and removes that coupling. It deliberately revises the closed-world admission policy of [P2.2a](../p2.2a-group-creation/specification.md) and [P2.2b/c](../p2.2bc-group-workspace/specification.md): local identity existence is required to establish a persistent membership reference, not as a universal precondition for Group operations. Domain authorization remains local and relational. Membership and invitation invariants, the public IAM contract, and the explicit operation scope/transaction architecture remain intact.

The scope includes shared `Result` and `Transactions` conveniences, Group application and persistence contracts, the Group authorization/attestation path, API and frontend error handling, and verification of the cache-aside/event race. It excludes Finance implementation, generalized reconciliation middleware, new authentication policies at dispatch, remote introspection, per-user locks, negative caching, periodic backfill, combined data-modifying CTE optimization, and permanent account deletion (P2.1e). No dependency or database schema change is anticipated.

## Architectural decisions and requirements

### R1 - Shared result and transaction conveniences

Extend the existing shared `Result<T, E>` with a static `fromOptional(Optional<? extends T>, Supplier<? extends E>)` factory. A present value becomes `Ok`; an empty optional evaluates the error supplier exactly once and becomes `Err`. Neither the optional nor supplier nor supplied error may be null; follow existing non-null result conventions. The supplier is not invoked for a present value. This is general-purpose infrastructure, independent of replication.

Extend `Transactions` with default methods `<T, E> Result<T, E> executeRead(Supplier<Result<T, E>> operation)` and `executeWrite` with the same signature. The methods delegate to the existing `execute` primitive and preserve its scope, physical completion, rollback-only, exception and non-nesting rules. The policy is explicit:

| Callback result | Read | Write |
| --- | --- | --- |
| `Ok` | `ABSTAIN` | `COMMIT` |
| `Err` | `ROLLBACK` | `ROLLBACK` |
| Exception | Existing exception/rollback path | Existing exception/rollback path |

`ABSTAIN` does not mean a database-enforced read-only transaction; it requests no persistent changes and currently physically rolls back. The lower-level API remains available for operations whose result and persistence decisions differ, notably IAM security-related failures. Audit equivalent consumers; migrate only where the policy is identical. Remove `GroupOutcomes`; do not introduce a transactional base class or duplicate coordinator.

### R2 - Authorization follows domain predicates

Security ingress verifies presented credentials before dispatch. Group operations use the existing operation-scoped `IdentityContext` directly to require an authenticated caller and obtain the ID; anonymous operations are rejected before opening a Group segment. This includes preview and malformed invitation handling. No repeated JWT verification, new global authentication rule or extra identity-context wrapper is required.

A membership implies a local user row by FK. Authorization therefore evaluates membership/role predicates in the Group-owned database, not an independent user-existence preflight. Group services and persistence ports return operation-oriented projections, keeping filtering, joins and relational facts database-side and avoiding materialization of unrelated rows. Remove `CallerAdmission`, `AdmittedCaller` and obsolete `knownUser` predicates; retain the idempotent registry write and any existence query that has a genuine independent use (including test observations), not an admission query.

| Operation | Required authorization/facts | Local projection miss behavior |
| --- | --- | --- |
| List own groups | Authenticated caller; member-filtered projection | Empty list; no IAM or provisioning |
| Details, workspace | Membership | Same not-found result as missing group |
| Metadata, leave, member removal, role change | Live membership/role, version and domain invariants | Same not-found result as nonmember |
| Invitation list/create/revoke | Live membership and administrator role | Same not-found result as nonmember |
| Membership verification and attestation issuance | Live Group membership under root lock | `INELIGIBLE`, no IAM call or attestation |
| Preview | Verified IAM JWT and valid invitation capability | Preview succeeds if invitation is valid; no IAM lookup or write |
| Create group | Authenticated caller, valid metadata, first admin membership | Reconcile only on definite membership insertion miss |
| Redeem invitation | Verified IAM JWT, valid invitation capability and current locked facts | Reconcile only on definite new membership insertion miss |

`GroupReadPort.listForMember` returns a list rather than an optional list; the query starts from matching memberships and preserves the existing ordering, projections and member counts. Empty results require no follow-up existence query. Other member-scoped missing projections map directly to `GroupNotFound` using `Result.fromOptional` where appropriate.

Keep the root-lock protocol in [persistence architecture](../../../architecture/persistence.md): membership-qualified lock admission followed by a separate fresh statement reading current membership and mutation invariants. Do not combine statements across a necessary fresh-snapshot boundary. Existing member/administrator distinctions, target membership identity, optimistic metadata version checks and final-member/final-administrator invariants remain unchanged.

### R3 - Invitation capability and mutation ordering

Preview and redemption screen the same bearer token (selector, verifier and availability) without filtering on local user existence. Preview returns only the group name and performs no writes. Malformed tokens yield `InvitationUnavailable` after authentication without a database query or transaction. Invalid/unknown/expired/exhausted credentials remain indistinguishable regardless of the caller's projection state.

Redemption retains the nonlocking credential screen, then acquires the group root lock, then independently reads fresh invitation availability and caller membership under that lock. The initial screen never authorizes a mutation. Revalidation uses the existing database wall-clock semantics. An already-member result remains non-consuming and retains the current role, subject to valid invitation semantics. A new membership is always ordinary `member`. Consume a use only after successful membership insertion in the same segment. A missing caller projection rolls back the segment and releases the root lock before IAM is called; the retried attempt repeats the screen, lock and fresh validation. No cached token validity, lock handle, jOOQ resource or time-dependent decision crosses the segment boundary.

### R4 - Typed conditional mutation contract

Creation and redemption opt in to reconciliation explicitly at the application-side transaction boundary. Use conditional DML, not FK exceptions, to report a required local identity missing at statement execution. In both paths, the membership insertion has the shape:

```sql
INSERT INTO groups.group_members (group_id, user_id, role)
SELECT :group_id, id, :role
FROM groups.users
WHERE id = :caller_id;
```

One affected row means insertion succeeded; zero means the user row was absent from the statement's view; any other count is an invariant failure. There are no additional filtering predicates or conflict suppression that could produce an ambiguous zero. Keep the existing FK and uniqueness constraints as final integrity enforcement; unexpected database exceptions propagate without reconciliation. Group creation retains its separate group insertion and returning projection; an unsuccessful membership insertion rolls back the group insert. Redemption must not increment the invitation count on a miss. Share the conditional insertion mechanism inside the Group persistence adapter where it removes duplication without introducing ceremonial layers; role selection remains owned by the application operation/port contract.

Use the existing `Result` union rather than one new outcome union per mutation. The proposed Group-internal error contract is a sealed `GroupWriteFailure` with `GroupFailure` (existing terminal domain failure union) and `MissingCallerProjection(UUID userId)` as its two alternatives. The marker contains the attempted local reference, never external input chosen for IAM resolution. The persistence ports return `Result<GroupDetails, GroupWriteFailure>` and `Result<MembershipInsertion, GroupWriteFailure>` (the latter uses a non-null `ADDED` success marker, not a second result union); they produce the missing-projection alternative only from conditional DML. Reconciliation-enabled callbacks use `Result<T, GroupWriteFailure>`; ordinary application entry points still return `Result<T, GroupFailure>`. Widen existing business errors deliberately where composing the redemption callback. `GroupFailure` must not contain the recovery marker; it is impossible to return it from the public application result without an explicit incorrect conversion. No JDBC/jOOQ exception type crosses this contract. The exact package placement and success-marker name are implementation details; preserve the distinction and avoid generic replication infrastructure before another concrete consumer exists.

### R5 - Explicit reconciliation and bounded retry

A Group-owned, operation-scoped `UserProjectionReconciler` composes `Transactions`, `IdentityContext`, `IdentityPort` and `GroupUserRegistry`. It exposes a reconciliation-aware write method accepting a replay-safe callback for exactly one Group transaction segment, returning a terminal `Result<T, GroupFailure>`. The application chooses this capability instead of `Transactions.executeWrite` only for creation and redemption; ordinary reads and other writes use `Transactions` directly. No Spring AOP, exception handler, dispatcher replay, nested transaction or `REQUIRES_NEW` is introduced.

The callback may be invoked at most twice. It can capture immutable inputs (validated metadata, parsed invitation credential, stable caller ID), but must not publish irreversible external effects, commit independent segments, carry mutable attempt state or expose resources between attempts. Any durable publication in a business segment follows the existing transactional messaging contract and rolls back with that attempt. Existing operation-scoped collaborators must not cache attempt-specific authorization or persistence state.

```mermaid
flowchart TD
    A[Group write segment A] --> B{Completed result}
    B -->|Success| C[Commit and return]
    B -->|Business rejection| D[Rollback and return]
    B -->|Missing caller projection| E[Confirmed rollback]
    E --> F[IAM verifyCurrent in segment B]
    F -->|Ineligible or unavailable| G[Terminal rejection]
    F -->|Eligible and caller/session match| H[Provision in committed Group segment C]
    H --> I[Repeat Group write once in segment D]
    I --> J[Return terminal outcome; no further retry]
```

After segment A returns a missing marker, validate that the marker matches `IdentityContext.requireUserId()`. Call `IdentityPort.verifyCurrent()` outside any Group segment; it owns its own authoritative segment and uses the already admitted account/session pair. Require the returned `VerifiedIdentity.userId()` and `sessionId()` to equal the operation's stable identity bindings. No caller-supplied lookup UUID, cross-schema query, JWT-only provisioning or local-existence recheck is allowed. A mismatch is an internal invariant failure; fail closed without provisioning or replay.

On eligible verification, independently commit `GroupUserRegistry.provision(verified.userId())` using the existing idempotent insert. Only after confirmed commit repeat the original Group callback once through `executeWrite`. The projection is derived IAM data, independent of the business result; it remains committed if the second attempt rejects or rolls back. A second missing marker is an invariant failure, not another lookup or retry. A failed or uncertain transaction completion, unexpected exception, or provisioning failure propagates through the existing infrastructure failure path; no dependent replay is allowed. The coordinator's confirmed completion guarantees are required, not inferred from a callback result.

### R6 - Concurrency and trust

Registration events remain the primary replication path. The listener and synchronous reconciler share `GroupUserRegistry.provision`, implemented by `INSERT … ON CONFLICT DO NOTHING` against the primary key of `groups.users`. This conflict policy applies to the projection only, not membership or other business mutations. Concurrent requests and events may independently attempt provisioning; PostgreSQL coordinates their insertions. There is no single-flight or in-memory lock requirement. Neither path overwrites state or creates duplicate rows. Event recovery/completion remains governed by [messaging architecture](../../../architecture/messaging.md).

Once an operation observes a definite miss, IAM verification is mandatory even if an event or another request inserts the row before verification or provisioning. An `INELIGIBLE` or `UNAVAILABLE` result cannot be overridden by concurrent delivery; no lookup-driven insert or replay follows. A different request whose mutation sees an already-known user follows the existing bounded JWT staleness policy. IAM verification is a point-in-time decision, not a lease; account/session state may change after verification. This task does not claim stronger cross-context atomicity or immediate revocation for known callers.

The registry is currently insert-only; no deletion event or tombstone exists. P2.1e owns permanent deletion, retention, membership effects and stale registration-event resurrection protection. `IdentityPort.INELIGIBLE` conflates invalid sessions and ineligible accounts, so it cannot justify a tombstone. The backlog's late-event deletion guarantee is explicitly deferred to that policy gate, not considered satisfied by the current concurrency tests. Nonexistent or disabled accounts and invalid sessions still fail authoritative verification when required. Reconcile this backlog wording and dependent contracts during final documentation, without marking P2.1e complete.

### R7 - Observable contracts and failure behavior

| Condition | Application/transport outcome |
| --- | --- |
| Missing/invalid credential | Existing ingress/authentication handling, including eligible pre-dispatch `401` recovery |
| Unknown caller with no membership | Empty own list or existing `404 group_not_found` (including attestation issuance) |
| Nonadministrator who is a member | Existing `403 group_admin_required` |
| Invalid invitation | Existing `404 group_invitation_unavailable` |
| Definite miss, IAM `INELIGIBLE` | Terminal `GroupFailure.IdentityIneligible`; `403 group_identity_ineligible` |
| Definite miss, IAM `UNAVAILABLE` | Terminal `GroupFailure.IdentityUnavailable`; `503 group_identity_unavailable` |
| Unexpected exception, mismatched verification or repeated miss | Existing internal failure path; no retry or grant |
| Valid eligible miss | Provision, retry once, return ordinary business outcome |

The old `GroupFailure.UnknownUser` and `group_user_unknown` are superseded. The published `GroupAuthorizationVerificationFailure.UNKNOWN_USER` is removed: a caller without membership is `INELIGIBLE` regardless of local registry presence. Update the attestation controller and every consumer exhaustively; retain `UNAVAILABLE` and existing `503 attestation_unavailable`, cache-control and binding semantics. No new attestation privileges are issued from a projection alone. This is an intentional compatibility change to the Java enum and HTTP error contract; there is no versioned external API migration anticipated for the current starter application, but consumers and tests must be audited and updated in the same task.

Use fixed, nonsensitive problem details and keep outages distinguishable from identity denial. Frontend Group problem classification and affected views must distinguish identity ineligibility from transient unavailability, eliminate misleading registration-lag messaging, and render empty/inaccessible results normally. Neither a `403` nor `503` should trigger automatic JWT refresh or automatic mutation replay. Preserve explicit user-driven retry and current post-mutation reconciliation semantics; do not broaden HTTP retry policy. Mixed-version deployment compatibility is not guaranteed for the retired problem code; deploy the paired frontend/backend revision.

## Acceptance criteria and central tests

The following scenarios define required evidence. Unit/component tests establish application decisions and call ordering; Integration tests establish individual database projections and DML within rollback-isolated segments; disposable PostgreSQL E2E tests establish physical commits, locks, concurrency and event delivery. Count application SQL statements, excluding transaction control and test fixture activity; use real database instrumentation rather than mocked query counts alone. Do not rely on timing sleeps to arrange concurrency: use bounded synchronization and separate connections/operation scopes with deterministic barriers and verify cleanup.

| ID | Setup and action | Expected outcome | Evidence |
| --- | --- | --- | --- |
| T01 | Present/empty optional; counting error supplier; null inputs | Correct variant; lazy supplier; non-null contract | Unit |
| T02 | Read/write success, error, thrown exception; rollback-only and nested attempts | Required decisions; existing failure semantics; no unexpected commit | Unit + existing transaction E2E extensions |
| T03 | Anonymous/invalid credentials invoke reads, creation, preview and redemption including malformed input | Existing authentication response; no Group transaction, IAM lookup or writes | Unit/component HTTP |
| T04 | Known and absent local callers list groups, including caller with memberships | Correct sorted projection or empty list; one statement; no extra registry/IAM access | Integration + HTTP |
| T05 | Known nonmember and absent caller request existing/missing group, workspace and membership-protected writes/attestations | Indistinguishable not-found; no IAM/provisioning; no writes or grant; details/workspace one statement | Unit + Integration/E2E + HTTP |
| T06 | Member and administrator exercise existing metadata, role, leave and invitation management | Existing role, version and final-member/admin behavior preserved, including concurrent changes under root lock | Existing regression suites + PostgreSQL E2E |
| T07 | Known/unknown caller previews a valid invitation, then invalid/expired/exhausted/revoked/malformed ones | Same group-name or unavailable result; valid/parsed preview at most one SQL statement, malformed zero; no write, IAM, or use consumption | Unit + Integration/HTTP |
| T08 | Known caller creates valid group | One segment, two business insert statements, no registry read, IAM or retry; exactly one group/admin | Unit + PostgreSQL E2E/query count |
| T09 | Eligible caller absent locally creates group before registration delivery | A rolls back provisional group, B verifies, C commits projection, D commits one group/admin; no orphan or duplicate | Unit ordering + PostgreSQL E2E |
| T10 | Eligible unknown caller redeems valid invitation | Miss rolls back and releases lock; retry adds one ordinary member and consumes exactly one use | Unit + PostgreSQL E2E |
| T11 | Unknown caller submits invalid metadata or malformed/invalid invitation | Ordinary rejection, no provisioning, no IAM/retry; no group or use change | Unit + HTTP/E2E |
| T12 | Absent caller with nonexistent/disabled account, wrong/revoked/expired session | Authoritative ineligibility, `403`, no lookup-driven user or business write | Real IAM/Group PostgreSQL E2E + HTTP |
| T13 | Authority unavailable, mismatched user/session, or missing marker for another UUID | Distinct `503` for reported outage; mismatches fail internally; no provisioning/replay | Unit/component; real outage where feasible |
| T14 | Competing event inserts before conditional DML; separately after miss but before provisioning; separately lookup wins then event delivers | Before DML: no lookup; after miss: mandatory IAM; one registry row; event completes normally | PostgreSQL E2E using actual listener/recovery |
| T15 | Two concurrent first-use writes and competing inserts that commit or roll back | One projection; correct independent business results; no uniqueness error from provisioning | PostgreSQL E2E |
| T16 | Event provisions during authoritative denial or unavailability | Current operation denied/unavailable, no replay; event row may independently exist | Unit + controlled PostgreSQL E2E |
| T17 | Revoke/expire/exhaust invitation or join caller concurrently between A and D | Revalidate fresh state; ordinary unavailable/already-member outcome; no extra use; committed projection remains | PostgreSQL E2E |
| T18 | Provisioning or finalization fails; callback throws unrelated FK exception; second attempt reports miss | No unsafe replay, no extra IAM invocation, no silently swallowed error; transaction coordinator remains authoritative | Unit + transaction and Group PostgreSQL E2E |
| T19 | Projection already exists but session becomes invalid after JWT admission | Known-user bounded-staleness policy remains; no added IAM calls; existing resource predicates enforced | Unit + security E2E |
| T20 | Frontend receives revised empty list, not-found, ineligibility and availability responses | Appropriate state/copy; no automatic mutation replay or inappropriate refresh; existing valid flows unchanged | Vitest + browser/manual |
| T21 | Real registration commits while Group event delivery is held; first create and join workflows (distinct accounts) execute, then release delivery | Both succeed via synchronous path; actual publication eventually completes; one row per user; subsequent operations use local paths | PostgreSQL E2E + manual deployment acceptance |

Manual acceptance runs against the paired deployed revision: register/login and create a group with delivery deliberately held by a controlled test fixture or equivalent safe local fault injection, verify later delivery recovery; use a distinct account to preview and redeem a valid invitation before projection delivery; verify nonmember access denial, administrator restrictions, malformed/expired invitations, repeated joins and remaining uses; exercise denied/unavailable fallback where controllable and verify no duplicate submission or misleading UI. No production test-only endpoints or unsafe mutation of shared environments. Record actual fault-injection method and any scenarios that require automated E2E rather than manual reproduction.

Completion requires the approved implementation, green applicable Unit/Integration/E2E and CI gates (including Modulith and schema freshness), frontend checks/static export, aggregate human implementation acceptance, reconciled authoritative docs, independent review, deployment smoke and human manual acceptance. Missing checks are not passes; any permitted smoke exception must follow the repository workflow. The offline Maven cache mismatch is an implementation prerequisite tracked in the plan.

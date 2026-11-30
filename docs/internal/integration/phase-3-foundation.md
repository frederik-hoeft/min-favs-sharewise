# Phase 3 design handoff: Finance foundations

**Status:** Approved shared Phase 3 contract (P3.0). The Finance schema and root lock (P3.1), the projection operations (P3.2a), the Group producer with its durable delivery to Finance (P2.4b, P3.2b, P2.4c), the accounting algorithms (P3.3) and financial revision coordination (P3.4) are implemented. This design defines the target model and integration semantics, not the implementation or deployment status of every task. This document owns the **cross-team model, invariants and integration guarantees**; the [backlog](../tasks/backlog.md#phase-3---finance-actor-synchronization-and-accounting-foundations) owns sequencing, task boundaries and acceptance gates. Read it with the [domain model](../../data-model-design.md), [Phase 2 identity/Group handoff](phase-2-foundation.md), [persistence foundation](../../architecture/persistence.md), [messaging architecture](../../stack/messaging.md) and [security design](../../stack/security.md).

**Audience:** Independent owners of Finance schema/provisioning (P3.1), membership projection (P3.2), pure accounting (P3.3), financial revision coordination (P3.4), and the Group-side event producer (P2.4b). This handoff specifies **only the two Phase 3 Finance tables** and their Group-side prerequisites; Expenses, Settlements and ChangeRecords belong to later phases.

## Sources, provenance and scope

The schema reconciles requirements in this order. An earlier domain requirement remains valid unless a more authoritative decision explicitly narrows it for the MVP.

| Marker | Source / authority | Used for |
| --- | --- | --- |
| **DEC** | Agreed design direction captured in the [Phase 3 backlog](../tasks/backlog.md); approved under P3.0 | MVP lifecycle, event separation, actor replication, revision rules, no currency/deletion feature |
| **DOM** | [Conceptual domain model](../../data-model-design.md) | FinancialGroup aggregate boundary, retained actor identities, financial revisions and authorization separation |
| **ER** | [Authoritative yEd ERD](../../assets/er-data-model.pdf) | Table/column names, composite keys, defaults, enum and type choices |
| **REC** | Reconciliation and implementation rationale in this handoff | Concurrency protocol, diagnostics and future integration constraints |
| **PG** | PostgreSQL implementation mapping | `uuid`, `timestamptz`, `bigint` checks/domains, PK/FK/index/trigger semantics |

**P2/ARCH** denotes constraints from the [Phase 2 ER handoff](phase-2-foundation.md), [architecture](../../architecture.md), [persistence](../../architecture/persistence.md), [messaging](../../stack/messaging.md) and [security](../../stack/security.md). The Group Management ER remains owned by P2; only the `membership_revision` producer requirement is specified here.

### Ownership and logical relationships

Group Management owns `groups.groups` and `groups.group_members`, authoritative membership, roles and Group-issued attestations. Finance owns `finance.groups` and `finance.actors`, its lifecycle and its **separate financial change sequence**. A Finance root may exist before the Group-created event arrives. Every actor belongs to one Finance root, including inactive tombstones; no separately persisted orphan projection is required.

The [authoritative yEd ERD](../../assets/er-data-model.pdf) defines the visual entity relationships and physical table structure. The column-level provenance and cross-team contracts below explain those design choices without reproducing the diagram.

Organizational Group-to-Finance relationships are **logical, never PostgreSQL FKs**; `groups.group_members` replicates into Finance through versioned events rather than a cardinality-equivalent table relationship. Organizational Group/member IDs are not cross-context database constraints even though all Modulith schemas currently share one PostgreSQL database. `finance.groups` has `0..*` actors; `OPEN` alone does not require an actor row or guarantee the latest membership projection. There is no Finance-local `user_id`-only index in P3: expected reads and events are group-scoped, supported by the leftmost `group_id` portion of the actor PK.

## P3 schema reference: `finance.groups`

One row per organizational Group that Finance has observed through a **trusted** Group-originated event. The row is the aggregate root, source of the Finance lifecycle, and the shared **group-local row-lock target** for projection changes and future financial writes.

| Column | PostgreSQL type and constraints | Provenance / why it exists |
| --- | --- | --- |
| `id` | `uuid PRIMARY KEY`; **no generated UUID default** | **DEC, DOM, ER:** Exactly the upstream `groups.groups.id`, rather than an independently generated Finance identity. Prevents multiple Finance roots for one organizational Group. No cross-context FK. |
| `state` | `finance.group_state NOT NULL DEFAULT 'provisioning'` (enum: `provisioning`, `open`, `closed`, `archived`) | **DEC, DOM, ER:** Business lifecycle. A member event may create a `provisioning` root; only `GroupCreatedV1` activates it to `open`. Closed/reopen and terminal archive are later P5.3 business operations. |
| `current_revision` | `finance.bignatural0 NOT NULL DEFAULT 0` | **DOM, DEC, ER, PG:** Position in Finance's group-local **financial business-change** sequence; initialized at zero. Membership events and initial Group-created activation do not advance it. P3.4 owns atomic allocation for future money/history mutations. |
| `created_at` | `timestamptz NOT NULL DEFAULT now()` | **ER, REC, PG:** Diagnostic timestamp for when Finance first persisted this root, **not** organizational Group creation or transition to `open`. A late Group-created event does not change it. |

The PostgreSQL enum is the current **ER-selected** representation, not a requirement to share a type across bounded contexts. Its values and lifecycle guards must be tested against the real migrated database. `provisioning` rejects Finance business operations; `open` permits them subject to the operation-specific authorization and actor eligibility rules. Closing/reopening and archival are not implemented in P3, although the schema reserves their states. No currency, readiness watermark, `opened_at`, `deleted_at` or financial journal column is required by P3.

## P3 schema reference: `finance.actors`

One retained financial identity for each `(group_id, user_id)` across the entire lifetime of that membership's join/leave/rejoin cycles. A removal changes a flag; it never deletes the actor row, so later Finance records can refer to the same identity.

| Column | PostgreSQL type and constraints | Provenance / why it exists |
| --- | --- | --- |
| `group_id` | `uuid NOT NULL`; first column of `PRIMARY KEY (group_id, user_id)`; `FOREIGN KEY (group_id) REFERENCES finance.groups(id)` | **DEC, DOM, ER, PG:** Finance-local aggregate membership and referential integrity. The group must be ensured in the same Finance transaction before inserting the actor. No cascade deletion. |
| `user_id` | `uuid NOT NULL`; second column of composite PK | **DEC, DOM, ER:** Stable IAM user identity, **not** the Group membership row UUIDv7. No IAM FK. Uniqueness per group is enforced by the PK; no surrogate actor UUID or redundant unique index. |
| `deleted` | `boolean NOT NULL`, **no default** | **DEC, DOM, ER:** Last accepted resulting membership state (`false` = active, `true` = removed). An unknown removal creates an inactive tombstone. No implicit activation from an omitted event field. |
| `upstream_revision` | `finance.bignatural1 NOT NULL` | **DEC, ER, PG:** Last committed **Group-owned membership revision affecting this actor**, used for per-actor version guards and ABA/reordering safety. Not a Finance revision and not derived from UUIDv7/timestamps. |
| `created_at` | `timestamptz NOT NULL DEFAULT now()` | **ER, REC:** Finance-side first persistence, including a tombstone created before its join arrives. It is not the Group membership's `joined_at`. |
| `updated_at` | `timestamptz NOT NULL DEFAULT now()`; `BEFORE UPDATE` trigger assigns `now()` | **ER, REC, PG:** Diagnostic timestamp of an accepted local projection update, not event occurrence/commit order. Only actual newer-version changes should issue SQL `UPDATE`. |

The composite PK also lets later Finance tables reference a payer, participant or sender with `(group_id, user_id)` FKs that enforce same-FinancialGroup membership **without extra cross-table constraints**. Those tables/FKs are **not** part of P3. A separate `user_id` index is deferred until a concrete user-centric, cross-group Finance query exists; PostgreSQL's `(group_id, user_id)` B-tree already serves the group-scoped access patterns.

### Numeric and timestamp semantics

`bignatural0` and `bignatural1` in the yEd diagram mean signed PostgreSQL `int8`/`bigint` constrained respectively to `>= 0` and `> 0`. Finance uses the Finance-owned PostgreSQL domains `finance.bignatural0` and `finance.bignatural1`, with `CHECK (VALUE >= 0)` and `CHECK (VALUE > 0)` respectively. Group Management owns its corresponding types independently; no cross-context type dependency is introduced.

`now()` is PostgreSQL's **transaction-start timestamp**. This is acceptable for the diagnostic `created_at` and `updated_at` columns selected by the ER: a transaction that waits for a row lock may commit a newer projection revision with an *earlier* `updated_at` than a prior commit. Neither column establishes source order, commit order or synchronization freshness. `clock_timestamp()` would describe actual trigger execution more closely but still would not be an ordering authority; it is not required for P3. Stale/duplicate events must execute **no UPDATE**, so the trigger does not change `updated_at` on redelivery. Trigger-based `updated_at` behavior and concurrent timestamp anomalies need PostgreSQL tests, not ordering assumptions.

## Group Management producer prerequisite (P2.4b)

The Group-side diagram adds `groups.groups.membership_revision: bignatural1 = 1`. Creation of the Group and initial owner membership is **one committed Group transaction**, leaving `membership_revision = 1`. That transaction durably publishes **two independent facts** via the existing Spring Modulith publication registry:

- `GroupCreatedV1(eventId, groupId)` reports organizational Group creation, with **no owner and no membership revision**. Finance ensures the root exists and transitions `provisioning → open`; it does not fabricate a `FinancialActor`.
- `GroupMemberAddedV1(eventId, groupId, userId, membershipRevision=1)` reports the initial owner membership, using the same full-state member-event contract as subsequent additions. It may arrive before or after `GroupCreatedV1`.

Each later successful membership addition/removal atomically advances `groups.groups.membership_revision` **exactly once** under Group-local serialization and publishes a stable, versioned event carrying `eventId`, `groupId`, `userId`, the committed positive `membershipRevision`, and the **resulting** membership state (`deleted`/active). A removal retains the affected user ID even though Group Management may delete the original `group_members` row. Both independent creation facts must have durable publication obligations in the Group creation transaction when the corresponding subscriber exists. A retry preserves the original event identity and version. Role-only changes do not increment the membership revision or grant Finance authority. Insertion of the initial owner is **revision 1**, not a second increment to 2.

The `group_members.id` UUIDv7 identifies one organizational membership incarnation, not its removal or group-wide commit order. Finance never needs that row ID. The Group-side counter is an approved P2.4b schema requirement, shown in the ER asset since P3.0. The implemented events also carry `occurredAt` as occurrence metadata, which never orders facts; the [messaging architecture](../../architecture/messaging.md#group-to-finance-membership-projection) lists the implemented contracts and listener IDs.

## Finance provisioning, ordering and concurrency

Each event handler applies one **Finance-local** transaction: ensure `finance.groups(id)` exists (idempotent insert-if-absent), acquire that group's row lock, check lifecycle and relevant source revision, then apply its effect and commit. An event that requires no change, because it is a duplicate, stale or finds the root already past provisioning, writes nothing and abstains. Concurrent first observations converge on one root via the PK. No Group SQL joins, remote callback, distributed lock or Finance-specific pending-event queue are needed.

- A membership event can create `provisioning` and upsert its actor immediately. Later `GroupCreatedV1` activates the existing root; if creation arrives first, the root may be committed as `open` **with zero actors** until the owner's separate member event arrives. These delivery orders are both valid.
- A member event applies only when `event.membershipRevision > actors.upstream_revision` (or the actor does not exist). Unknown departures insert `deleted=true` tombstones. Older events and exact duplicates are no-ops. Contradictory states at the **same actor and revision** are producer-contract violations and fail observably rather than overwriting data. A later rejoin reuses the same `(group_id,user_id)` key.
- The comparison is **per actor**. Receiving revision 3 for B must not suppress revision 2 for A. Neither a highest-seen Group watermark nor a snapshot baseline is persisted in P3.
- `GroupCreatedV1` opens only a `provisioning` Finance root; duplicate/delayed creation cannot reopen `closed` or `archived` groups or change `current_revision`. Member events never increment that Finance revision either.

The core conditional upsert is equivalent to:

```sql
INSERT INTO finance.actors (group_id, user_id, deleted, upstream_revision)
VALUES (:group_id, :user_id, :deleted, :membership_revision)
ON CONFLICT (group_id, user_id) DO UPDATE
SET deleted = EXCLUDED.deleted,
    upstream_revision = EXCLUDED.upstream_revision
WHERE finance.actors.upstream_revision < EXCLUDED.upstream_revision;
```

Same-revision contradictory events need an additional explicit check: the conditional upsert alone leaves them unchanged and cannot distinguish corruption from legitimate redelivery. Version checking and upsert must be transactional under the root lock. Source publication commits with the Group mutation; Finance consumption runs in its own, independent transaction. A publication is completed only after the Finance operation returns a successful outcome, as the [messaging design](../../stack/messaging.md#consumption-and-idempotency) defines. A changing outcome completes it after its commit. A no-change outcome (`UNCHANGED`, `DUPLICATE`, `STALE`) completes it after the abstaining transaction's confirmed rollback, because committed Finance state already reflects the event. Any exception, including a same-revision contradiction, leaves the publication incomplete and recoverable. Registry completion failure can cause redelivery, which must be harmless. P2.4a/c own the transport/recovery integration; the actor version guard is the consumer-specific idempotency mechanism replacing a redundant inbox.

### Authorization is not the actor projection

Finance verifies **Group-issued, issuer-/audience-/session-qualified membership attestations** through the [distributed authorization architecture](../../architecture/distributed-authorization.md) when authorizing a group-scoped API operation; it must not infer request authority from `finance.actors.deleted` or local row existence. A newly added user with a valid attestation may perform authorized Finance **reads while their FinancialActor has not yet replicated**, provided the resource and operation policy permits the read. Actor-dependent financial operations additionally require the relevant actor(s) to exist and be eligible; an attestation never implicitly creates an actor or bypasses Finance's lifecycle guard. A member removed from Group Management may retain a valid attestation until its bounded expiration; that staleness is handled by the security policy, not by assuming immediate projection delivery. These are **later API/feature enforcement requirements**, not new P3 columns or implemented Finance API authorization.

### Lifecycle versus replication readiness

`provisioning` means that Finance has evidence of a Group but has not yet consumed its `GroupCreatedV1` fact. `open` means that creation was observed, **not** that the owner or other members have necessarily replicated or that the projection is fully caught up. No additional readiness counter is inferred from `current_revision`. A missing Finance root or a root in `provisioning` is uninitialized for **all group-scoped Finance business operations**, including reads and mutations, regardless of `current_revision`. Only technical provisioning and membership synchronization may operate on a provisioning root. After verifying scoped authorization, a business operation uses the [shared Finance lookup readiness check](../../architecture/persistence.md#group-root-provisioning-and-locking) to return a typed not-ready result for an uninitialized group; its operation-specific result and API/UI representation belong to the relevant vertical. An unauthorized caller must not learn the existence or readiness of the root. Once activated, revision zero denotes the valid initial empty financial state; actor replication is not a prerequisite for an authorized read.

Later `open → closed`, `closed → open`, and terminal `archived` transitions are Finance business operations (P5.3). **Organizational Group deletion is deferred:** no `GroupDeleted` subscriber, `deleted_at` field, timer, hard-delete or terminal-source tombstone is introduced in P3. Deletion cannot safely be enabled without a separate retention/authorization/replay policy that prevents delayed older events resurrecting a retired group. A synchronous Group → Finance deletion preflight is not an accepted substitute for that policy.

## MVP monetary scope, rollout and recovery

P3.3 supplies pure, exact `Money` and equal/fixed split-strategy calculations (percentage splitting and `Percentage` are post-MVP), not persisted expense, allocation, settlement or journal tables. The MVP uses one implicit application-wide EUR denomination (symbol `€`, two minor digits), without a currency column or per-group selection. A future currency-management vertical may use a coordinated Flyway migration to label prior amounts with EUR without conversion, not reinterpret historical values.

The MVP's first Finance listener must be registered before new organizational Group data requiring replication is created. Earlier data is backfilled by a writes-suspended Flyway release migration (P3.2b), which initializes open roots and active actors at the group's current membership revision. The publication registry does not retroactively publish facts from before listener registration. Failed ordinary deliveries remain pending/recoverable through the existing Modulith registry and operator-visible retry mechanisms; P3 introduces no separate queue, periodic reconciliation or custom scheduler. Permanent loss of a never-published event is **not** automatically repaired. Optional snapshot-based drift repair and periodic retries remain conditional [Phase 8 hardening](../tasks/backlog.md#phase-8---operational-hardening-and-full-mvp-readiness), not a P3 prerequisite.

## P3.3 accounting contract

P3.3 implements the pure Java accounting model in `finance.internal.accounting` and the matching TypeScript preview in `core/finance`. Both Unit suites consume the same version-2 [shared mathematical corpus](../../../src/tests/resources/finance/split-vectors.json) of 34 cases, including simultaneous-failure precedence. The revised contract supersedes the original P4.4a/b monetary limits and wire representation. The [P3.3 specification](../tasks/p3.3-fixed-unit-accounting/specification.md) defines the requirements; the [implementation plan](../tasks/p3.3-fixed-unit-accounting/plan.md) records verification and outstanding acceptance. Live provider integration remains separate.

`Money` is an immutable exact signed integer in the implicit EUR minor unit (two decimal digits), represented by Java `BigInteger` and TypeScript `bigint`. There is no fixed-width aggregate ceiling; implementation resource limits still apply. `ExpenseAmount` is a distinct immutable nonnegative constituent in `0..2147483647` minor units, backed by Java `int` and a bounded TypeScript `bigint`. Expense totals are strictly positive; shares may be zero. Widening to Money is lossless; narrowing Money to ExpenseAmount checks the range and never truncates. Arithmetic on general Money is exact, with currency mismatch an implementation error. Expected narrowing failures from user input return typed errors; invalid trusted persisted constituents fail observably. P4.1 retains its original int8 storage scope; P4.2a owns the follow-up bounded-payment domain migration and constraint tests in coordination with the [P5 monetary contract](phase-5-foundation.md#shared-monetary-storage-contract). The same bounded constituent semantics apply to Settlement amounts; no change to Money arithmetic or revision storage is required. P4.3 aggregates in exact SQL numeric, mapping through exact `BigDecimal.toBigIntegerExact()` or equivalent. The [P4 REST contract](phase-4-foundation.md#wire-dtos) uses JSON integers for constituents, a MoneyDto object containing a canonical decimal string for aggregate Money, and fixed-width hexadecimal revision tokens. Currency remains implicit in every DTO. JSON parsing and authorization belong to adapters/application operations, not the calculator.

The pure calculator (`SplitCalculator.calculateSplit` in Java, `calculateSplit` in TypeScript) has the following language-neutral interface:

```text
calculateSplit(total: Money, participants: UUID[], configuration: SplitConfiguration)
    -> Success(Allocation[]) | Failure(SplitIssue)
SplitConfiguration = Equal | Fixed(AllocationCandidate[])
AllocationCandidate = (participantId: UUID, amount: Money)
Allocation = (participantId: UUID, amount: ExpenseAmount)
```

The calculator accepts candidate Money values so invalid totals/shares can yield typed issues. A successful total is positive and bounded; participants are a nonempty distinct set of UUIDs (canonical lowercase hyphenated at the textual boundary). Fixed input supplies exactly one nonnegative bounded share per selected UUID. Return a complete immutable ordered allocation list, including explicit zero shares, or a typed issue; never a partial allocation. No dependency on HTTP, persistence, transactions, authorization, membership or a clock. The application operation enforces actor eligibility and passes validated identities; it copies existing allocations for metadata-only corrections rather than recalculating them.

For equal splits, sort canonical lowercase hyphenated UUID strings in ascending ASCII lexical order (not Java `UUID.compareTo()` or locale collation). Divide the total by participant count in integer arithmetic; assign quotient + 1 minor unit to the first `total mod count` participants and the quotient to the rest. The result order is canonical regardless of input order. For fixed splits, preserve each supplied share exactly, require exact sum equal to the total (including invalid sums above the constituent range), and return in the same canonical order. All successful results contain exactly the selected IDs and conserve the total.

The semantic failure categories, with validation precedence matching the shared corpus and reference calculator, are:

| Issue | Condition |
| --- | --- |
| `invalid_total` | Nonpositive or out-of-range total (including invalid minor-unit encoding at the input boundary). |
| `invalid_participants` | Empty set, duplicate or malformed participant IDs. |
| `invalid_allocations` | Fixed shares refer to an unselected ID, duplicate ID or omit a selected ID. |
| `invalid_share` | Negative, out-of-range or invalidly encoded fixed amount. |
| `nonconservation` | Complete valid fixed shares do not sum exactly to the total. |

For typed inputs, validate the total first, then participant identities; for fixed input, inspect each supplied share in input order (identity/duplication before amount), then check missing shares and conservation. Malformed textual amounts are rejected when constructing typed inputs, before calculation. The vector harness must verify these conversion failures as well as calculator failures. Keep result semantics independent of Java exception or HTTP status choices. The version-2 mathematical corpus uses decimal strings independently of the REST wire format and either `expected` allocations or `error`. Both Unit suites supplement it with independent permutation, conservation and boundary tests. Update the shared test resource and both harnesses together when the accounting contract changes; see the [shared test resource convention](../../development/tests.md#shared-cross-language-test-resources). No database or messaging prerequisite is needed.

## P3.4 financial revision contract

`FinancialGroupStore.advanceRevision(locked)` supplies the [transactional revision primitive](../../architecture/persistence.md#transactional-financial-revision-advancement) for P4/P5. The Finance root snapshot contains a `FinancialRevision` value; its checked successor is persisted by one guarded update under the existing root lock in the caller's active segment. The caller supplies the current initialized root snapshot from that segment, enforces operation-specific lifecycle and business policy, and allocates once per financial mutation. A mismatched snapshot or exhausted coordinate fails observably. The returned coordinate is pending until commit; rollback restores the previous head. Membership projection and initial activation do not use this allocator. No change to int8 storage, hexadecimal wire representation or membership source revisions is required.

P4.1b/P4.2/P5 must commit the allocated coordinate, the business change and its single ChangeRecord together. P3.4 establishes the allocator and locking guarantees, not the complete business-write or journal invariant. See the [P3.4 specification](../tasks/p3.4-financial-revision/specification.md) and [implementation plan](../tasks/p3.4-financial-revision/plan.md) for test design and evidence.

## Cross-team handoffs and acceptance

The ownership boundary is the **contract**, not the internal service or repository class used to implement it. Teams may develop against agreed event fixtures and published interfaces without waiting for the other side's production adapter; joint acceptance requires the real producer, registry and consumer.

| Boundary | Provider → consumer | Required handoff |
| --- | --- | --- |
| Group source | **P2.4b → P3.2a/b** | Two independent creation facts; stable event IDs; atomic membership revision assignment and publication obligations; resulting-state add/remove events. The consumer uses only published event contracts, never Group-owned SQL. |
| Durable delivery | **P2.4a + P2.4b → P3.2b**, accepted with **P2.4c** | Source transaction/publication atomicity, independent Finance commit, incomplete-publication recovery and at-least-once redelivery. The consumer's per-actor source version guard supplies idempotency. |
| Finance persistence | **P3.1a/b → P3.2a and P3.4** | One Finance-owned migration and one idempotent root-creation/row-lock contract, shared by membership and financial write paths. No duplicate schema or competing lock primitive. |
| Authorization | **P2.5 → future Finance APIs (P4/P5)** | Verified, session-bound Group attestations authorize scoped access; actor existence/eligibility governs financial participation separately. Neither is a substitute for the other. |
| Arithmetic | **P3.3 → future money-writing features (P4/P5)** | [Binding accounting contract](#p33-accounting-contract), exact EUR arithmetic and shared conformance vectors; no persistence or Group integration in P3.3. |

### Integration scenarios that require coordination

These are **design-time acceptance obligations**, not tests already run. The authorization/API case is a contract for later Finance API verticals, **not** a dependency that blocks the P3 sprint. The [backlog](../tasks/backlog.md#phase-3---finance-actor-synchronization-and-accounting-foundations) assigns their implementation and review gates; task-local specs may add tests without redefining the shared contract.

| Scenario | Required observation / evidence |
| --- | --- |
| **First evidence / reordering** | Concurrent membership events for an unknown Group produce one `provisioning` root and valid actor FKs. `GroupCreatedV1` before or after an initial-owner event at revision `1` (or a later member event) converges; creation alone can produce `open` with no actors. |
| **Replays / ABA** | Leave-before-join creates a tombstone; leave/rejoin and owner-event reorder converge by *actor-local* source version. A stale event is a true no-op (including `updated_at`); contradictory same-actor/same-revision state is an observable error. |
| **Publication failures** | Group creation publishes both facts atomically with the owner row; source rollback publishes neither. Finance commit is independent, registry-completion failure permits harmless redelivery, and incomplete publications remain recoverable. No extra Finance queue is introduced. |
| **Lifecycle / authority lag** | P3 verifies lifecycle guards and no implicit actor creation. **Later Finance API acceptance (P4/P5)** verifies that authorized business reads and mutations reject missing/provisioning roots, that an activated revision-zero root supports authorized reads before the caller has an actor, and that actor-dependent writes reject missing/ineligible actors. Authorization never relies on the actor flag. |
| **Finance ordering** | Membership events never increment `current_revision`. Later Finance business writes are serialized by the same root lock, allocate distinct committed financial revisions without rollback gaps, and do not unnecessarily serialize different groups. |

The [Phase 3 backlog](../tasks/backlog.md#phase-3---finance-actor-synchronization-and-accounting-foundations) is the authoritative task/dependency plan. P3.0 approval concerns these contracts and the two-table provenance, **not** approval of task-specific implementation designs; P3.1–P3.4 still require their own appropriate specification, test design and human review gates. No P3.2 snapshot/backfill task, currency field, Group-deletion handler or periodic reconciliation scheduler is part of the MVP contract.

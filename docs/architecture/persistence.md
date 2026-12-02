# Persistence foundation

ShareWise uses PostgreSQL as its relational database and Flyway migrations as the authority for the physical schema. Spring Boot configures an application `DataSource` and a separate Flyway migration connection with schema-changing privileges. jOOQ and JPA/Hibernate are integrated with Spring's explicit transaction segments through operation-scoped persistence accessors.

The shared persistence infrastructure supplies transaction-bound database access to independently owned business schemas. IAM uses it for accounts, required profiles, sessions and refresh tokens; Group Management for its registry of locally known IAM users, groups, memberships and invitations; Finance for group-root provisioning and locking. The [application architecture](../architecture.md) explains module ownership, and [transaction management](transactions.md) defines transaction decisions, completion and failure semantics.

## Database topology and ownership

A single PostgreSQL database contains the following schemas:

| Schema | Current responsibility |
| --- | --- |
| `identity` | IAM accounts, required profiles, sessions and refresh tokens. |
| `groups` | Group Management's registry of locally known IAM user IDs, groups, memberships and invitations. |
| `finance` | Finance group roots, retained actor identities, immutable expense versions with their allocations, and the group-local change journal. |
| `files`, `notifications` | Reserved bounded-context namespaces. |
| `messaging` | Spring Modulith's event publication registry (`event_publication`): shared delivery infrastructure, not business data. See [messaging](messaging.md). |
| `flyway` | Flyway's migration history, separate from the context namespaces. |

Schema boundaries make ownership visible in the physical layout, but do not provide database-enforced isolation between contexts: the single runtime database role has privileges across all five context schemas. The backend's [Spring Modulith boundaries](../architecture.md#module-structure-and-published-apis) govern dependencies between application modules; schema separation does not authorize cross-context data access.

## Schema lifecycle and database authority

Flyway runs against PostgreSQL during application startup using the migration role. Versioned SQL migrations define the database objects and are tracked in Flyway's history schema. Hibernate's `ddl-auto=validate` setting validates mapped objects against the database without generating or updating tables; it is not a substitute for reviewing or testing database constraints and indexes.

Database initialization separates two credentials and responsibilities:

| Role | Granted access |
| --- | --- |
| `sharewise_migrator` | Connect and create at database level; owns schemas and objects created by Flyway and performs schema evolution. |
| `sharewise_app` | Connect and use the context schemas; read and modify tables and sequences granted through migration-owned default privileges. It cannot create objects in those schemas or read the Flyway history. |

Development and test provisioning scripts establish their roles using disposable credentials. The [production Compose startup](../development/production-compose.md) instead reads required role passwords from protected files and creates the roles only when initializing an empty PostgreSQL data volume. On a populated volume, rotation and recovery are explicit administrative operations. Flyway's baseline migration creates the five context schemas, grants `USAGE` to the runtime role, and configures default table and sequence privileges for objects created by the migration role. Those default privileges depend on the **object-creating role**; creating an object under a different role does not automatically grant the application access.

Application requests use the runtime connection; they do not inherit the migrator's DDL authority. IAM and Finance revoke default `PUBLIC` usage on their domain types and explicitly grant it to the runtime role; Group Management does the same for its role enum and invitation count domains, and Finance does the same for its lifecycle, split-strategy and journal enums. The runtime role may insert, read and delete invitation rows, but may update only their usage counter. Finance's history tables `expenses`, `allocations` and `change_records` are append-only for the runtime role: it may read and insert rows, but not update or delete them. Configuration and bootstrap commands are documented in [Backend development](../development.md#database).

### Database-first SQL metadata

IAM, Group Management and Finance use jOOQ metadata generated from their Flyway-migrated PostgreSQL schemas. Each context keeps its generated tables, records and types internal to its persistence adapters; its ports expose application-owned values instead. The generated Java sources are committed alongside migrations so ordinary builds compile against the same metadata without accessing a database or invoking the generator.

One opt-in `jooq-codegen` Maven profile generates every context's metadata. It has one execution per context schema; shared generator settings are declared once, and each execution names only its schema and its owning module's private target package, so a context that introduces tables adds an execution rather than a second mechanism. The profile fails on jOOQ metadata problems, so generating against a database that lacks a context schema aborts instead of replacing that context's committed sources with an empty package. The dedicated CI generation gate runs this actual Maven profile against a freshly Flyway-migrated database and compares the regenerated tree with committed sources. Generator and migration-tool plugin dependencies are confined to the opt-in profile; ordinary compilation and tests use only the checked-in metadata. The [development guide](../development.md#database) describes regeneration.

### Logical identity generation

Use PostgreSQL defaults and `INSERT ... RETURNING` when the identity is first needed after insertion. When the application needs a UUIDv7 before insertion (Expense logical keys and IAM refresh-token selectors), use the shared singleton `UuidV7Generator` (`shared::identifiers`), with an application clock and cryptographically strong JDK randomness. No separate SQL allocation is needed. UUID timestamps are neither authoritative business timestamps nor ordering guarantees. `UuidComparators.CANONICAL` compares the two UUID halves as unsigned integers, equivalent to lexical ordering of canonical lowercase UUID strings; Finance uses it for deterministic split calculation and immutable Expense shares. Invitation issuance retains its combined UUID/database wall-clock projection under the Group root lock; the wall-clock observation is needed independently of ID generation. The history store still checks logical-key lifecycle under the root lock and the database still enforces its keys and constraints.

## Transaction-bound persistence access

`JooqAccess` and `JpaAccess` are access contracts backed by operation-scoped Spring components. An application operation may retain an accessor across sequential transaction segments, but an accessor supplies a database facade only while a compatible segment is active. Acquiring an accessor does not start a transaction.

The runtime and migration connections serve the same database through separate authorities. At runtime, the operation scope and physical transaction also have distinct responsibilities:

```mermaid
flowchart LR
    subgraph runtime["Application · sharewise_app"]
        operation["Operation scope"] --> transaction["Transactions.execute(...)"]
        operation --> access["JooqAccess / JpaAccess"]
        transaction -->|"owns physical transaction"| resources["Spring-bound database resources"]
        access -->|"segment-guarded facade"| resources
    end
    resources -->|"queries and DML"| db[("PostgreSQL")]
    flyway["Flyway · sharewise_migrator"] -->|"schema migrations and history"| db
```

`Transactions.execute(...)` establishes a Spring-managed physical transaction and provides a segment identity. Each accessor captures that identity when it returns a facade:

- `JooqAccess.dsl()` derives a jOOQ `DSLContext` from Spring Boot's transaction-aware configuration. Its guards check the active segment during connection acquisition and SQL execution; jOOQ's own transaction entry points are rejected.
- `JpaAccess.entityManager()` requires a Spring-bound JPA persistence context and returns a segment-guarded `EntityManager`. A JDBC transaction without the corresponding JPA context is insufficient.

The returned facades belong to their originating segment and owning operation/thread. They expire when the segment callback exits, even if the operation scope continues and opens another segment. A retained facade or its derived executable query cannot silently acquire the later segment's resources. The guards cover the supported jOOQ/JPA execution paths, not arbitrary JDBC access or references escaped outside them.

jOOQ statements execute against the active transaction, while Hibernate may buffer entity changes until flush and retain managed state in its first-level cache. The two access models can participate in the same Spring transaction, but their caches and write timing do not automatically synchronize. See [transaction management](transactions.md#persistence-participation-and-lifetimes) for segment lifecycle and completion behavior.

## IAM profile persistence

IAM stores presentation data separately from credentials in `identity.user_profiles`. The profile's `user_id` is both its primary key and its foreign key to the IAM account, and `display_name` is non-nullable with text-content and length constraints. Registration creates the account, profile and initial authentication state in one physical transaction. This gives every account exactly one profile as an application-maintained invariant; the PK/FK alone enforce at most one profile per account and do not require a reverse reference. Missing mandatory profiles are integrity failures, not empty names. Account updates serialize with account disablement and change the existing profile rather than creating one on demand. See the [IAM profile disclosure policy](../stack/security.md#user-profile-visibility) for read semantics.

## Group persistence

Group Management owns its local user registry, group roots, memberships and invitations. Membership foreign keys establish local existence of both the user and group. Member-scoped reads and writes authorize through membership and role predicates rather than a separate identity preflight. Listing returns an empty list for any caller without memberships, and a missing group and a nonmember share the same not-found outcome. The local user registry is populated by IAM registration events, a one-time bootstrap migration for pre-existing accounts, and authoritative reconciliation when a write needs a missing caller reference. Neither Group authorization nor runtime identity provisioning uses cross-context SQL.

Mutations of an existing group serialize on its root row lock. Metadata, membership and invitation administration select the root only if the caller belongs to that group in the selection snapshot; a nonmember receives the same not-found outcome as for a missing group without waiting on its root row lock. Selection is not authorization: the separate post-lock statement observes a fresh READ COMMITTED snapshot, including changes made by a transaction that previously held the lock. Membership mutation projections join the caller and authorized target and evaluate existence predicates for other members and administrators; the application service decides whether the requested transition is permitted. Group creation inserts the root and first administrator in one transaction. Metadata replacement alone advances the metadata version; membership and invitation operations do not.

The group root also carries `membership_revision`, a Group-owned positive source revision for membership replication, independent of the metadata version. A new group starts at 1, the revision of its creator's membership. The membership port owns every later change: the same operation that inserts or deletes a `group_members` row advances the revision by exactly one and returns the new value, so membership cannot change without a new revision and no other path writes it. Role changes, invitation administration and `ALREADY_MEMBER` redemptions leave it unchanged. Every caller holds the root lock, so concurrent changes of a group commit distinct, consecutive revisions. On the successful path, after the last write, the creation, invitation and membership services publish the corresponding [Group events](messaging.md#group-to-finance-membership-projection) in the same segment, carrying the returned revision; a removal carries the user ID read from the locked target before deletion. The membership change, its revision and the delivery obligation therefore commit or roll back together. The [Phase 3 handoff](../internal/integration/phase-3-foundation.md#group-management-producer-prerequisite-p24b) owns the shared revision contract.

Invitation issuance and revocation use the same root lock as membership changes. Redemption first uses a nonlocking invitation projection to verify the secret and availability in the application. Invalid credentials do not enter the group synchronization boundary. For a credential that passes this screening, redemption selects and locks the root by selector, then retrieves a fresh projection of the verifier, availability constraints, database evaluation time and existing membership. The application repeats validation and decides whether to join; membership insertion and usage advancement commit together. The physical foreign keys and row-level constraints complement rather than replace these transactional policies. Invitation policy fields and the verifier remain immutable after issuance.

Read-only operations do not take the mutation lock. Workspace details and roster share one statement snapshot, as do the administrator role and visible invitation list. Authenticated invitation preview requires admitted primary identity and a valid capability, not a local user row; its projection supplies the facts needed for token and availability validation without reserving a use. Redemption uses the same nonlocking projection and validation policy for preliminary screening, and repeats the checks after locking. A successful new-member redemption with the caller projection present uses six SQL statements in the Group schema, including the membership revision update; the additional screening query runs before the root lock. Event publication adds its registry insert in the same transaction. Operation-oriented projections keep relational work in PostgreSQL while leaving authorization and policy in the application layer. PostgreSQL E2E tests count actual SQL executions on selected successful paths and exercise commit, rollback and contention rather than treating component fixtures as proof of database behavior.

### Missing caller projection reconciliation

Only creation and invitation redemption establish a new membership reference and opt into `UserProjectionReconciler`. Their persistence ports use conditional `INSERT ... SELECT` from `groups.users` to insert the membership without loading the user or issuing a separate existence query. One affected row means insertion succeeded; zero means the required caller projection was absent. The foreign keys and uniqueness constraints remain authoritative; unrelated SQL errors are not recoverable misses. Membership insertion does not suppress conflicts.

The write callback returns `Result<T, GroupWriteFailure>`, which distinguishes terminal `GroupFailure` values from `MissingCallerProjection`. The reconciler owns the transaction boundary and runs the following sequential segments in the same operation scope:

```mermaid
sequenceDiagram
    participant R as Group reconciler
    participant G as Group write
    participant I as IAM authority
    R->>G: Execute write segment
    alt Ordinary success or business rejection
        G-->>R: Completed commit or rollback
    else Missing caller projection
        G-->>R: Typed miss after rollback
        R->>I: verifyCurrent() in IAM segment
        alt Eligible matching caller and session
            I-->>R: VerifiedIdentity
            R->>G: Provision caller in independent segment
            G-->>R: Commit (insert or conflict no-op)
            R->>G: Execute original write once again
            G-->>R: Completed result
        else Ineligible or unavailable
            I-->>R: Terminal identity failure
        end
    end
```

A successful write commits normally; an ordinary rejection rolls back without reconciliation. A definite miss requires IAM verification even if a registration event subsequently supplies the projection. Provisioning uses the same idempotent registry insert as [event delivery](messaging.md#iam-to-group-user-projection) and commits independently, so a later business rejection does not undo it. Retrying the write reacquires any required root lock and repeats mutable invitation and membership checks. An attempt that misses the projection neither advances the membership revision nor publishes a Group event, so a reconciled creation or join produces exactly the facts of its successful attempt. A mismatched caller/session, a second miss, an unexpected persistence failure or uncertain transaction completion never triggers another attempt. The callback must be confined to replay-safe transactional work, not an entire multi-segment application operation or external effect. The [security design](../stack/security.md#revocation-distributed-services-and-verification) defines the point-in-time authority decision and its staleness limits.

## Finance persistence

Finance owns its group lifecycle and financial revision independently of organizational group membership. Its physical consistency boundary is the row in `finance.groups` identified by the upstream group UUID. `finance.actors` retains group-local participant identities using the composite primary key `(group_id, user_id)`. The actor's `group_id` references the Finance root without cascading deletion; both upstream identifiers remain opaque, with no foreign keys into Group Management or IAM. A root may have zero actors.

The root and actor tables track different kinds of state. The root contains the Finance-owned `group_state` (`provisioning`, `open`, `closed`, `archived`), its nonnegative `current_revision` and creation timestamp. An actor records explicit membership deletion state, a strictly positive `upstream_revision` and creation/update timestamps. Finance-local PostgreSQL domains `bignatural0` and `bignatural1` enforce the respective revision ranges, with non-nullability enforced on the columns. The root defaults to `provisioning` and revision zero; the actor's deletion state and source revision have no defaults. A row-level update trigger sets the actor's `updated_at` to `now()`, the transaction-start timestamp. A transaction that started earlier but acquired the root lock later can therefore commit a higher source revision with an earlier `updated_at` than the lower revision it supersedes. Timestamps are diagnostic metadata, not a substitute for source revision ordering.

### Group-root provisioning and locking

The internal `FinancialGroupStore` separates creating a missing root from acquiring an existing root's lock. `ensureAndLock` is reserved for trusted Group-originated facts: it inserts a root with database defaults if none exists, then obtains its row lock. The caller establishes trust; this port neither authenticates the fact nor activates the root, creates an actor or advances a revision. `lockExisting` acquires the same lock without inserting a row. Its `FinancialGroupLookup` contains an optional immutable snapshot of the identity, lifecycle and financial revision; absence identifies a missing Finance root, not absence from Group Management, and carries no row lock. `ensureAndLock` returns the snapshot directly because it guarantees a root exists on success.

The lookup's `requireReady()` method provides a common initialization precondition independent of the lookup's locking strategy. It returns a typed `NOT_READY` failure for an absent or provisioning root and a successful snapshot for an open, closed or archived root, regardless of revision. Readiness is neither authorization nor writability nor actor eligibility. The caller must establish scoped authorization before exposing a readiness outcome and enforce operation-specific lifecycle and eligibility policy separately. Technical callers can inspect the optional snapshot without applying this business precondition. The guard is pure: it neither reads the database nor controls transaction completion.

The operation-scoped jOOQ adapter uses `INSERT ... ON CONFLICT (id) DO NOTHING` followed by a separate `SELECT ... FOR UPDATE` for provisioning. Under PostgreSQL's `READ COMMITTED` isolation, the separate select can observe the committed winner of a concurrent first insert. The conflict path does not update an existing root merely to acquire its lock, preserving its state, revision, creation timestamp and tuple version. Existing-root locking executes only the select.

`activate` is the root's only lifecycle transition at this layer. It requires a provisioning snapshot locked in the active segment and executes `UPDATE ... SET state = 'open'` guarded by `state = 'provisioning'`, leaving the financial revision and creation timestamp unchanged. A snapshot in another state is rejected before any SQL, and an update that changes no row fails instead of reporting an outcome. The state guard therefore keeps a stale snapshot from reopening a closed or archived root even if a caller bypasses the lock protocol.

The caller owns the physical transaction across the store invocation and its subsequent work:

```mermaid
sequenceDiagram
    participant Caller as Transaction owner
    participant Store as FinancialGroupStore
    participant DB as PostgreSQL

    Caller->>DB: Begin physical transaction
    Caller->>Store: ensureAndLock or lockExisting
    opt ensureAndLock
        Store->>DB: INSERT ... ON CONFLICT DO NOTHING
    end
    Store->>DB: SELECT ... FOR UPDATE
    alt Root found
        DB-->>Store: Root snapshot (row locked)
        Store-->>Caller: Snapshot or populated lookup
        Note over Caller,DB: Row lock survives store return
    else Root absent (lockExisting)
        DB-->>Store: No row
        Store-->>Caller: Empty lookup (no row lock)
    end
    Caller->>Caller: Evaluate outcome and perform segment work
    Caller->>DB: Commit or rollback
    Note over DB: Release any acquired row lock
```

Both methods require a non-null group ID and an active caller-owned transaction segment within an operation scope, enforced through `JooqAccess` for database access. Returning the snapshot does not release the database lock; physical transaction completion does. Concurrent lock holders for the same root serialize, whereas distinct roots do not share a group-level lock. Rollback undoes an inserted root and releases the lock. Unexpected persistence errors, including lock failures, propagate to the transaction owner rather than being treated as absence or lifecycle rejection. Both Finance stores are Spring repositories, so callers observe Spring's translated exceptions: an adapter's argument or state violation, such as a rejected activation, a failed compare-and-set or use outside an active segment, arrives as `InvalidDataAccessApiUsageException` with the original `IllegalArgumentException` or `IllegalStateException` as its cause, and SQL errors such as key violations and lock failures arrive as other `DataAccessException` subtypes. Stronger isolation levels can require whole-transaction retry; the adapter does not retry or commit independently.

### Transactional financial revision advancement

The Finance root snapshot carries a `FinancialRevision`, a nonnegative signed 64-bit coordinate. Its checked `next()` operation rejects exhaustion before any database update. A financial business operation acquires the existing root lock through `FinancialGroupStore.lockExisting`, evaluates its admission and business invariants, then calls `advanceRevision` with the current snapshot from that segment. The store rejects provisioning roots and advances only `current_revision` through a single guarded update matching the root ID, lifecycle state and previous revision. It returns the updated immutable snapshot. The predicate detects mismatched snapshots; holding the lock and using a snapshot from the current segment remain caller preconditions.

Revision advancement shares the caller's physical transaction. Concurrent writers following the root-lock protocol obtain consecutive committed coordinates within a group, and a confirmed rollback makes the pending coordinate available to the next writer. Different groups retain independent locks and sequences. Overflow, a missing or mismatched row and other persistence failures propagate to the transaction owner rather than being treated as an expected entity-version conflict. The caller must not commit an incomplete mutation or automatically retry an uncertain commit. Readiness and operation-specific lifecycle policy remain separate: an initialized closed root can support a permitted settlement or reopening, while archived roots remain read-only by business policy. Activation and membership projection do not allocate financial revisions.

The returned revision is pending until physical commit. Expense, Settlement and financial lifecycle operations use it once for their business change and its ChangeRecord in the same segment, as defined by the [Phase 4 mutation contract](../internal/integration/phase-4-foundation.md#mutation-authorization-and-failure-contracts). The root store does not enforce the business/journal correspondence by itself. PostgreSQL Integration tests exercise the guarded update and segment preconditions; real-commit E2E tests cover exhaustion, rollback and abstention, consecutive concurrent commits, independent roots and serialization with membership projection.

### Membership projection operations

Finance retains a source-versioned projection of organizational membership and activates its root when Group Management reports group creation. The operation-scoped `FinanceProjectionService` in `finance.internal.projection` applies both trusted Group-originated facts: **activation**, the effect of `GroupCreatedV1`, and **membership change**, the effect of any full-state member event, including the initial owner's addition at revision 1. Its inputs are Finance-owned immutable commands rather than Group event types; the commands require every field and a positive source revision, and represent the resulting membership as an explicit `ACTIVE` or `REMOVED` state. Finance's inbound event adapter maps events to these commands and is the only caller. The service performs no caller authorization and publishes nothing to other modules, and the actor projection is never an authorization source.

Each operation runs in **one transaction segment** that it owns. It first calls `ensureAndLock`, so a fact for an unknown group provisions the root, and the **root lock precedes every read or write of that group's actors**. Activation then opens a provisioning root through `activate` and leaves any other lifecycle state untouched. If the root was absent, the same segment inserts it as provisioning and opens it, so a creation fact that precedes the owner's membership commits an open root with zero actors. Membership change reads the actor, applies a pure per-actor transition policy and performs at most one actor write. It applies in every lifecycle state, because membership synchronization is organizational replication rather than a financial business operation. Neither operation changes `current_revision`, another group's rows or any lifecycle transition other than `provisioning → open`.

The policy compares the received fact only with the retained actor of the same `(group_id, user_id)`; no group-level watermark participates, so a higher revision of one actor never suppresses a lower revision of another:

| Retained actor | Received fact | Effect | Outcome | Segment |
| --- | --- | --- | --- | --- |
| absent | any revision and state | insert with the received state and revision | `INSERTED` | commit |
| present | greater revision | supersede state and revision | `SUPERSEDED` | commit |
| present | equal revision and state | none | `DUPLICATE` | abstain |
| present | equal revision, other state | none | `ConflictingMembershipFactException` | rolled back |
| present | lower revision | none | `STALE` | abstain |

An unknown removal therefore inserts a removed tombstone, and a later rejoin supersedes the same row. Duplicate and stale facts issue no `UPDATE`, so `updated_at` is unchanged. Likewise, activating a provisioning root reports `ACTIVATED` and commits, whereas activating a root that is already open, closed or archived reports `UNCHANGED` and abstains. All typed outcomes are successes: the fact is reflected in committed state, and the caller may acknowledge it. A same-revision fact with a different state violates the producer's contract. The service throws `ConflictingMembershipFactException`, carrying the group, user, revision and both states, from inside the segment, so the segment rolls back, the retained actor is never overwritten and a caller that does not handle the exception cannot acknowledge the fact. Recovery is an operator decision.

The internal `FinancialActorStore` port reads one actor, inserts an unknown actor and supersedes a retained one. Every method requires the group's root lock in the active segment; because that lock serializes all actor reads and writes of a group, the read takes no row lock of its own. Holding the lock is a **caller-enforced precondition**: the store neither acquires nor verifies it, and `JooqAccess` checks only that a segment is active, not which locks it holds. The projection service satisfies the precondition by calling `ensureAndLock` first. The jOOQ adapter's database guards detect specific persistence conflicts rather than lock ownership. Insert relies on the primary key and the foreign key to the root, so a duplicate actor or a missing root fails. Supersede requires the same identity and a strictly greater revision, and its `UPDATE` is a compare-and-set whose `WHERE` clause names the previously read state and revision; anything other than exactly one changed row fails with that translated state violation rather than a typed outcome. Because an actor's revision only increases, the compare-and-set rejects a write derived from an actor that another transaction has changed since it was read. A write without the root lock nevertheless succeeds when no such conflict exists, even while another transaction holds the lock, so it would break the serialization that root-lock holders rely on.

The service neither catches nor maps persistence and lock failures, and it never retries. Root and actor writes share the segment's physical transaction, so they commit or roll back together. A failure inside the segment, including a contradiction, rolls the segment back, and once that rollback is confirmed nothing of the attempt is committed, including a root it inserted. An exception alone does not prove that no change committed: a failed commit attempt can leave the outcome uncertain, a failure after commit propagates without reversing durable changes, and a failed finalization can surface in place of the original exception, which is then retained as suppressed, as [transaction completion](transactions.md#completion-and-failure-behavior) describes. In every case the operation returns no outcome, so the fact is not acknowledged. Because both operations are idempotent with respect to committed state, redelivery reprocesses the fact safely whether or not the failed attempt committed. The per-actor source revision and the root's lifecycle guard thereby replace a transactional inbox for these facts, as the [messaging design](../stack/messaging.md#consumption-and-idempotency) permits. Concurrent first observations of a group converge on one root through the provisioning insert, operations on the same group serialize on its root lock, and operations on different groups proceed independently. The [Phase 3 foundation](../internal/integration/phase-3-foundation.md#finance-provisioning-ordering-and-concurrency) owns the shared event and ordering contract that these operations implement.

Group events reach the operations through `GroupEventListener` in `finance.internal.events`, the only place where Group event types meet Finance commands. It maps each event to its command and dispatches exactly one operation per delivery, owns no transaction and neither catches nor retries. A returned outcome completes the publication, and an exception leaves it for recovery; the [messaging architecture](messaging.md#group-to-finance-membership-projection) lists the listener IDs and the contradiction procedure. Events of one group may be delivered concurrently on different executor threads and in any order; the root lock and the per-actor guard make that safe without consumer-side ordering. Groups that existed before the listeners are initialized once at deployment by a Flyway data migration, the only access between the two schemas. It inserts an open root for every group and an active actor at the group's current membership revision for every current member, skipping existing rows. It requires the previous backend to be stopped before the new one migrates, so every later membership change carries a higher revision.

### Expense history and change journal

The schema models expenses as immutable versions. A row in `finance.expenses` is identified by `(group_id, key, revision)`: the stable `key` names one expense across its lifetime, and each correction or deletion adds a new version under the same key with a new group-local revision instead of changing an earlier row. A deletion is a version with `deleted = true`. The unique key on `(group_id, revision)` gives every revision in a group at most one expense version. A version stores its payer, name, optional description, positive total in minor units and split strategy (`equal` or `fixed`).

`finance.allocations` holds the participant shares of one version under `(group_id, expense_key, expense_revision, participant_id)`. A share is a nonnegative amount; zero marks a participant without a cost share. `finance.change_records` is the group-local journal, keyed by `(group_id, revision)`. An expense entry references the expense version with the same revision and records `create`, `update` or `delete`. A group entry records a lifecycle change through `new_state`, which is `open`, `closed` or `archived` but never `provisioning`; it carries no expense reference and is always an `update`.

Every reference stays inside its group. Payers, participants and journal actors refer to `finance.actors` through `(group_id, user_id)`, and allocations and expense journal entries refer to `finance.expenses` through the full composite version key, so a user ID or expense key from another group never satisfies a reference. Foreign keys do not cascade, so history referenced by allocations or journal entries cannot be removed. The journal's expense reference uses `MATCH SIMPLE` and is therefore skipped for group entries. Two named checks restrict the subject, kind and payload combinations. Both are written as positive alternatives, and the payload check guards its nullable columns with explicit `IS NOT NULL` tests, so every invalid combination fails instead of evaluating to SQL `NULL`, which a `CHECK` would accept.

The schema enforces row-local and referential invariants only. Rules that span several rows are not enforced: at least one allocation per version, shares summing to the total, exactly one journal entry per version with `delete` exactly for deleted versions, the key lifecycle and the allocation of revisions. The database accepts rows that violate these rules; the [Phase 4 foundation](../internal/integration/phase-4-foundation.md) assigns them to the shared write operation under the Finance root lock.

That operation is `FinancialHistoryStore`, the only writer of the three tables. A caller must lock the root, check its business rules, allocate one revision with `advanceRevision` and then append one typed change at that revision. For an expense change a single `append` call writes the complete version, all its shares and exactly one journal entry; in one read before the inserts, the store rejects a change whose group or revision differs from the passed snapshot or from the stored root revision, but this coordinate check cannot prove the snapshot was allocated in the current segment or that the caller holds the root lock. Those remain caller preconditions. The journal primary key rejects occupied group revisions across subjects. The store also enforces the key lifecycle: `create` needs a new key, `update` and `delete` need a live latest version, and a deleted key is never reused. The version and change values guarantee at least one share, distinct participants, shares summing to the positive total and `delete` exactly for a deleted version. Allocations are inserted in bounded statements, so any share count stays below PostgreSQL's bind parameter limit. The latest version of a key, including a deletion, is projected with its allocations in a single statement after the root lock, using a jOOQ multiset and the generated inverse composite foreign-key path; stored names and descriptions are returned as stored, without re-validating them against the current input policy. The store participates in the caller's segment and never commits, retries or advances a revision, so confirmed rollback before commit leaves no newly committed version, allocation, journal entry or revision increment. A failed commit may be uncertain and a failure after commit cannot reverse durable changes; see [transaction completion](transactions.md#completion-and-failure-behavior). New expense logical keys are UUIDv7 values generated by the application before append, using `shared::identifiers`. The journal change type is sealed by subject, so Settlement and lifecycle changes extend the same writer instead of adding another.

## Verification boundary

The backend's [test architecture](tests.md) separates database-free Unit tests, PostgreSQL Integration tests with rollback-only physical transactions, and E2E tests using independently provisioned databases for real commits. PostgreSQL tests exercise the migration/role setup, guarded jOOQ/JPA access, transaction visibility and failure behavior. Rollback-isolated tests cannot establish durable commit behavior; E2E tests cover that boundary.

Group Management's Integration tests cover its schema constraints, registry and read projections; E2E tests exercise concurrent metadata replacement and the lock ordering of a replacement against a concurrent role change. Finance schema tests exercise the required column, type, key, trigger and privilege contracts without constraining unrelated additive schema changes. The expense history schema tests additionally cover same-group references, uniqueness, domain boundaries, every subject, kind and payload combination of the journal, the absence of cascading deletes, the append-only runtime privileges and the upgrade from the previous schema. The shared history store is covered by Unit tests of the version invariants, Integration tests of mapping, latest-version reads, key lifecycle, snapshot checks, bounded allocation inserts and missing segments, and E2E tests proving that a version, its shares, its journal entry and the revision increment commit together or not at all, including rollback of partial writes after an occupied journal coordinate across subjects. Unit tests establish the readiness rule, the membership transition policy, command validation and the projection service's segment protocol against recording fakes. Finance store Integration tests cover the root and actor ports, activation, state mapping and the compare-and-set guard within an active segment. Real-commit E2E tests exercise concurrent first inserts, root locking, rollback, independent groups and lock failure propagation, and the projection operations' activation and membership synchronization in every lifecycle state, every delivery order of an add-remove-add sequence, per-actor ordering, contradiction, rollback of a failed segment, concurrent first observation, same-actor races on the root lock, a higher revision committed with an earlier `updated_at` than the lower revision it supersedes, and independence of other groups. Group → Finance delivery E2E tests run the real Group services, publication registry, executor and listeners: the membership revision committed with each change, atomic publication and rollback, either delivery order of the creation facts, harmless redelivery, retained publications for consumer failures, contradictions and lost completions, their recovery by resubmission, and the backfill of pre-existing groups. The [persistence stack design](../stack/persistence.md) describes the wider feature contracts.

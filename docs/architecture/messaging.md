# Cross-context event messaging

ShareWise propagates business facts between bounded contexts as durable, asynchronous application events. A producer records an event in the same database transaction as the state change it describes; consumers react later in their own transactions. The guarantee is **at-least-once delivery with idempotent effects**: a committed fact is never lost, a rolled-back one is never delivered, and a consumer may see the same fact more than once. The [messaging design](../stack/messaging.md) explains the target model beyond what is implemented here, including consumer inboxes and broker externalization; this document describes the system as it runs.

## Publication registry

Delivery is built on Spring Modulith's JDBC Event Publication Registry. When an operation publishes an event, the registry writes one row per registered transactional listener into `messaging.event_publication` within the producer's current transaction. Producer rollback therefore discards the business change and its delivery obligations together, and a committed change always leaves recoverable publications behind. The registry rows track delivery, not business history: they are shared infrastructure owned by no bounded context.

Flyway owns the registry's physical schema like every other table. The `messaging` schema and the framework's PostgreSQL table are created by a platform migration, framework schema initialization is disabled, and the runtime role receives only DML privileges (see the [persistence architecture](persistence.md)). Payloads are serialized as JSON together with the event's fully qualified class name and the listener's ID, which makes both part of the persisted contract. Producer-owned event records reside in the IAM and Group client libraries so consumers can deserialize them without depending on the producer implementation. Their package names and the listeners' persisted identities remain stable across artifact boundaries. The modulith host selects the shared publication and recovery infrastructure and the participating listeners; no broker transport is required.

The registry runs in **`DELETE` completion mode**: a successfully processed publication is removed. An empty table therefore means that every recorded obligation has been delivered, and the rows that remain are exactly the outstanding or failed ones.

## Delivery to consumers

A consumer is a thin ingress adapter annotated with `@Async` and `@TransactionalEventListener` and an explicit, stable listener ID. After the producer commits, the listener runs on Spring Boot's bounded application task executor (four threads, a bounded queue, thread prefix `sharewise-async-`). It owns no transaction itself. It dispatches the consuming context's application operation through an event-side `OperationDispatcher` without caller identity, and that operation commits through its own [`Transactions`](transactions.md) segment.

Completion follows the consumer's outcome. When the operation returns normally, Spring Modulith's completion interceptor marks the publication complete in a separate transaction after the listener method has returned, which is after the consumer's commit. When the operation throws, including a failed or deferred-constraint commit, the publication stays and is marked `FAILED`. Because completion is a separate step, a crash between the consumer's commit and the completion can redeliver a fact the consumer has already applied. Every consumer is therefore idempotent, either through a natural invariant of its data or through an inbox.

Shutdown awaits the executor's termination for up to thirty seconds, but the persistence resources can close before an in-flight delivery finishes. That delivery then fails and its publication stays incomplete, so restart republication delivers it again: a shutdown never loses a fact, although it is not clean.

## Recovery

Three mechanisms bring outstanding publications to completion without manual work:

- **Restart republication.** On startup the registry republishes every incomplete publication. This assumes a single backend instance; several instances would deliver the same rows concurrently.
- **Staleness detection.** A scheduled check marks publications as `FAILED` when they remain `PUBLISHED`, `PROCESSING` or `RESUBMITTED` for longer than ten minutes, so a delivery lost with a crashed thread becomes visible and retryable. The period counts from the publication date. A completion that fails after the consumer committed is not handled as a listener failure and leaves the publication `PROCESSING`. Such a fact is therefore redelivered only after the staleness period and the resubmission backoff, and the idempotent consumer then abstains.
- **Scheduled resubmission.** `FailedPublicationResubmitter` resubmits `FAILED` publications every minute with exponential backoff per publication, from one to thirty minutes.

The resubmitter runs on the scheduler thread outside any business transaction and touches no business data. Each registry access it triggers is a short framework-managed transaction. The registry claims a publication for resubmission with a conditional `UPDATE` that succeeds only while the row is not yet `RESUBMITTED`, so concurrent runs never deliver the same row twice. The listener then runs asynchronously and opens its own operation scope and transaction exactly as during first delivery. Per run, the framework reads up to fifty of the oldest failed rows, and the filter accepts at most four that are due. The backoff check deliberately avoids deserializing payloads, so one incompatible event cannot block the others.

Publications are **never abandoned automatically**. The abandon threshold is disabled and no `AbandonPolicy` exists, because in `DELETE` mode abandoning a publication would delete it. A publication that keeps failing stays in the table, is retried at most every thirty minutes and remains visible to operators. The [development guide](../development.md#inspect-and-resubmit-event-publications) shows how to inspect it.

## Event contracts

A published event is a versioned, immutable record in the producing context's `events` named interface, for example `identity::events`. It carries a random event ID, the identifiers a consumer needs and an occurrence timestamp, but no credentials or personal data beyond those identifiers. The event ID identifies one publication across retries. Consumers that rely on a natural idempotency invariant do not need it, and nothing indexes it, so it is a random UUID rather than a time-ordered one.

Persisted payloads are deserialized strictly: unknown properties fail and record components are required. Adding, removing or renaming a field is therefore a new event version, not an in-place change. Renaming or moving an event class, or renaming or removing a listener ID, first requires draining its outstanding publications. Rows for a listener that no longer exists are never completed; an operator deletes them explicitly as the migration role after confirming that their effect is not needed.

The registry timestamps publications with an unqualified default `Clock` bean if one exists and otherwise with the system UTC clock. Module clocks such as IAM's and Group's are qualifier-only beans, so production uses the system clock and several modules can define clocks without making that lookup ambiguous. A test that defines a default or primary fixed clock also fixes the registry's notion of "now", so tests that depend on resubmission age their rows explicitly.

## IAM to Group user projection

The first integration keeps Group Management's local user registry in step with IAM. Registration publishes `UserRegisteredV1(eventId, userId, occurredAt)` on its commit path, inside the registration transaction. Group's listener `groups.iam-user-projection.v1` dispatches `IamUserProjectionService`, which inserts the user ID into `groups.users` with `INSERT … ON CONFLICT DO NOTHING`. Duplicate and concurrent deliveries therefore have the same effect as one, and Group needs no inbox.

A Group write that needs a missing membership subject can also provision the user through [authoritative reconciliation](persistence.md#missing-caller-projection-reconciliation). Both paths use the same insert-only registry primitive and primary key, so either can win a race and the other completes without overwriting state. A competing uncommitted insertion is resolved by PostgreSQL's uniqueness enforcement. Once a write has observed a definite miss, a concurrent event does not replace its required IAM eligibility decision or override denial or unavailability. Synchronous provisioning does not acknowledge the outstanding publication; later delivery still completes normally. Permanent account deletion and protection against late registration resurrecting deleted users require a separate lifecycle policy; the current insert-only projection does not represent deletion.

Accounts created before the listener existed are copied once by the bootstrap data migration `platform/V202611281010__platform_bootstrap_group_users_from_identity.sql`, applied while the application is stopped. This deployment-time migration is the only place where one context's data is read for another; at runtime, Group never reads IAM tables.

## Group to Finance membership projection

The second integration keeps Finance's group roots and actors in step with Group membership. Group Management publishes three events through its `groups::events` named interface: `GroupCreatedV1(eventId, groupId, occurredAt)`, and `GroupMemberAddedV1` and `GroupMemberRemovedV1`, both with `(eventId, groupId, userId, membershipRevision, occurredAt)`. Group creation publishes the creation fact and the creator's added fact at revision 1. A committed join publishes an added fact, and a committed leave or removal a removed fact, each carrying the group's membership revision committed with the change. Role changes and rejected operations publish nothing. The services publish inside the mutation's own segment, so the Group change, its revision and the delivery obligation commit or roll back together, as [Group persistence](persistence.md#group-persistence) describes. The event type is the user's resulting membership state, the revision is the only ordering authority and `occurredAt` is metadata. Payloads omit group names, roles and membership row IDs, which the registry would otherwise retain.

Finance consumes the events with one listener per event type, so each registry row maps to exactly one handler:

| Event | Listener ID | Finance operation |
| --- | --- | --- |
| `GroupCreatedV1` | `finance.group-activation.v1` | activate the group root |
| `GroupMemberAddedV1` | `finance.membership-added.v1` | apply the membership change as active |
| `GroupMemberRemovedV1` | `finance.membership-removed.v1` | apply the membership change as removed |

Each listener dispatches one operation of `FinanceProjectionService` without caller identity, and the operation owns its transaction. Every returned outcome completes the publication, including the abstaining `UNCHANGED`, because Finance has nothing left to apply. Every exception leaves the publication incomplete for recovery. The root lock and the per-actor source-revision guard make duplicate, delayed and reordered delivery harmless, so Finance needs no inbox, as the [membership projection operations](persistence.md#membership-projection-operations) describe.

Groups and current members that existed before the listeners are initialized once by the data migration `platform/V202611281110__platform_bootstrap_finance_from_groups.sql`, applied while the application is stopped. It creates open roots at financial revision zero and active actors at each group's current membership revision.

Group Management assigns exactly one membership state to each revision, and Finance relies on that guarantee: a fact whose revision is not newer than the retained actor's changes nothing and completes its publication as `UNCHANGED`. An equal revision with a different state can only come from a Group producer defect. Finance then keeps the state it applied first, logs one `WARN` diagnostic per observation that names the group, user, revision, retained state and received state, and completes the publication like any other unchanged fact. Nothing is retried. The registry shows nothing afterwards, so the log entry is the only signal. Correcting the producer prevents recurrence but does not repair an actor that already differs: Finance may retain the wrong state until a newer fact for that user arrives, and no recovery procedure exists.

## Verification

PostgreSQL-backed E2E tests establish the guarantees above. They cover publication atomicity with the producer transaction, completion after a successful consumer commit, retention after consumer failures and failed commits, staleness and resubmission, and idempotent projection under duplicate and racing delivery. For the Group → Finance projection they also cover every delivery order of creation and membership facts, stale and repeated facts, completion of same-revision facts with different states, a lost completion and the backfill of pre-existing groups. On the producer side they establish that concurrent membership changes commit distinct consecutive revisions with one matching fact each, and that a change whose commit fails leaves neither. Database-free component tests exclude the registry auto-configuration together with the other database auto-configurations. Restart republication is verified manually on the production-style Compose stack, because the test harness cannot restart an application context against the same database.

# P9.3a/b - Broker publication and Groups broker consumer

**Status:** Proposed for human review (H0). Not approved for implementation. **Scope:** [P9.3a and P9.3b](../backlog.md#p93---broker-backed-integration). **Plan:** [Implementation plan](plan.md).

Today IAM and Group Management deliver their integration facts in-process: the Spring Modulith Event Publication Registry records a delivery obligation per local listener, and `@Async @TransactionalEventListener`s invoke the consumers. The [Phase 9 foundation](../../integration/phase-9-foundation.md#broker-integration-and-recovery) replaces this with RabbitMQ so that producers and consumers can later run as separate services.

**P9.3a** owns the producer side and the shared broker contract: transactional publication of the four V1 facts to RabbitMQ, the wire format, exchanges, subscription queues, retry and dead-letter destinations, broker identities and the topology readiness gate. **P9.3b** owns the first broker consumer: Group Management consumes IAM registration facts through its existing user projection and retires its local listener once the broker path is verified. The Finance side (P9.3c) and the Messaging Gateway (P9.6b) build on the contract defined here.

## Starting point

| Area | Current implementation |
| --- | --- |
| Facts | `UserRegisteredV1` (`iam-client`), `GroupCreatedV1`, `GroupMemberAddedV1`, `GroupMemberRemovedV1` (`groups-client`). Java records with `eventId`, `occurredAt` and the fields listed in D2. `membershipRevision` is a Java `long`, at least 1. |
| Producers | `SpringUserEventPublisher` (IAM) and `SpringGroupEventPublisher` (Groups) publish inside the producer's `Transactions` boundary. |
| Registry | Spring Modulith 2.2 JDBC registry in schema `messaging`, `completion-mode=delete`, restart republication, staleness detection after ten minutes and `FailedPublicationResubmitter` with per-publication backoff from one to thirty minutes. Publications are never abandoned (see [messaging architecture](../../../architecture/messaging.md)). |
| Local listeners | `groups.iam-user-projection.v1` (`IamUserEventListener`), `finance.group-activation.v1`, `finance.membership-added.v1`, `finance.membership-removed.v1` (`GroupEventListener`). |
| Groups projection | `IamUserProjectionService.project(UserRegisteredV1)`: operation-scoped, durable unique-user insertion; a duplicate is a successful no-op. Local-miss reconciliation inserts through the same path. |
| Broker | None. No RabbitMQ in Compose, k3d or the tests. |

## Dependencies

| Dependency | Status at H0 | Needed for |
| --- | --- | --- |
| P9.1c local k3d cluster | Merged | RabbitMQ deployment in k3d |
| P9.2b5 internal TLS / PKI | Not started | AMQPS in deployed profiles (D7). Plaintext stays limited to local development and tests. |
| P9.4b CD/GitOps | Not started | Ordering of the topology check before producer rollout in K3s (D5) |
| P9.3c Finance projection ingress | Proposed on `task/p9.3c-finance-projection-ingress` | Retirement of the local Finance listeners (not part of P9.3a/b) |
| P9.6b Finance Messaging Gateway | Proposed on `task/p9.6-finance-gateways` | Consumer of `finance.group-projection`; uses D2 to D4 |

## Architectural solution

### D1 - Registry-backed AMQP externalization with a confirm-aware transport

Spring Modulith's event externalization is evaluated first, as the backlog requires. It reuses what already works: the publication obligation is written in the producer transaction, outstanding rows survive crashes, and the existing staleness check and `FailedPublicationResubmitter` retry them without automatic abandonment.

The default AMQP externalizer is not enough on its own, because a successful `convertAndSend` does not prove durable acceptance **and routing**. ShareWise therefore registers its own registry-backed listener `BrokerFactExternalizer` (listener ID `sharewise.broker-fact-publication.v1`) with Modulith's externalization configuration and its own `EventExternalizationTransport`, whose future decides completion (Spring Modulith 2.2: the registry's completion interceptor marks the publication completed when the future succeeds and failed when it fails):

- `RabbitTemplate` with `publisher-confirm-type=correlated`, `publisher-returns=true` and `mandatory=true`.
- The future completes successfully only after a positive publisher confirm **and** no return for that message. A negative confirm, a return (unroutable), a closed channel or a confirm timeout (10 s) completes it exceptionally.
- An exceptional completion leaves the publication incomplete. It is retried by the existing recovery path; nothing is discarded.
- Messages are persistent (`delivery_mode=2`).
- The listener only hands the fact to the transport and returns its future. Sending runs on the transport's own bounded executor (a full queue fails the attempt), so neither the committing request thread nor Spring's shared application task executor waits for a connection or a blocked broker. One timeout (connection 5 s plus confirm 10 s) covers sending and confirm, and the future completes on a second small executor rather than on an AMQP connection thread.
- Externalized publications get their own resubmission budget: every 10 s, up to 100 due `FAILED` publications, backoff from 10 s to at most one minute, instead of the local listeners' four rows per minute. It selects among all incomplete publications rather than a window of the oldest failures, so old local failures cannot starve broker publication. A backlog after an outage or a closed gate therefore drains within minutes; no separate trigger is needed. Conversely, while a large broker backlog is older than local failures, the local resubmitter's window may be filled with it; that delay ends when the backlog has drained.
- `sharewise.messaging.broker.enabled` states whether a deployment has a broker at all. Only then is the externalizer registered; deployments and tests without RabbitMQ keep in-process delivery only. In a deployment with a broker, the externalizer is always registered and the gate below decides whether to send.

The Spring Modulith 2.2 sources confirm the required behavior (OQ-1, OQ-4); P93A-T01 to T05 and T10 prove it against a real broker.

**Publication gate.** The externalizer is always registered, so every committed fact gets its broker obligation. A closed gate (`sharewise.messaging.broker.publication-enabled=false`, the default) makes the transport fail the future without sending. Obligations then accumulate and are delivered once the gate opens. Removing the externalizer instead would silently skip obligations for facts committed in the meantime.

**Concurrent relays.** Several instances may resubmit the same obligation. The registry's conditional claim avoids most duplicates; any remaining duplicate publication is allowed, because `message_id` stays stable and all consumers are idempotent.

### D2 - Wire contract (answers P9.6b OQ-1)

Each fact is one AMQP message.

| Element | Value |
| --- | --- |
| `type` property | Logical type: `iam.user-registered.v1`, `groups.group-created.v1`, `groups.member-added.v1`, `groups.member-removed.v1` |
| `message_id` property | The fact's `eventId` (canonical lowercase UUID) |
| `content_type` property | `application/json` |
| `delivery_mode` property | `2` (persistent) |
| `app_id` property | Producer: `sharewise-iam` or `sharewise-groups` (diagnostic) |
| `user_id` property | Broker identity of the publisher; RabbitMQ rejects a value that does not match the authenticated user |
| Routing key | The logical type |
| Body | UTF-8 encoded JSON object with exactly the record's fields |

| Logical type | Body fields |
| --- | --- |
| `iam.user-registered.v1` | `eventId`, `userId`, `occurredAt` |
| `groups.group-created.v1` | `eventId`, `groupId`, `occurredAt` |
| `groups.member-added.v1` | `eventId`, `groupId`, `userId`, `membershipRevision`, `occurredAt` |
| `groups.member-removed.v1` | `eventId`, `groupId`, `userId`, `membershipRevision`, `occurredAt` |

Rules:

- `membershipRevision` is a **JSON integer** in `[1, 2^63-1]`, written and read losslessly as a 64-bit value. This matches the P9.3c contract. No string, fraction or exponent notation.
- UUIDs are canonical lowercase strings; `occurredAt` is an ISO-8601 UTC instant. It is diagnostic only, never ordering authority.
- No `__TypeId__` header, no Java class names, no polymorphic deserialization. Encoding and decoding use one explicit codec per logical type, located next to the records in `iam-client` and `groups-client`, so consumers reuse it.
- Decoders reject unknown fields, missing fields, scalar coercion, a `type` they do not support and bodies larger than 4 KiB. When `message_id` is present, it must equal the body's `eventId`.
- D2 is the normative contract. A shared set of golden test vectors (valid and invalid messages) lives in the repository; the P9.3a codec and P9.6b's decoder both run them.
- Group Management produces UUIDv7 `groupId`s, so consumers may check that (P9.6b does).
- Spring AMQP adds its own correlation headers (`spring_listener_return_correlation`, `spring_returned_message_correlation`) to published messages. Consumers ignore unknown headers; only Java type headers are rejected.
- A breaking change introduces a new logical type (`.v2`); both can run side by side.

### D3 - Topology and delayed recovery (answers P9.6b OQ-2)

All resources live in vhost `sharewise` and are durable. Subscription, retry and dead-letter queues are **quorum queues**.

**Producer exchanges** (topic): `sharewise.iam.events` and `sharewise.groups.events`. Publishers know only their own exchange and the routing key, never queue names.

**Subscriptions:**

| Queue | Bound to | Binding keys | Consumer |
| --- | --- | --- | --- |
| `groups.iam-user-projection` | `sharewise.iam.events` | `iam.user-registered.v1` | Groups (P9.3b) |
| `finance.group-projection` | `sharewise.groups.events` | `groups.group-created.v1`, `groups.member-added.v1`, `groups.member-removed.v1` | Finance Messaging Gateway (P9.6b) |

Finance has one logical subscription, independent of the shard count.

**Delayed retry via broker dead-lettering.** For each subscription queue `S`:

```mermaid
flowchart LR
    X[Producer exchange] --> S[S]
    S -->|nack requeue=false, delivery limit| RX[sharewise.retry]
    RX --> SR[S.retry, TTL 30 s]
    SR -->|TTL expired| RD[sharewise.redeliver]
    RD --> S
    S -.->|consumer: confirmed publish, then ack| DX[sharewise.dead-letter]
    DX --> SD[S.dead-letter]
    SD -.->|operator replay| RD
```

| Resource | Type | Arguments |
| --- | --- | --- |
| `S` | quorum, bound to its producer exchange (table above) **and** to `sharewise.redeliver` with key `S` | `x-dead-letter-exchange=sharewise.retry`, `x-dead-letter-routing-key=S`, `x-dead-letter-strategy=at-least-once`, `x-overflow=reject-publish`, `x-delivery-limit=-1` (unlimited) |
| `S.retry` | quorum, bound to `sharewise.retry` with key `S` | `x-message-ttl=30000`, `x-dead-letter-exchange=sharewise.redeliver`, `x-dead-letter-routing-key=S`, `x-dead-letter-strategy=at-least-once`, `x-overflow=reject-publish`, `x-delivery-limit=-1` |
| `S.dead-letter` | quorum, bound to `sharewise.dead-letter` with key `S` | `x-delivery-limit=-1`, no TTL (RabbitMQ 4 would otherwise discard a message returned more than 20 times, e.g. by repeated inspection) |
| `sharewise.retry`, `sharewise.redeliver`, `sharewise.dead-letter` | topic exchanges | none |

- **Transient failure:** the consumer calls `basicNack(requeue=false)`. The broker moves the message into `S.retry` with at-least-once dead-lettering; after 30 s it returns to `S`. Properties and body stay unchanged. There is no immediate requeue loop.
- **Delivery limit disabled:** RabbitMQ drops a dead-lettered message whose cycle contains no rejection, so a delivery-limit dead-letter `S` → `S.retry` → `S` would be lost. `S` therefore has no delivery limit. A consumer crash or a channel closed before the nack arrives makes the broker requeue the message to `S` immediately; that is a crash, not a retry loop, and the bounded consumer concurrency limits it.
- **Permanent failure** (undecodable, unsupported type, or a consumer-defined permanent outcome such as P9.6b's `DeadLetter`): the consumer publishes the message to `sharewise.dead-letter` with routing key `S`, mandatory and confirmed, and only then acks the original. It keeps `message_id`, `type`, `app_id`, `content_type` and the body bytes; it drops `user_id` (RabbitMQ would reject a foreign value) and records it in the header `x-original-user-id`. The transfer uses a separate publishing channel, so a channel error cannot requeue the consumer's in-flight deliveries. If the transfer is not confirmed, the consumer nacks with `requeue=false`, so the message goes to retry. P9.6b D5/INV-3 should use the same wording.
- **Retention:** no TTL and no length limit on `S` or `S.dead-letter`. Outstanding messages are never expired automatically. Retry frequency is bounded by the fixed 30 s delay.
- **Replay:** `deploy/rabbitmq/broker.py replay --queue S` starts a one-off dynamic shovel from `S.dead-letter` to `sharewise.redeliver` with key `S` (`ack-mode=on-confirm`, `src-predeclared`, `src-delete-after=queue-length`). A message leaves the dead-letter queue only after its republication is confirmed. Creating the shovel needs the administrator (shovel parameters require the policymaker or administrator tag); the shovel itself connects with the `sharewise-operator` credentials, which need no configure permission. Dead-lettered messages already carry no `user_id` (transfer rule above), so the shovel republishes them unchanged. The broker therefore runs the `rabbitmq_shovel` and `rabbitmq_shovel_management` plugins.

A fixed delay is deliberately simple. Exponential backoff over several TTL queues can be added later without changing the consumer contract.

### D4 - Provisioning and least-privilege identities

Topology, identities and permissions are declared in the versioned file `deploy/rabbitmq/topology.json` and rendered by `deploy/rabbitmq/broker.py render` into definitions that RabbitMQ imports on boot (D5). `broker.py apply` remains the way to apply the same file through the management API with administrator credentials. No runtime client declares or changes topology. Identity passwords come from mounted secret files, never from the repository. Tests apply the same file to a disposable vhost.

| Identity | configure | write | read | Notes |
| --- | --- | --- | --- | --- |
| `sharewise-admin` | `.*` | `.*` | `.*` | Provisioning and diagnosis only; never used by applications |
| `iam-publisher` | none | `^sharewise\.iam\.events$` | none | Topic permission: routing keys `^iam\.` |
| `groups-publisher` | none | `^sharewise\.groups\.events$` | none | Topic permission: routing keys `^groups\.` |
| `groups-iam-consumer` | none | `^sharewise\.dead-letter$` | `^groups\.iam-user-projection$` | Topic permission on `sharewise.dead-letter`: key `^groups\.iam-user-projection$` |
| `finance-messaging-gateway` | none | `^sharewise\.dead-letter$` | `^finance\.group-projection$` | Topic permission on `sharewise.dead-letter`: key `^finance\.group-projection$` |
| `sharewise-operator` | none | `^sharewise\.redeliver$` | `\.dead-letter$` | Replay shovel credentials only; not mounted into any application |
| `topology-check` | none | none | none | `monitoring` tag; reads the management HTTP API |

- "none" is the empty pattern `^$`. None of the write patterns matches the default exchange (`""` / `amq.default`), so publishing through the default exchange is denied.
- Runtime clients therefore cannot publish facts on another authority's behalf, cannot publish to retry or redeliver exchanges, and cannot change topology.
- In the transitional modulith, IAM and Groups run in one process. Each adapter still uses its own `ConnectionFactory` with its own identity. Isolation is limited by co-location, as the foundation accepts.

### D5 - Topology readiness gate

The publisher must not learn subscriber names, so the topology check runs on the deployment side:

- `deploy/rabbitmq/broker.py check`, run as `topology-check`, reads the expected exchanges, queues and bindings from `topology.json` and compares them with the broker's management API (`/api/exchanges`, `/api/queues`, `/api/bindings`). It succeeds only if **every** expected binding exists. Another queue matching the same routing key does not count, which is the case publisher confirms cannot detect.
- **Compose and rehearsal:** the backend `depends_on` the check with `condition: service_completed_successfully`, and the check sets nothing else. Publication is enabled in the backend's configuration for these stacks.
- **k3d/K3s (declarative, implemented in the infrastructure component `cluster/components/broker`):** the broker owns its topology. An init container of the RabbitMQ pod runs `broker.py render`, which writes the definitions (vhost, exchanges, queues, bindings, the administrator and every identity with permissions; passwords only as salted SHA-256 hashes) from `topology.json` and the Secrets to an in-memory volume. RabbitMQ imports them on every boot (`definitions.local.path`), so a running broker has the complete topology from the start and no deployment step needs administrator credentials. The backend is a plain AMQP client: no init container, no Secret beyond its own three passwords, only port 5672. Publication is enabled in its configuration; while the broker is not ready yet, publications fail and are resubmitted (INV-3). `broker.py check` remains the operator verification. This replaces the earlier init container that ran `apply` and `check` in the backend pod (team decision, 28.12.2026). The readiness gate moves into the broker: every binding comes from the same definitions file, so a missing binding means a failed import, and a failed import must stop the broker's boot (to be verified with a broken definitions file, see the plan). A binding added by hand outside the definitions is the remaining case that neither publisher confirms nor this design detects; `broker.py check` and the operations table cover it.
- **Reset or topology change:** a changed `topology.json` changes the hashed ConfigMap and restarts the RabbitMQ pod, which imports the new definitions: missing exchanges, queues and bindings are created, users, permissions and vhosts are updated, but existing exchanges and queues keep their arguments and nothing is deleted. A changed queue argument or a removed object therefore needs an operator (drain, delete and recreate, or a policy). Passwords take effect after a restart of the RabbitMQ pod and then the backend, so a rotation is always followed by both restarts at once. Obligations committed in the meantime wait in the registry.

### D6 - Groups broker consumer (P9.3b)

- `IamUserBrokerConsumer` in `groups.internal.events`: a thin ingress adapter on a `DirectMessageListenerContainer` for `groups.iam-user-projection`, manual acknowledgment, prefetch 10, one consumer, own `ConnectionFactory` (`groups-iam-consumer`), active only with `sharewise.messaging.broker.enabled=true`. The container declares no topology, is not channel-transacted, does not wrap the operation in a transaction, and keeps retrying while the broker or queue is unavailable. The local listener is switched with `sharewise.groups.iam-user-projection.local-listener.enabled` (default `true`).
- It decodes strictly with the `iam-client` codec (D2) and dispatches through `OperationIngressDispatcher` to `IamUserProjectionService.project(event)`, the same operation as the local listener. Unique-user insertion stays the idempotency mechanism; no inbox.
- **Outcomes:**

| Outcome | Action |
| --- | --- |
| Operation returned: user inserted and committed, or already present (no-op) | `basicAck` |
| Decode failure, unsupported type, `message_id` mismatch | Confirmed publish to `sharewise.dead-letter`, then `basicAck` (D3) |
| Any exception from the operation, including database unavailable or commit failure | `basicNack(requeue=false)`: delayed retry (D3) |

- The ack happens only after `project` has returned, i.e. after the physical commit or confirmed no-op. If the ack is lost, the broker redelivers and the unique insertion abstains.
- Local-miss reconciliation is unchanged and keeps using the same insertion.

**Transition and retirement of `groups.iam-user-projection.v1`:**

1. **Overlap:** both paths active. Both call the same operation, so any interleaving converges on one row.
2. **Verify:** the broker path passes P93B-T01 to T07 and a deployed smoke test (register a user, check the Groups projection with the local listener disabled by configuration).
3. **Stop new local rows:** ship a release in which the local listener bean is disabled by configuration. Modulith then records no new rows for `groups.iam-user-projection.v1`; every new fact still has its broker obligation (D1). During a rolling update, old instances may still create rows; they drain in the next step.
4. **Drain:** wait until no incomplete row for `groups.iam-user-projection.v1` remains (SQL check in the runbook). An instance with the local listener disabled cannot deliver these rows itself (Spring Modulith logs that the listener is not found and leaves them failed), so the drain runs while at least one instance still has it enabled, or the rows are handled by the reviewed migration below. Rows that cannot complete are removed only by a reviewed migration after broker delivery is verified, or by a reviewed coherent reset.
5. **Retire:** delete the listener class and its tests that are now obsolete; the broker path remains.

The same rule (disable, drain to zero, then delete) answers P9.3c OQ-3 for the Finance listeners.

### D7 - Deployment and local development

- RabbitMQ 4.x with the management plugin, image pinned by digest, persistent volume for the quorum queue data.
- **k3d/K3s:** one RabbitMQ StatefulSet with the shovel plugins; it imports the definitions rendered from `topology.json` and the Secrets on every boot (D5).
- **Compose:** RabbitMQ is added to the development and rehearsal stacks. The frozen live university Compose instance (P9.2b1) is not changed by P9.3a; see OQ-2.
- **TLS:** the client configuration supports AMQPS with Spring Boot SSL bundles. Deployed profiles switch to AMQPS when P9.2b5 provides the internal CA. Until then, plaintext is limited to local development, tests and the k3d cluster network.
- **Observability:** the management API and the Prometheus plugin expose queue depth, messages in `S.retry` and `S.dead-letter`, and consumer counts. The registry continues to expose outstanding publications and their age. Dashboards and alerts belong to P9.4c.

## Invariants

- **INV-1 (Atomic intent):** A committed business change always has an outstanding or completed broker obligation; a rolled-back change has none.
- **INV-2 (Confirmed routing):** A publication completes only after a positive confirm with no return. Otherwise it stays outstanding.
- **INV-3 (No loss window):** Broker outage, a closed gate, unroutable publication, consumer failure or a lost ack delay a fact; nothing expires or is discarded automatically.
- **INV-4 (Stable identity):** Every republication, retry, dead-letter transfer and replay keeps `message_id`, `type`, `app_id`, `content_type` and body bytes; only `user_id` is replaced by `x-original-user-id` on consumer or operator republication.
- **INV-5 (Ack after effect):** A consumer acks only after a physical commit, a confirmed no-op or a confirmed dead-letter transfer.
- **INV-6 (Least privilege):** Runtime identities cannot configure topology, use the default exchange, publish on another producer's exchange or routing keys, or publish to retry/redeliver.
- **INV-7 (Topology before publication):** Publishers can connect only to a broker that has imported every expected binding: RabbitMQ opens its client listeners only after the definitions import, and a failed import stops its boot (D5). A binding removed by hand afterwards is detected by `broker.py check`, not by publication.
- **INV-8 (No lost obligations at retirement):** A local listener is removed only after its registry rows are drained or a reviewed coherent reset is applied.

## Acceptance criteria and test cases

E2E tests use PostgreSQL and a real RabbitMQ (dev-container or CI service) with the production `topology.json`, applied to one disposable vhost per test.

| ID | Setup | Action | Expected outcome | Verification |
| --- | --- | --- | --- | --- |
| P93A-T01 | Broker and topology up. | Register a user, create a group and join it (`groups.member-removed.v1` is covered by the codec and golden vectors). | One message per fact on the right queue with the D2 properties and body; publication row completed. | E2E |
| P93A-T02 | Producer operation that fails or rolls back after publishing. | Execute. | No registry row, no message. | E2E |
| P93A-T03 | Publication refused (the publisher's write permission revoked, as the shared test broker cannot be stopped). | Commit facts, restore the permission, wait for resubmission. | Facts stay outstanding while refused and are delivered afterwards with the original `message_id`. A real broker stop is part of the k3d smoke (Phase C2). | E2E |
| P93A-T04 | Binding for `finance.group-projection` removed. | Publish a Group fact. | Return received; publication stays outstanding; delivered after the binding is restored. | E2E |
| P93A-T05 | Negative confirm or confirm timeout (test transport, or a test-only queue with `x-max-length` and `reject-publish`). | Publish. | Publication stays outstanding and is retried. | Component + E2E |
| P93A-T06 | Messages in quorum queues. | Restart the broker container. | Messages survive and are delivered. | E2E |
| P93A-T07 | Each runtime identity. | Publish to the default exchange, another producer's exchange, a foreign routing key, `sharewise.retry`, `sharewise.redeliver`; declare a queue; set a false `user_id`. | Every attempt is denied by the broker; no message reaches a subscription queue. | E2E |
| P93A-T08 | Two application instances and many outstanding publications. | Run resubmission concurrently. | Every fact delivered at least once; duplicates carry the same `message_id`; no outstanding row remains. | E2E |
| P93A-T09 | Topology with a `finance.group-projection` binding missing, but a catch-all diagnostic queue bound with `#`. | Run `broker.py check`; start the producer stack. | Check fails; publication stays disabled; obligations accumulate; after fixing and re-running, they are delivered. | Tool test + deployment test |
| P93A-T10 | Gate closed. | Commit facts, then open the gate. | No message while closed; the whole backlog delivered after opening. The drain rate (100 per 10 s) is fixed by the budget's unit test. | E2E + Unit |
| P93A-T11 | Consumer nacks with `requeue=false`. | Deliver one message. | It reappears on `S` after about 30 s with unchanged properties and body; it is not redelivered immediately. | E2E |
| P93A-T12 | Consumer channel closed repeatedly before ack (more than 20 times). | Deliver, then let a healthy consumer run. | The message is still delivered and acked afterwards; it was never dropped or dead-lettered. | E2E |
| P93A-T13 | Message in `S.dead-letter` (transferred by a consumer). | Start the replay shovel as `broker.py replay` does, connecting with exactly the provisioned `sharewise-operator` identity. | Message returns to `S` with unchanged `message_id`, `type` and body; `user_id` absent, `x-original-user-id` set. | E2E + runbook |
| P93A-T14 | Codec and shared golden vectors. | Encode and decode all types; decode invalid inputs: unknown or missing field, revision `0`, `"5"`, `5.0`, `1e3`, `2^63`, unknown type, `__TypeId__` header, oversized body, `message_id` mismatch. | Round trip exact, `2^63-1` preserved; every invalid input rejected. | Unit |
| P93B-T01 | Broker path, local listener disabled by configuration. | Register a user through the public API. | Groups projection contains the user; message acked. | E2E |
| P93B-T02 | User already projected. | Deliver the same fact again, and two copies concurrently. | One row; all deliveries acked as no-ops. | E2E |
| P93B-T03 | Connection closed after commit but before ack. | Deliver. | Redelivery; no second row; acked. | E2E (a redelivery of a committed fact is the duplicate case of T02) |
| P93B-T04 | Database unavailable. | Deliver a fact. | Nack to retry; after the database recovers, the user is projected once. | Unit (failing projection nacks without requeue) + T11 for the delayed retry |
| P93B-T05 | Undecodable or unsupported message. | Deliver. | Confirmed in `groups.iam-user-projection.dead-letter` with `x-original-user-id`, original acked, no projection statement; a failed transfer nacks to retry instead. | E2E |
| P93B-T06 | Both paths active. | Register users. | Each user projected exactly once; both paths complete. | E2E |
| P93B-T07 | Local-miss reconciliation. | Run the existing reconciliation scenarios. | Existing `GroupReconciliationE2E` behavior unchanged; reconciliation and the broker consumer share the same unique insertion. | E2E |
| P93B-T08 | Release with the local listener disabled, then the release that deletes it. | Register users during the rollout; run the drain check; deploy the deleting release. | No incomplete rows for `groups.iam-user-projection.v1` (or a reviewed reset); registration journeys work. | Integration + deployed smoke |

## Open questions and deferrals

- **OQ-1 - Externalization spike result.** Resolved in Phase C: `CompletionRegisteringAdvisor` marks a publication failed when the listener's future fails, and the failed publication is resubmitted.
- **OQ-2 - Live Compose host (owner: maintainer, with P9.3c OQ-4).** The live university Compose instance stays frozen. Confirm that releases which retire local listeners are not deployed there, or that RabbitMQ is added to the host stack as well.
- **OQ-3 - Retry delay (owner: Katja with Daniel).** 30 s fixed delay is proposed. Confirm it fits P9.6b's deadlines and shard outage expectations.
- **OQ-4 - Modulith externalization thread.** Resolved in Phase C: the externalizer is an asynchronous application module listener; it never runs on the committing thread.

**Deferrals:** Dashboards and alerting (P9.4c), NetworkPolicies (P9.4a), AMQPS certificates (P9.2b5), Finance listener retirement (P9.3c), exponential backoff, a generic inbox and automated repair are outside this task.

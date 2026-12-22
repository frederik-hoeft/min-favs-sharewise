# P9.6b - Finance Messaging Gateway

**Status:** Proposed for human review (H0). Not approved for implementation. **Scope:** [P9.6b](../backlog.md#p96---group-wise-finance-sharding). **Plan:** [Implementation plan](plan.md). **Sibling task:** [P9.6a Finance Routing Gateway](../p9.6a-finance-routing-gateway/specification.md).

The [Phase 9 foundation](../../integration/phase-9-foundation.md#finance-partitioning-and-unified-ingress) keeps Finance shards and RabbitMQ decoupled: Finance exposes private HTTP projection operations instead of consuming AMQP, and RabbitMQ holds one logical Finance subscription without partition knowledge. P9.6b supplies the stateless **Finance Messaging Gateway**. It consumes Group facts over AMQP, translates them into typed private HTTP requests, accepts only explicitly correlated committed or no-op outcomes, and drives acknowledgment, delayed retry and dead-letter isolation.

## Starting point and dependencies

Groups publishes three V1 records from `groups-client` (`de.hsh.favs.sharewise.groups.events`). Their fields are the semantic payload; the logical types are the proposed wire identifiers from the foundation.

| Record | Logical type | Payload |
| --- | --- | --- |
| `GroupCreatedV1` | `groups.group-created.v1` | `eventId`, `groupId`, `occurredAt` |
| `GroupMemberAddedV1` | `groups.member-added.v1` | `eventId`, `groupId`, `userId`, `membershipRevision`, `occurredAt` |
| `GroupMemberRemovedV1` | `groups.member-removed.v1` | `eventId`, `groupId`, `userId`, `membershipRevision`, `occurredAt` |

Three neighboring tasks define interfaces that P9.6b needs for production integration:

| Dependency | Owner | Boundary in P9.6b until it lands |
| --- | --- | --- |
| RabbitMQ topology, message properties, retry and dead-letter conventions | Katja (P9.3a) | Transport-neutral core and a CLI simulator; the AMQP listener is one adapter |
| Private Finance projection routes and DTOs | P9.3c | Candidate contract isolated in one HTTP client |
| Service Principal JWT signing | P9.2b1 / P9.2b4 | `ServiceCredentialProvider` port; test-only stub |

The core depends on none of them, so P9.6b can be built and verified now against mock HTTP servers and P9.6a, and connected to each dependency as it merges.

## Architectural solution

### D1 - Stateless host with a transport-neutral core

P9.6b is a new executable reactor host, `src/backend/sharewise/hosts/finance-messaging-gateway`, packaged as a standalone OCI image. It has no database, no volume, no business modules and no partition map. Its only reactor dependency is `shared`, for the canonical UUIDv7 check shared with P9.6a.

```mermaid
flowchart LR
    AMQP["AMQP listener (P9.3a topology)"] --> Core["ProjectionDeliveryService"]
    CLI["CLI simulator (test sources only)"] --> Core
    Core --> Decode["StrictGroupFactDecoder"]
    Core --> Forward["FinanceProjectionHttpClient"]
    Forward --> Auth["ServiceCredentialProvider"]
    Forward -->|"private HTTPS + Service JWT"| Target["Modulith, later P9.6a internal port"]
```

- **`StrictGroupFactDecoder`** turns a transport-neutral `IncomingGroupMessage` (AMQP message properties plus body bytes) into one of three immutable commands: `GroupCreatedFact`, `MemberAddedFact`, `MemberRemovedFact`.
- **`ProjectionDeliveryService`** decodes, dispatches one HTTP request, correlates the response and returns a sealed `DeliveryDecision`: `Acknowledge`, `RetryTransient(reason)` or `DeadLetter(reason)`.
- **`FinanceProjectionHttpClient`** targets one configured base URL (`sharewise.messaging-gateway.finance-base-url`): the modulith in the broker-backed modulith stage, then P9.6a's internal port, without a code change.

### D2 - AMQP message contract

Transport is **AMQP over RabbitMQ**. The logical type travels in the AMQP message properties, not in a JSON wrapper, and the body contains only the semantic payload:

| AMQP element | Content |
| --- | --- |
| `type` property | Logical type, for example `groups.member-added.v1` |
| `message_id` property | The fact's `eventId` |
| `content_type` property | `application/json` |
| Body | UTF-8 JSON object with exactly the record's fields |

The property mapping is proposed and finalized with P9.3a ([OQ-1](#open-questions)). Whatever the final mapping, the decoder enforces:

- Dispatch only on the explicit logical type. No Java class names, `__TypeId__` headers or polymorphic deserialization.
- Bounded body size, required fields, unknown-property rejection and no scalar coercion.
- `membershipRevision` decoded losslessly as a 64-bit value and at least 1.
- `groupId` a canonical UUIDv7 (the same `shared::identifiers` check as P9.6a); `eventId` and `userId` valid UUIDs.
- `message_id`, when present, equal to the payload's `eventId`.

### D3 - No shard awareness and no global circuit breaker

P9.6b never loads a partition map, never inspects UUID suffixes and never calls shards directly. It also has **no circuit breaker in front of its target**. If shard B is unavailable, P9.6a fails B's requests fast with `503` and keeps forwarding A's; a breaker in P9.6b would turn that single-shard outage into a stall of all event delivery. P9.6b protects its own resources with bounded consumer concurrency, bounded prefetch and bounded connect and read timeouts per attempt.

### D4 - Provisional Finance projection contract

Until P9.3c fixes the contract ([OQ-3](#open-questions)), all paths and DTOs live in `FinanceProjectionHttpClient`:

| Logical type | Request |
| --- | --- |
| `groups.group-created.v1` | `POST /api/finance/v1/groups/{groupId}/internal/events/group-created` |
| `groups.member-added.v1` | `POST /api/finance/v1/groups/{groupId}/internal/events/member-added` |
| `groups.member-removed.v1` | `POST /api/finance/v1/groups/{groupId}/internal/events/member-removed` |

The request body carries the fact's fields. A success is `200 OK` with:

```json
{
  "eventId": "01900000-0000-7000-8000-000000000001",
  "groupId": "01900000-0000-7000-8000-000000000002",
  "outcome": "COMMITTED"
}
```

`COMMITTED` means Finance wrote state; `NO_OP` means the fact was already reflected (duplicate or older revision). The client acknowledges only when `eventId` and `groupId` match the submitted fact and `outcome` is one of these values. Anything else, including an unexpected `2xx` body, is `RetryTransient`. The client attaches `Authorization: Bearer <service JWT>` from `ServiceCredentialProvider`, never user credentials or attestations, and never logs token material.

### D5 - Outcome classification and recovery

Classification uses P9.6a's [gateway response contract](../p9.6a-finance-routing-gateway/specification.md#d6---gateway-response-contract) for gateway-originated responses and D4 for Finance responses.

| Observed outcome | Decision |
| --- | --- |
| Correlated `200` with `COMMITTED` or `NO_OP` | `Acknowledge` |
| Timeout, connect, TLS or connection-reset failure (the attempt may have committed) | `RetryTransient` |
| `429`, `502`, `503`, `504`, including P9.6a's shard-unavailable and shard-overloaded responses | `RetryTransient` |
| `401`, `403` (credential or configuration error) | `RetryTransient`, counted and visible to operators |
| `404`, including P9.6a's `route_not_found` (path or deployment misconfiguration) | `RetryTransient`, counted and visible to operators |
| `500`, or a malformed or uncorrelated `2xx` | `RetryTransient` |
| `400` or `422` from Finance, or P9.6a's `invalid_routing_path` | `DeadLetter` |
| Undecodable message: malformed JSON, missing or invalid field, unknown type or version, oversized body | `DeadLetter`, without an HTTP call |

Recovery guarantees:

- Retry and dead-letter transfers keep the original `eventId`, logical type, properties and body bytes, so a retry after a timed-out but committed attempt is a harmless `NO_OP`.
- The original delivery is acknowledged only after a correlated success, or after the transfer to the retry or dead-letter destination is confirmed by the broker. If the transfer fails, the original stays unacknowledged.
- Failures are never requeued immediately onto the subscription queue.
- Retry frequency is bounded; outstanding events are never expired or discarded automatically.
- `ServiceCredentialProvider` supplies only the Messaging Gateway's own Service Principal credential.

How the delayed retry and dead-letter destinations are realized (broker dead-lettering with TTL queues, or confirmed republication by P9.6b) is a P9.3a topology decision ([OQ-2](#open-questions)). P9.6b implements its side of whichever mechanism P9.3a selects; it does not define a second retry policy.

### D6 - CLI simulator before RabbitMQ is available

A small command-line runner lives **only in the module's test sources**, so it is physically absent from the production JAR and image. It reads JSON lines that represent AMQP messages (`type`, `messageId`, `body`) from a file or standard input, passes each through the real `ProjectionDeliveryService` to `--target-url`, and prints one line per message with the decision, HTTP status, reason and elapsed time. `--concurrency N` replays in parallel; `--fail-on-non-ack` sets a non-zero exit code. Together with P9.6a and two mock shards, it demonstrates healthy-shard progress during a shard outage before P9.3a lands.

### D7 - AMQP listener

When P9.3a delivers its contract, a thin Spring AMQP listener maps each delivery to `IncomingGroupMessage` and executes the decision:

- Manual acknowledgment, bounded prefetch and bounded listener concurrency (configurable), so fast-failing shard B deliveries do not starve shard A deliveries.
- Queue, retry and dead-letter destinations exactly as P9.3a provisions them. The gateway's broker identity has no configure permission and declares no topology; it checks that its queue exists at startup and fails readiness otherwise.
- AMQPS with certificate verification in deployed profiles (P9.2b5).
- Graceful shutdown finishes in-flight attempts within a bounded period before closing channels.

### D8 - Transport security, observability and conventions

- Outbound HTTPS uses a Spring Boot SSL bundle with chain and hostname verification; plaintext only with an explicit local/test flag.
- Actuator on a separate management port exposes liveness, readiness and bounded metrics: deliveries and latency by `event_type`, `decision` and `http_status_class`, and decode failures. `groupId`, `userId` and `eventId` are never tags; credentials and full payloads are never logged.
- Java sources use explicit local and loop variable types (no `var`).

## Invariants

- **INV-1 (No partition coupling):** No partition logic, shard IDs, shard URLs or global circuit breaker in P9.6b.
- **INV-2 (Ack after correlation):** `Acknowledge` only after a `200` whose `eventId`, `groupId` and `outcome` match the submitted fact.
- **INV-3 (Identity preservation):** Retries and dead letters keep the original properties and body unchanged.
- **INV-4 (No abandonment):** No retry limit discards a `RetryTransient` event.
- **INV-5 (Explicit decoding):** Dispatch only on the explicit logical type, with strict field validation.
- **INV-6 (Image hygiene):** The CLI simulator and stub credential provider are not in the production artifact.
- **INV-7 (Safe transfer):** With RabbitMQ, the original delivery is acknowledged only after a correlated success or a broker-confirmed transfer.

## Acceptance criteria and test cases

| ID | Setup | Action | Expected outcome | Verification |
| --- | --- | --- | --- | --- |
| P96B-T01 | Valid messages for all three types. | Decode. | Exact commands; `membershipRevision` above `Integer.MAX_VALUE` preserved. | Unit |
| P96B-T02 | Malformed JSON, unknown property, missing field, revision ≤ 0, non-v7 `groupId`, unknown type or version, oversized body, `__TypeId__` header, `message_id` differing from `eventId`. | Deliver. | `DeadLetter`; no HTTP request. | Unit |
| P96B-T03 | Mock Finance returns correlated `200` with `COMMITTED` or `NO_OP`. | Deliver each type. | `Acknowledge`; path, body and service bearer match D4; no user credentials or attestations sent. | Component |
| P96B-T04 | Mock returns `200` with wrong `eventId`, wrong `groupId`, unknown `outcome` or an invalid body. | Deliver. | `RetryTransient`. | Component |
| P96B-T05 | Mock returns `401`, `403`, `404`, `429`, `500`, `502`, `503`, `504`, or exceeds the read timeout. | Deliver. | `RetryTransient` with the original message; exactly one HTTP attempt. | Component |
| P96B-T06 | Mock returns `400` or `422`, or P9.6a returns `invalid_routing_path`. | Deliver. | `DeadLetter` with the original message. | Component |
| P96B-T07 | CLI simulator → P9.6a → mock shards A (healthy) and B (down or slow). | Replay a mixed batch concurrently. | A's messages `ACK` continuously; B's messages `RETRY` quickly once B's breaker opens; no global blocking. | Integration (local) |
| P96B-T08 | Real RabbitMQ with the P9.3a topology, P9.6a and Finance (modulith first). | Publish facts; stop shard B; drop one response after commit; send one malformed message; restore B. | A acknowledges throughout; B's facts move to delayed retry without loss and acknowledge after recovery; the lost-response redelivery returns `NO_OP` and acknowledges; the malformed message reaches the dead-letter destination. | Integration / E2E |
| P96B-T09 | Production artifact. | Inspect classes; start with the production profile. | No simulator or stub provider; startup fails without a configured credential provider when authentication is enabled; bounded metric tags; no secrets in logs. | Unit / packaging |

## Open questions

- **OQ-1 - AMQP message properties (owner: Katja, P9.3a).** Confirm `type` for the logical type, `message_id` for `eventId` and `content_type`, or name the alternative headers. Confirm that `membershipRevision` is a JSON integer and that publishers never send a Java type header.
- **OQ-2 - Retry and dead-letter topology (owner: Katja, P9.3a).** Name the Finance subscription queue and the retry and dead-letter destinations; decide between broker dead-lettering with TTL queues and confirmed republication by the consumer; set the backoff steps and the bounded retry frequency; define the replay procedure from the dead-letter destination.
- **OQ-3 - Finance projection contract (owner: P9.3c).** Confirm the paths, request and response fields, the `COMMITTED` and `NO_OP` values, and which Finance errors are permanent (`400`, `422`) versus retryable.
- **OQ-4 - `404` classification (owner: task owner with P9.3c, at H0).** D5 treats every `404` as a recoverable misconfiguration rather than a dead letter. Confirm that Finance's private routes never return `404` for a valid but permanently unprocessable fact.
- **OQ-5 - Service credential (owner: P9.2b1).** Align `ServiceCredentialProvider` with the P9.2b1 signer, the Service JWT audience for Finance and the token lifetime and renewal.
- **OQ-6 - Group IDs are UUIDv7 (owner: task owner, shared with P9.6a OQ-2).** If some group IDs are not UUIDv7, both gateways relax the check together.
- **OQ-7 - Delivery limits (owner: task owner, refined in P9.4e).** Confirm initial prefetch, listener concurrency, connect and read timeouts and maximum body size.

## Deferrals

Generic inbox, application-level fallback, automated repair, user impersonation and any business persistence are outside this task.

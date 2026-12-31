# P9.6b - Finance Messaging Gateway

**Status:** Approved at H0 (2026-12-25). Phase D follows P9.3c OQ-5, which replaces the zero-reactor-dependency decision of H0 (see [D1](#d1---stateless-host-with-a-transport-neutral-core)). **Scope:** [P9.6b](../backlog.md#p96---group-wise-finance-sharding). **Plan:** [Implementation plan](plan.md). **Sibling task:** [P9.6a Finance Routing Gateway](../p9.6a-finance-routing-gateway/specification.md).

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
| RabbitMQ topology, message properties, retry and dead-letter conventions | P9.3a (proposed on `task/p9.3ab-broker-publication-spec`) | Wire contract, queue and dead-lettering rules aligned in D2, D5 and D7; listener attaches in Phase D |
| Private Finance projection routes, DTOs and admission policy | P9.3c (proposed on `task/p9.3c-finance-projection-ingress`) | Paths, outcomes and error mapping aligned in D4 and D5; isolated in one HTTP client |
| Service Principal JWT signing (`finance-messaging-gateway`) | P9.2b1 / P9.2b4 | Shared `ReloadingJwtSigner` with mounted signing files |

The core depends on none of them, so P9.6b can be built and verified now against mock HTTP servers and P9.6a, and connected to each dependency as it merges.

## Architectural solution

### D1 - Stateless host with a transport-neutral core

P9.6b is a new executable reactor host, `src/backend/sharewise/hosts/finance-messaging-gateway`, packaged as a standalone OCI image. It has no database, no volume, no business modules, no partition map. Its only reactor dependency is `shared`, for the PKIX Service JWT signer and the inter-service HTTPS client that P9.3c OQ-5 requires; the web security, persistence and event registry parts of `shared` are excluded in the module's POM. The canonical RFC 9562 UUIDv7 check is a small local pure-Java helper matching P9.6a's rule.

```mermaid
flowchart LR
    AMQP["AMQP listener (P9.3a topology)"] --> Core["ProjectionDeliveryService"]
    CLI["CLI simulator (test sources only)"] --> Core
    Core --> Decode["StrictGroupFactDecoder"]
    Core --> Forward["FinanceProjectionHttpClient"]
    Forward --> Auth["Shared InterServiceHttpClient and ReloadingJwtSigner"]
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
| `message_id` property | The fact's `eventId` (canonical lowercase UUID) |
| `content_type` property | `application/json` |
| `delivery_mode` property | `2` (persistent) |
| `app_id` property | Producer identifier (diagnostic, for example `sharewise-groups`) |
| `user_id` property | Authenticated broker identity of the publisher (RabbitMQ rejects mismatched values) |
| Routing key | The logical type |
| Body | UTF-8 JSON object with exactly the record's fields |

This mapping matches P9.3a's proposed wire contract ([OQ-1](#open-questions)). The decoder enforces:

- Dispatch only on the explicit logical type. No Java class names, `__TypeId__` headers or polymorphic deserialization.
- Bounded body size (4 KiB maximum per P9.3a), required fields, unknown-property rejection and no scalar coercion.
- `membershipRevision` decoded losslessly as a 64-bit JSON integer in `[1, 2^63-1]` (no string, fraction or exponent notation).
- `groupId` a canonical lowercase RFC 9562 UUIDv7 (local pure-Java check matching P9.6a's rule); `eventId` and `userId` valid canonical lowercase UUIDs.
- `message_id`, when present, equal to the payload's `eventId`.

The decoder runs the shared valid and invalid golden test vectors defined with P9.3a.

### D3 - No shard awareness and no global circuit breaker

P9.6b never loads a partition map, never inspects UUID suffixes and never calls shards directly. It also has **no circuit breaker in front of its target**. If shard B is unavailable, P9.6a fails B's requests fast with `503` and keeps forwarding A's; a breaker in P9.6b would turn that single-shard outage into a stall of all event delivery. P9.6b protects its own resources with bounded consumer concurrency, bounded prefetch and bounded connect and read timeouts per attempt.

### D4 - Finance projection contract

All projection paths and DTOs live in `FinanceProjectionHttpClient` and match P9.3c's proposed contract ([OQ-3](#open-questions)):

| Logical type | Request |
| --- | --- |
| `groups.group-created.v1` | `POST /api/finance/v1/groups/{groupId}/internal/events/group-created` |
| `groups.member-added.v1` | `POST /api/finance/v1/groups/{groupId}/internal/events/member-added` |
| `groups.member-removed.v1` | `POST /api/finance/v1/groups/{groupId}/internal/events/member-removed` |

The request body carries the fact's fields. A success is `200 OK` (`Cache-Control: no-store`) with:

```json
{
  "eventId": "01900000-0000-7000-8000-000000000001",
  "groupId": "01900000-0000-7000-8000-000000000002",
  "outcome": "COMMITTED"
}
```

`COMMITTED` means Finance wrote state; `NO_OP` means the fact was already reflected (duplicate or older revision). The client acknowledges only when `eventId` and `groupId` match the submitted fact and `outcome` is one of these values. Anything else, including an unexpected `2xx` body, is `RetryTransient`. The shared client attaches `Authorization: Bearer <service JWT>` for the logical Service Principal `finance-messaging-gateway` and the Finance API audience, never user credentials or attestations, and never logs token material.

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
| `400` (`validation_failed`) or `422` from Finance, or P9.6a's `invalid_routing_path` | `DeadLetter` (P9.3c emits `400 validation_failed` and never yields `404`, `409` or `422` for valid facts) |
| Undecodable message: malformed JSON, missing or invalid field, unknown type or version, oversized body | `DeadLetter`, without an HTTP call |

Recovery guarantees (aligned with P9.3a's proposed topology, [OQ-2](#open-questions)):

- **Transient failure (`RetryTransient`):** The consumer calls `basicNack(requeue=false)`. RabbitMQ dead-letters the message via `sharewise.retry` into the quorum retry queue `finance.group-projection.retry` (fixed 30 s TTL, `x-delivery-limit=-1` on `finance.group-projection`) and returns it via `sharewise.redeliver` to `finance.group-projection` with properties and body bytes unchanged. A retry after a timed-out but committed attempt therefore becomes a harmless `NO_OP`.
- **Permanent failure (`DeadLetter`):** The consumer publishes the message mandatory and confirmed to `sharewise.dead-letter` with routing key `finance.group-projection` on a **separate publishing channel**, so a publishing error cannot requeue other in-flight deliveries. The transfer keeps `message_id`, `type`, `app_id`, `content_type` and the body bytes; it drops `user_id` (RabbitMQ rejects a foreign value) and records the original value in the header `x-original-user-id`. Only after the broker confirms the transfer does the consumer `basicAck` the original delivery. If the transfer is not confirmed, the consumer calls `basicNack(requeue=false)` so the message enters delayed retry instead of remaining unacknowledged.
- Failures are never requeued immediately onto `finance.group-projection`.
- `finance.group-projection` and `finance.group-projection.dead-letter` have no TTL and no length limit; outstanding events are never expired or discarded automatically, and retry frequency is bounded by the fixed 30 s delay.
- The signer holds only the Messaging Gateway's own Service Principal credential (`finance-messaging-gateway`).

### D6 - CLI simulator before RabbitMQ is available

A small command-line runner lives **only in the module's test sources**, so it is physically absent from the production JAR and image. It reads JSON lines that represent AMQP messages (`type`, `messageId`, `body`) from a file or standard input, passes each through the real `ProjectionDeliveryService` to `--target-url`, and prints one line per message with the decision, HTTP status, reason and elapsed time. `--concurrency N` replays in parallel; `--fail-on-non-ack` sets a non-zero exit code. Together with P9.6a and two mock shards, it demonstrates healthy-shard progress during a shard outage before P9.3a lands.

### D7 - AMQP listener

When P9.3a delivers its contract, a thin Spring AMQP listener maps each delivery to `IncomingGroupMessage` and executes the decision:

- Manual acknowledgment, bounded prefetch and bounded listener concurrency (configurable), so fast-failing shard B deliveries do not starve shard A deliveries.
- Consumes from `finance.group-projection` and uses a separate publishing channel for confirmed dead-letter transfers to `sharewise.dead-letter` (routing key `finance.group-projection`), per D5.
- Uses the least-privilege broker identity `finance-messaging-gateway` (read `finance.group-projection`, write `sharewise.dead-letter` with routing key `finance.group-projection`, no configure permission). It declares no topology, checks that `finance.group-projection` exists at startup and fails readiness otherwise.
- AMQPS with certificate verification in deployed profiles (P9.2b5).
- Graceful shutdown finishes in-flight attempts within a bounded period before closing channels.

### D8 - Transport security, observability and conventions

- Outbound HTTPS verifies chain and host name against a configured transport CA; there is no plaintext option. AMQP without TLS requires an explicit local flag.
- Actuator on a separate management port exposes liveness, readiness and bounded metrics: deliveries and latency by `event_type`, `decision` and `http_status_class`, deliveries also by a bounded `reason`, decode failures and unexpected failures. `groupId`, `userId` and `eventId` are never tags; credentials and full payloads are never logged.
- Java sources use explicit local and loop variable types (no `var`).

## Invariants

- **INV-1 (No partition coupling):** No partition logic, shard IDs, shard URLs or global circuit breaker in P9.6b.
- **INV-2 (Ack after correlation):** `Acknowledge` only after a `200` whose `eventId`, `groupId` and `outcome` match the submitted fact.
- **INV-3 (Identity preservation):** Retries keep original properties and body unchanged. Dead-letter transfers keep `message_id`, `type`, `app_id`, `content_type` and body bytes unchanged, drop `user_id` and record the original value in header `x-original-user-id`.
- **INV-4 (No abandonment):** No retry limit discards a `RetryTransient` event.
- **INV-5 (Explicit decoding):** Dispatch only on the explicit logical type, with strict field validation.
- **INV-6 (Image hygiene):** The CLI simulator and test credentials are not in the production artifact.
- **INV-7 (Safe transfer):** With RabbitMQ, the original delivery is acknowledged only after a correlated success or a broker-confirmed transfer to `sharewise.dead-letter`. Transient failures and unconfirmed dead-letter transfers call `basicNack(requeue=false)` to enter delayed retry.

## Acceptance criteria and test cases

| ID | Setup | Action | Expected outcome | Verification |
| --- | --- | --- | --- | --- |
| P96B-T01 | Valid messages for all three types. | Decode. | Exact commands; `membershipRevision` above `Integer.MAX_VALUE` preserved. | Unit |
| P96B-T02 | Malformed JSON, unknown property, missing field, revision ≤ 0, non-v7 `groupId`, unknown type or version, oversized body, `__TypeId__` header, `message_id` differing from `eventId`. | Deliver. | `DeadLetter`; no HTTP request. | Unit |
| P96B-T03 | Mock Finance returns correlated `200` with `COMMITTED` or `NO_OP`. | Deliver each type. | `Acknowledge`; path, body and service bearer match D4; no user credentials or attestations sent. | Component |
| P96B-T04 | Mock returns `200` with wrong `eventId`, wrong `groupId`, unknown `outcome` or an invalid body. | Deliver. | `RetryTransient`. | Component |
| P96B-T05 | Mock returns `401`, `403`, `404`, `429`, `500`, `502`, `503`, `504`, or exceeds the read timeout. | Deliver. | `RetryTransient` with the original message; exactly one HTTP attempt. | Component |
| P96B-T06 | Mock returns `400` (`validation_failed`) or `422`, or P9.6a returns `invalid_routing_path`. | Deliver. | `DeadLetter` with original `message_id`, `type`, `app_id`, `content_type` and body bytes. | Component |
| P96B-T07 | CLI simulator → P9.6a → mock shards A (healthy) and B (down or slow). | Replay a mixed batch concurrently. | A's messages `ACK` continuously; B's messages `RETRY` quickly once B's breaker opens; no global blocking. | Integration (local) |
| P96B-T08 | Real RabbitMQ with the P9.3a topology (`finance.group-projection`, `.retry`, `.dead-letter`), P9.6a and Finance (modulith first). | Publish facts; stop shard B; drop one response after commit; send one malformed message; fail one dead-letter publish; restore B. | A acknowledges throughout; B's facts enter `finance.group-projection.retry` via `basicNack(requeue=false)` and acknowledge after 30 s recovery; the lost-response redelivery returns `NO_OP` and acknowledges; the malformed message reaches `finance.group-projection.dead-letter` with `user_id` dropped and `x-original-user-id` set; the failed dead-letter transfer calls `basicNack(requeue=false)` into retry. | Integration / E2E |
| P96B-T09 | Production artifact. | Inspect classes; start with the production profile. | No simulator or test credentials; startup fails without signing material; bounded metric tags; no secrets in logs. | Unit / packaging |

## Open questions

- **OQ-1 - AMQP message properties (aligned with proposed P9.3a on `task/p9.3ab-broker-publication-spec`).** Confirmed: `type` carries the logical type, `message_id` carries `eventId`, `content_type` is `application/json`, `membershipRevision` is a 64-bit JSON integer in `[1, 2^63-1]`, and publishers never send a `__TypeId__` header.
- **OQ-2 - Retry and dead-letter topology (aligned with proposed P9.3a; retry delay confirmation pending).** Confirmed: subscription queue `finance.group-projection`, broker dead-lettering to `finance.group-projection.retry` (30 s fixed TTL, `x-delivery-limit=-1` on `finance.group-projection`), confirmed dead-letter publishing to `sharewise.dead-letter` (routing key `finance.group-projection`) on a separate channel with `user_id` moved to `x-original-user-id`, `basicNack(requeue=false)` if transfer fails, and operator replay from `.dead-letter` via `sharewise.redeliver`. Confirm P9.3a's OQ-3 that the fixed 30 s delay fits shard outage expectations.
- **OQ-3 - Finance projection contract (aligned with proposed P9.3c on `task/p9.3c-finance-projection-ingress`).** Confirmed: the three paths in D4, `200 OK` (`Cache-Control: no-store`) with `eventId`, `groupId` and `outcome` (`COMMITTED` or `NO_OP`), and `400 validation_failed` for permanent input failures.
- **OQ-4 - `404` classification (aligned with proposed P9.3c).** Confirmed: valid facts never yield `404`, `409` or `422` in Finance, so treating `404` as a recoverable misconfiguration is safe.
- **OQ-5 - Service credential (owner: P9.2b1, aligned with proposed P9.3c).** P9.3c admits only the logical Service Principal `finance-messaging-gateway` with the Finance API audience. The shared signer and client supply token lifetime and renewal.
- **OQ-6 - Group IDs are UUIDv7 (approved at H0, shared with P9.6a OQ-2).** Production `groups.groups.id` uses `DEFAULT uuidv7()` and no SQL migrations seed non-v7 group IDs. Tests bypassing the gateways may continue using synthetic non-v7 IDs; tests sending traffic through P9.6a or P9.6b must use UUIDv7 group IDs.
- **OQ-7 - Delivery limits (owner: task owner, refined in P9.4e).** Maximum body size is aligned at 4 KiB with P9.3a. Confirm initial prefetch, listener concurrency and connect and read timeouts.

## Deferrals

Generic inbox, application-level fallback, automated repair, user impersonation and any business persistence are outside this task.

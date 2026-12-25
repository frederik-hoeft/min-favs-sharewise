# P9.6a - Finance Routing Gateway

**Status:** Approved at H0 (2026-12-25). **Scope:** [P9.6a](../backlog.md#p96---group-wise-finance-sharding). **Plan:** [Implementation plan](plan.md). **Sibling task:** [P9.6b Finance Messaging Gateway](../p9.6b-finance-messaging-gateway/specification.md), refined together with this task as the [Phase 9 foundation](../../integration/phase-9-foundation.md#finance-partitioning-and-unified-ingress) requires.

The Phase 9 foundation partitions Finance by complete financial group over independent shard databases, while the public REST contract and the RabbitMQ subscription stay independent of shard placement. P9.6a supplies the stateless **Finance Routing Gateway**. It owns the single authoritative mapping from canonical UUIDv7 group suffixes to allowlisted Finance shard upstreams, and it isolates shard-local failures so that an unavailable shard never stalls healthy shards.

The gateway sits **behind** the public edge: Nginx on the university Compose host, Traefik on local k3d and the preferred K3s platform. It does not replace the public edge, serve static frontend assets or route IAM and Groups traffic. IAM and Groups are not sharded and keep their ordinary edge routes; their remote authority calls carry resilience in the calling client libraries (P9.2b).

## Starting point and constraints

The backend is the Maven reactor under `src/backend/sharewise/` (Java 25, Spring Boot 4.2.0, Spring Modulith 2.2.0) with the modules `shared`, `test-support`, `iam-client`, `iam`, `groups-client`, `groups`, `finance` and `hosts/modulith`. Neither Spring Cloud nor Resilience4j is in the reactor today.

Finance routes use the prefix `/api/finance/v1/groups/{groupId}` with canonical lowercase hyphenated UUIDs, `Authorization: Bearer <JWT>` and optional `ShareWise-Attestation` headers. The modulith allows 32 KiB of request headers (`server.max-http-request-header-size=32KB`) for these credentials. Errors use RFC 9457 `ProblemDetail`. P9.3c (proposed on `task/p9.3c-finance-projection-ingress`) introduces private, service-only projection routes under `/api/finance/v1/groups/{groupId}/internal/events/`. P9.2b5 requires certificate- and hostname-verified HTTPS between deployed services, preferably through Spring Boot SSL bundles; plaintext is limited to explicit local development and test profiles.

Every new Maven dependency changes the reactor's dependency descriptor set. The offline Maven handoff must be refreshed and revalidated before the tree is declared compatible with an offline build.

## Architectural solution

### D1 - Stateless Spring Cloud Gateway (WebMVC) host with Resilience4j

P9.6a is a new executable reactor host, `src/backend/sharewise/hosts/finance-routing-gateway`, packaged as a standalone, Kubernetes-independent OCI image. It has no database, no persistent volume, no business modules (`finance`, `groups`, `iam`), no signing keys and **no internal reactor dependencies** (it does not depend on `shared`, which transitively pulls Spring Security, JPA and jOOQ). The canonical RFC 9562 UUIDv7 check (D3) is a small local pure-Java helper inside the gateway. Transitive dependencies of Spring Cloud Gateway WebMVC pull `hibernate-validator` (Jakarta Bean Validation, not ORM/JPA) and `spring-security-crypto` (from `spring-cloud-commons`, not Spring Security web, filter or OAuth2 stacks).

The proxy is **Spring Cloud Gateway Server WebMVC** (`spring-cloud-starter-gateway-server-webmvc`, `5.1.0` via the `spring-cloud-dependencies:2026.0.0` Paddington train for Spring Boot `4.2.0`). It supplies maintained reverse-proxy mechanics on the servlet stack the rest of the backend already uses: functional `RouterFunction` routes, request and response streaming, and standard header handling. ShareWise adds two capabilities on top: the radix-16 routing predicate (D2) and strictly per-shard resilience (D5) built on **Resilience4j** `2.4.0` (`resilience4j-circuitbreaker`, `resilience4j-bulkhead`, `resilience4j-micrometer`). Spring Cloud Gateway does not provide its own circuit breaker; Resilience4j supplies it. The Spring Cloud BOM is imported only in `hosts/finance-routing-gateway/pom.xml`, so Spring Cloud never reaches `shared`, the business modules or `hosts/modulith`.

Spring Cloud `2026.0.0` matches Spring Boot `4.2.0` and resolves cleanly from Maven Central ([OQ-1](#open-questions)). Because the routing engine (D2, D3) is framework-independent Java, the proxy transport remains isolated behind `GatewayProxyConfiguration`.

Stock Nginx is not selected: per-shard circuit breakers, bulkheads, SSL bundle reload and bounded resilience metrics would require non-standard extensions such as OpenResty/Lua outside the project stack.

```mermaid
flowchart LR
    Edge["Public edge (Nginx / Traefik)"] -->|"public port: /api/finance/**"| Router["Finance Routing Gateway (P9.6a)"]
    MsgGW["Finance Messaging Gateway (P9.6b)"] -->|"internal port: private HTTPS + Service JWT"| Router
    Router -->|"radix-16 map, per-shard resilience"| ShardA["Finance shard A"]
    Router -->|"radix-16 map, per-shard resilience"| ShardB["Finance shard B"]
```

The public edge keeps public TLS termination, static assets, the IAM and Groups namespaces and the 1 MiB request-body limit. It forwards `/api/finance/**` to the gateway's public port only.

### D2 - Single authoritative hierarchical radix-16 partition map

The gateway owns the only mapping from group-ID suffixes to logical shard IDs. Partitioning reads the hexadecimal digits of the canonical lowercase UUIDv7 **from the last character backwards**. These digits lie in the random part of a UUIDv7 (`rand_b`), so groups spread evenly. A radix-16 trie holds the configured suffix rules; lookup selects the **longest matching suffix**. An operator can therefore subdivide one partition (for example, replace suffix `5` with `05` through `f5`) without changing any other assignment.

Configuration separates allowlisted destinations from assignments:

```yaml
sharewise:
  routing:
    shards:
      shard-a:
        base-uri: https://finance-a.sharewise.svc.cluster.local:8443
      shard-b:
        base-uri: https://finance-b.sharewise.svc.cluster.local:8443
    partitions:
      - suffix: "0"
        shard: shard-a
      # ... complete, non-overlapping coverage of 0-f or subdivided suffixes
```

Startup validation **fails closed**; the gateway never starts with a fallback route:

- Each shard URI uses `https` (plaintext `http` only with the explicit local/test flag `sharewise.routing.allow-plaintext-upstreams=true`), has a host, and has no userinfo, query or fragment.
- Suffixes are non-empty lowercase hexadecimal strings. Duplicates and references to unknown shard IDs are rejected.
- Coverage is complete and unambiguous: every digit `0`–`f` at the root resolves either to exactly one assignment or to a complete subtree of all 16 child digits, recursively. A suffix that is both assigned and subdivided is rejected. There is no implicit default shard.

During single-instance Finance extraction (P9.2c1) all sixteen suffixes map to one shard. Moving to two shards (P9.6c) changes configuration only.

### D3 - Strict canonical path extraction and port-based route classification

The gateway accepts only group-scoped Finance URIs in one of two route classes:

| Route class | URI path (before the query string) | Accepted on | Caller |
| --- | --- | --- | --- |
| `PUBLIC_REST` | `/api/finance/v1/groups/{groupId}` or `/api/finance/v1/groups/{groupId}/...`, except `.../{groupId}/internal` and `.../{groupId}/internal/...` | Public port only | Browser through the public edge |
| `PRIVATE_EVENT` | `/api/finance/v1/groups/{groupId}/internal/events/...` (`group-created`, `member-added`, `member-removed` per proposed P9.3c) | Internal port only | Finance Messaging Gateway (P9.6b) |

The gateway runs **two application connectors plus a management port**. The route class is decided by the connector the request arrived on (`ServletRequest.getLocalPort()`), not by headers. A `PRIVATE_EVENT` path on the public port, or a `PUBLIC_REST` path on the internal port, is rejected with `404` before dispatch. The edge forwards only to the public port, and NetworkPolicy (P9.4a) restricts the internal port to the Messaging Gateway. Finance's own Service Principal admission on the private routes (P9.3c) remains an independent second layer; P9.6a verifies no JWTs and performs no business authorization.

Classification runs in a high-precedence servlet filter **before** gateway route matching, on the raw request URI (`HttpServletRequest.getRequestURI()`):

- It rejects encoded slashes or backslashes (`%2f`, `%5c`), literal backslashes, empty segments (`//`), dot segments (`.`, `..`), semicolons (matrix parameters) and control characters. Tomcat already rejects encoded slashes and backslashes at the connector with `400`; that fail-closed default is kept rather than relaxed.
- `{groupId}` must be a canonical lowercase RFC 9562 UUIDv7: `^[0-9a-f]{8}-[0-9a-f]{4}-7[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$`. Uppercase digits, other versions, other variants and malformed values are rejected with `400`. The check is a small pure-Java function local to the gateway so `shared` (and its transitive Spring Security, JPA and jOOQ dependencies) stays off the gateway classpath; P9.6b enforces the same rule locally.
- Any other path is rejected with `404`. There is no fuzzy matching, trailing-slash rewriting or custom normalization.

Actuator health and metrics are served only on the management port.

### D4 - Faithful forwarding and credential hygiene

For an accepted request, the shard route's predicate resolves the `shardId` from the single trie; the gateway forwards to that shard's allowlisted `base-uri` with the raw path and raw query string unchanged. It never derives a destination scheme, host or port from request headers, query parameters or the body.

- Method, body bytes, `Content-Type`, `Accept`, `Authorization`, `ShareWise-Attestation` and correlation or trace headers are forwarded unchanged; the response status, `Content-Type`, `Cache-Control`, `WWW-Authenticate` and body return unchanged.
- Hop-by-hop headers are removed by the gateway's built-in `RemoveHopByHopRequestHeadersFilter` and `RemoveHopByHopResponseHeadersFilter` rather than custom code; a component test proves the behavior. In Spring Cloud Gateway Server WebMVC `5.1.0`, those built-in filters strip the nine static hop-by-hop header names (`connection`, `keep-alive`, `transfer-encoding`, `te`, `trailer`, `proxy-authorization`, `proxy-authenticate`, `x-application-context`, `upgrade`) and do not parse custom header names nominated inside a `Connection` header. The outbound `Host` is the selected upstream. Forwarded-origin headers from the trusted edge are passed according to configuration.
- Both application connectors allow the same 32 KiB header budget as Finance.
- `Authorization`, `ShareWise-Attestation`, `Cookie`, `Set-Cookie`, JWT values and bodies are never logged. Diagnostic logs contain route class, shard ID, method, status, outcome and latency only.

### D5 - Per-shard failure isolation

Resilience is scoped **strictly per `shardId`**. Each shard route carries its own Resilience4j circuit breaker and semaphore bulkhead, applied as route filters, so no state is shared between shards:

- **Timeouts:** one bounded connect timeout and one read timeout for the upstream HTTP client, configurable per deployment (proposed defaults 2 s and 10 s; [OQ-5](#open-questions)).
- **Bulkhead:** bounds in-flight requests per shard with `maxWaitDuration=0`. A saturated shard fails immediately with `503` instead of holding request threads while healthy shards wait.
- **Circuit breaker:** opens on sustained transport failures, timeouts and upstream `502`, `503` or `504`. Upstream `4xx` and `500` (business, authorization or integrity errors) do not count as failures. While open, requests to that shard fail fast with `503`; after the open interval a limited number of half-open probes test recovery.
- **No cross-shard fallback:** no fallback route or URI ever points at another shard.
- **No automatic retry:** the gateway enables no retry filter and its HTTP client performs no hidden retry, for any method. Event redelivery belongs to P9.6b and RabbitMQ; browser mutation recovery stays with the caller.

When the gateway itself refuses or fails dispatch, it answers with a gateway-originated `ProblemDetail` (D6) and never claims whether the upstream committed.

### D6 - Gateway response contract

This table is the authoritative contract between the gateway and its callers. P9.6b classifies its outcomes against it, so a change here is a change to P9.6b.

| Condition | Status | `code` | Circuit breaker |
| --- | --- | --- | --- |
| Malformed path, encoded separator, dot segment, matrix parameter, non-canonical or non-v7 group ID | `400` | `invalid_routing_path` | Not recorded |
| Path outside the Finance group routes, or route class not allowed on this port | `404` | `route_not_found` | Not recorded |
| Shard circuit breaker open | `503` | `finance_shard_unavailable` | Stays open |
| Shard bulkhead full | `503` | `finance_shard_overloaded` | Not recorded |
| Connect failure or TLS verification failure | `502` | `finance_shard_bad_gateway` | Failure |
| Read timeout (the upstream may have committed) | `504` | `finance_shard_timeout` | Failure |
| Upstream `502`, `503`, `504` | Upstream status and body | Upstream body | Failure |
| Upstream `2xx`, `3xx`, `4xx`, `500` | Upstream status and body | Upstream body | Success |

Gateway-originated `400` and `404` responses arise before any upstream call. A caller cannot distinguish an upstream `404` from a gateway `404` by status alone; the `code` field identifies gateway responses.

### D7 - Transport security and observability

- Outbound shard connections use HTTPS with a Spring Boot SSL bundle (PEM trust anchors), strict chain and hostname verification, and reload support (P9.2b5). Both application connectors can terminate TLS with a server SSL bundle. Without the plaintext flag, missing or invalid trust material fails startup.
- Actuator on the management port exposes liveness, readiness and Micrometer metrics: request count and latency, bulkhead usage and rejections, and circuit breaker state and transitions. Tags are bounded to `shard`, `route_class`, `method`, `status_class` and `outcome`; `groupId`, `userId`, `eventId` and raw URIs are never tags.
- Readiness means the gateway started with a valid partition map. One unavailable shard does not make the gateway unready, because healthy shards must keep receiving traffic.

### D8 - Code conventions

Java sources use explicit types for local and enhanced-for variables (no `var`), constructor injection and immutable records for configuration and routing decisions.

## Invariants

- **INV-1 (Completeness):** Every canonical UUIDv7 maps to exactly one allowlisted `shardId`; startup rejects gaps, duplicates, ambiguous subdivisions and unknown targets.
- **INV-2 (Subdivision locality):** Subdividing suffix `s` changes routing only for group IDs ending in `s`.
- **INV-3 (Consistent ingress):** One `groupId` resolves to the same `shardId` on both route classes.
- **INV-4 (No fallback or replay):** No failure routes to another shard, retries a request or rewrites a malformed path into a valid one.
- **INV-5 (Fault isolation):** An open breaker or full bulkhead on one shard never rejects or delays requests for another shard.
- **INV-6 (Secret safety):** Credential headers are forwarded unchanged and never appear in logs, error bodies or metric tags.
- **INV-7 (Exposure boundary):** `PRIVATE_EVENT` is reachable only on the internal port, `PUBLIC_REST` only on the public port.

## Acceptance criteria and test cases

Unit and component tests run offline in the Unit gate; mock shards are in-process HTTP or HTTPS servers, with no PostgreSQL or RabbitMQ. Two-shard deployment acceptance belongs to P9.6c and P9.4d.

| ID | Setup | Action | Expected outcome | Verification |
| --- | --- | --- | --- | --- |
| P96A-T01 | Flat map (`0`–`7` → A, `8`–`f` → B); subdivided map (`5` split into `05`–`f5`, `a5` → B, others → A). | Resolve UUIDv7 values for every suffix. | Longest suffix wins; the subdivision changes only IDs ending in `5`. | Unit |
| P96A-T02 | Maps with a missing digit, duplicate suffix, incomplete subdivision, assigned-and-subdivided suffix, unknown shard, non-hex or uppercase suffix, plaintext URI without the flag. | Build the map or start the gateway. | Fails closed and names the offending rule. | Unit |
| P96A-T03 | One UUIDv7 in a `PUBLIC_REST` and a `PRIVATE_EVENT` path. | Classify and resolve. | Same `shardId`; correct route class. | Unit |
| P96A-T04 | Uppercase UUID, UUIDv4, `%2f`, `%5c`, `..`, `//`, `;`, missing group ID, non-Finance path. | Send to the gateway. | `400 invalid_routing_path` or `404 route_not_found` (or Tomcat's `400` for encoded separators); no upstream call. | Unit + component |
| P96A-T05 | Two recording mock shards. | `GET`, `POST`, `PUT`, `DELETE` with query, credentials and body. | The right shard receives exact method, path, query, body and credential headers; hop-by-hop headers removed; `Host` is the upstream. | Component |
| P96A-T06 | Shard B returns `503` or exceeds the read timeout; shard A returns `200`. | Sustained concurrent mixed traffic. | B's breaker opens and fails fast with `503 finance_shard_unavailable`; A keeps answering `200` without added latency or errors; after B recovers, half-open probes close the breaker. | Component |
| P96A-T07 | Shard B saturated at its bulkhead limit. | Further requests to B, concurrent requests to A. | Excess B requests fail immediately with `503 finance_shard_overloaded`; A is unaffected. | Component |
| P96A-T08 | Shard A exceeds the read timeout on a public `POST` and on a `PRIVATE_EVENT` `POST`. | Count upstream attempts. | Exactly one attempt each; `504 finance_shard_timeout`. | Component |
| P96A-T09 | Shard A repeatedly returns `401`, `403`, `404`, `409` and `500`. | Exceed the breaker's minimum call count. | Breaker stays closed; status and body pass through. | Component |
| P96A-T10 | Test CA; valid certificate for A; wrong-host or untrusted certificate for B. | Call both over HTTPS. | A succeeds; B fails with `502`, without plaintext fallback. | Component |
| P96A-T11 | Public and internal connectors. | `PRIVATE_EVENT` path on the public port; `PUBLIC_REST` path on the internal port. | Both `404 route_not_found` before dispatch. | Component |
| P96A-T12 | Metrics enabled; requests with bearer and attestation values. | Scrape metrics; capture logs. | Only bounded tags; no group IDs and no credential values in logs or errors. | Component |
| P96A-T13 | Disposable k3d namespace: gateway in front of the modulith, single-shard map. | Run public Finance traffic and `bench-k3d.sh --scenario hot-spread` with and without the gateway. | Journeys work through the gateway; the report records the added latency and throughput difference. | Manual local evidence |

## Open questions

These questions are recorded for H0. Each names its owner; none is answered by implementation convenience.

- **OQ-1 - Spring Cloud release train (resolved in Phase B).** Selected **Spring Cloud `2026.0.0`** (Paddington, GA 2026-11-20, matching Spring Boot `4.2.0`) with `spring-cloud-gateway-server-webmvc:5.1.0` and **Resilience4j `2.4.0`**. The Spring Cloud BOM is scoped strictly to `hosts/finance-routing-gateway/pom.xml`. Adding the new descriptors to the offline Maven handoff remains in Phase D.
- **OQ-2 - Group IDs are UUIDv7 (approved at H0).** Production `groups.groups.id` uses PostgreSQL `DEFAULT uuidv7()` (`V202611251200__groups_core_tables.sql`) and no SQL migrations seed non-v7 group IDs. Tests that bypass the gateway may continue using synthetic non-v7 IDs; tests sending traffic through P9.6a must use UUIDv7 group IDs.
- **OQ-3 - Port-based route classification (approved at H0).** Two application connectors (public and internal) plus a management port, instead of a separate gateway deployment per route class.
- **OQ-4 - Private event path prefix (aligned with proposed P9.3c on `task/p9.3c-finance-projection-ingress`).** Confirmed: `/api/finance/v1/groups/{groupId}/internal/events/` with the V1 sub-paths `group-created`, `member-added` and `member-removed`. The prefix is one constant in P9.6a and one in P9.6b.
- **OQ-5 - Resilience defaults (owner: task owner, refined in P9.6c/P9.4e).** Confirm initial connect and read timeouts, bulkhead size, breaker failure-rate threshold, minimum calls, window and open interval. Initial values are configuration, not contract; P9.4e measurements may change them.
- **OQ-6 - Request-body limit on the internal port (owner: task owner with P9.6b).** Traffic from P9.6b does not pass the public edge's 1 MiB limit. Decide whether the internal connector enforces the same limit (proposed: yes).
- **OQ-7 - Inbound TLS identity (owner: P9.2b4/b5).** Confirm the DNS names and certificate purpose for the gateway's two connectors, and that P9.6b verifies the internal connector's certificate.

## Deferrals

Dynamic partition directory, shard-local ownership assertions, online resharding, mutual TLS, service mesh, distributed tracing and replacement of the public edge are outside this task.

# P9.2b6 - Composable inter-service HTTP middleware

**Status:** Proposed for H0 review. **Scope:** [P9.2b6](../backlog.md#p92---database-ownership-and-incremental-service-extraction). **Plan:** [Implementation plan](plan.md).

The [inter-service HTTP client](../../../architecture/inter-service-http.md) from P9.2b2/b3 already separates logical dispatch, attempts, signing, transport and response interpretation, but `DestinationRuntime` constructs a fixed chain and always creates a circuit breaker. The Finance Messaging Gateway (P9.6b) provides a concrete second composition: its HTTPS destination represents the routing gateway, not an individual Finance shard. Opening a destination-wide circuit because one shard is unavailable would suppress healthy shards as well. Broker recovery, rather than immediate HTTP retries, owns redelivery.

P9.2b6 makes the existing dispatch middleware dependency-injectable and configurable per destination. It preserves the client and authority contracts, supplies the gateway's required service-only composition, and leaves business protocol interpretation, broker recovery and shard routing to their existing owners.

## Starting point and dependencies

The merged P9.2b2/b3 revision (`abc86a82`, PR #69) is the baseline; rebase to the actual accepted main revision before implementation and verify the unchanged tests. The `sharewise-shared` artifact already contains the client, PKIX signer, shared JSON policy and typed response extension point. `InterServiceHttpClients` is the public composition entry. `DestinationRuntime` constructs the long-lived per-destination resources and wraps `PreparedAttemptHandler` in `CircuitBreakerHandler`, `RetryHandler` and `BulkheadHandler`. `RetryHandler` also owns interruption checks, attempt guard invocation and attempt counting; those responsibilities cannot disappear when retry is disabled.

P9.6b uses this task's accepted infrastructure, not a separately maintained HTTP/JWT stack. P9.3c receiver implementation can proceed independently; real broker-to-Finance integration requires the shared-client composition and verified HTTPS (P9.2b5). Neither the gateway itself nor the projection endpoints need to be implemented in this preparation.

## Architectural decisions

### D1 - Compose typed middleware at the destination boundary

Compose a chain from injected, ordered middleware factories at client/destination construction. Preserve the existing two continuation types and lifetimes: logical-call middleware wraps the whole dispatch, while attempt middleware runs afresh for every permitted network attempt. A retry re-enters the complete attempt pipeline, not merely the network transport. The mandatory terminal attempt still prepares a fresh service credential, sends a bounded cancellable HTTPS request and interprets its response; these are not optional user-configurable middleware. Keep origin validation, serialized-body and delegated-credential capture, and the initial pre-execution guard before dispatch.

```mermaid
flowchart TD
    F[Injected middleware factories] --> C[Pipeline composer]
    PA[Destination A policy] --> C
    PB[Destination B policy] --> C
    C --> A[Destination A pipeline and resources]
    C --> B[Destination B pipeline and resources]
    A --> SA[Independent bulkhead and breaker]
    B --> SB[Independent bulkhead, breaker disabled]
```

Factories provide a stable ID, execution scope (logical call or attempt) and numeric priority. Within each scope the lower priority is the outer handler. Registration order must not affect execution. Built-in IDs and priorities have one canonical definition; reject duplicate IDs and ambiguous priorities in a scope, missing mandatory components and incompatible composition before exposing a client. Validate the built-in ordering constraints; an ordering mechanism is not permission to move retry inside the circuit breaker, move the bulkhead inside retry or bypass preparation/guards. Prefer a small typed composition API over an extensible plugin framework, arbitrary string-based policy lookup, reflection or a generic handler/context bag.

Factories are injected into the composer, not discovered in each request. Compose the same standard factory set through the existing public factory entry for existing hosts; a DI host may supply the registered factories at its composition root. Keep the composition usable without a Spring application context or a relational host. Do not expose internal implementation packages as consumer APIs or allow middleware configuration to substitute an unverified transport or bypass credential admission. The precise class decomposition and priority numbers are implementation choices; the following is the ordering contract, not a file-by-file prescription.

```mermaid
flowchart TD
    Capture[Validate, guard and capture call] --> Bulk[Logical: bulkhead]
    Bulk --> Retry[Logical: retry or single-attempt bridge]
    subgraph Attempt[Mandatory attempt lifecycle]
        Guard[Interrupt, guard, count attempt] --> CB[Optional: circuit breaker]
        CB --> Sign[Prepare fresh Service JWT and request]
        Sign --> Wire[Cancellable bounded HTTPS exchange]
        Wire --> Classify[Response interpretation]
    end
    Retry --> Guard
    Classify --> Decision{Retry permitted?}
    Decision -->|Yes, after backoff| Guard
    Decision -->|No| Return[Return and release permit]
```

Short circuits and exceptions follow the existing result/cleanup contract. The single-attempt path executes the same mandatory lifecycle when the retry handler is omitted. Guard rejection still throws the guard-owned exception; interruption still prevents further attempts and preserves interrupt status. Count attempts at the existing boundary, including circuit short-circuits, not JDK connection dispatches.

### D2 - Select resilience with typed destination policies

Extend `DestinationResiliencePolicy` with an explicit disabled circuit-breaker alternative; preserve enabled settings, ranges, enabled defaults and existing callers. Zero additional retries already means one attempt: preserve that API and make retry middleware optional for that policy. Do not emulate a disabled breaker with an impractically high threshold, a permanently forced closed state, or an allocated but ignored breaker. A disabled breaker has no circuit permission, state, accounting or half-open behavior; a runtime with it disabled reports that fact accurately rather than pretending to be CLOSED. Keep the bounded worker executor and logical-call bulkhead in every supported composition. A configuration with retries enabled and breaker disabled remains valid and uses ordinary classified, replay-safe retry.

Each destination retains an immutable composition and independent connection resources, permits, workers and (where enabled) breaker state throughout the client lifetime. Inject reusable stateless factories and shared signing/trust dependencies, never singleton stateful middleware instances. Factory or client construction failure must release all previously acquired resources, including those of earlier destinations; shutdown and cancellation retain the current guarantees. No dynamic policy reload, per-request pipeline rebuild, per-shard discovery or registry of business destinations is required.

| Concern | Existing authority destinations | Messaging Gateway destination |
| --- | --- | --- |
| Authentication | Existing service-only or delegated intent | Service-only, own certified gateway identity, Finance audience |
| Bulkhead / worker bounds | Existing defaults and destination overrides | Explicit bounded policy sized to delivery concurrency |
| Retry | Existing transient-only, replay-safe retry | Zero additional attempts (broker owns recovery) |
| Breaker | Existing enabled default and accounting | Explicitly disabled (one URL, many shards) |
| Guards | Existing host-supplied checks, including active transaction guard | No relational transaction guard; mandatory technical lifecycle remains |

A gateway host creates the common PKIX signer and client from the existing `sharewise-shared` Maven artifact, selecting its capabilities explicitly rather than importing `SharedInfrastructureConfiguration` (which scans relational-host infrastructure). Support the service-only composition without a dummy user operation, fake user credential source, datasource or activated relational services; reuse existing public APIs where feasible. No new Maven library, independent signer or second HTTP transport is introduced. Gateway certificate provisioning, audience, typed fact/response DTOs and deployment wiring belong to P9.6b together with P9.3c/P9.2b5.

### D3 - Preserve all established security and resilience contracts

The [implemented HTTP architecture](../../../architecture/inter-service-http.md) and accepted [P9.2b2/b3 specification](../p9.2b2-b3-remote-authority/specification.md) remain authoritative for everything except the explicitly selectable middleware in D1/D2. Preserve synchronous public dispatch, configured HTTPS destination and exact recipient audience, PKIX identity and hot reload, fresh Service JWT per network attempt, the original direct IAM proof across allowed delegated retries, denial versus unavailability, typed response-contract correlation, strict bounded response parsing, timeout and cancellation and the JVM startup retry-policy contract. Do not expose raw bearer material or reclassify local errors as dependency failures.

The existing authority clients keep their signatures, defaults, deployment settings and behavior. Preserve initial and per-attempt guard checks on the caller thread even for one-attempt calls, whole-logical-call permits including backoff, per-attempt independent circuit accounting when enabled, neutral outcomes and the half-open single-trial rule. A classified replay-safe transient failure may retry only while additional attempts remain; each network attempt gets a new configured timeout. Uncertain calls never replay automatically. Disabled breaker does not mean disabled transport error classification; disabled retry does not mean disabled guard, signing or cancellation. The gateway applies its own broker recovery policy to the shared typed result and validated problem code. A malformed response is never acknowledged by the client as correlated success.

## Acceptance criteria

Use deterministic Unit tests for composition, state and policy behavior with controlled continuations, plus representative actual signed HTTPS exchanges and existing remote-authority E2E against PostgreSQL. Do not rely on narrow wall-clock margins to prove handler order or policy. The gateway and broker are not prerequisites for these checks.

| ID | Scenario | Evidence |
| --- | --- | --- |
| P92B6-T01 | Register factories in different orders; introduce duplicate IDs/priorities, missing mandatory composition or invalid built-in order. | Same valid chain and invocation trace for each order; invalid composition fails at construction rather than dispatch. |
| P92B6-T02 | Existing enabled defaults, successful attempt, retryable failed then successful attempt, open/half-open breaker, interruption and guard rejection. | Preserve logical-call permit lifetime, guard ordering, attempt counts, fresh per-attempt signing and classified circuit accounting; existing tests remain green. |
| P92B6-T03 | Configure zero retries with both enabled and disabled breaker; supply a guard that passes initial capture but rejects the attempt, an initially rejecting guard, and a pre-interrupted caller, then valid request. | No replay or dispatch on rejection/interruption; both guard boundaries run on the caller thread even without retry; valid call sends once and receives ordinary typed result. |
| P92B6-T04 | Breaker disabled, retry enabled, classified transient followed by success; also exercise uncertain, protocol and nonretryable outcomes. | Correct retry decisions and fresh credentials; no circuit admission or accounting; no retry when forbidden. |
| P92B6-T05 | Two logical Finance groups at one HTTPS destination, one returning repeated retryable errors beyond the default breaker threshold; interleave healthy requests, including concurrent bounded calls. | Every permitted healthy call reaches provider and succeeds; failed group remains classified unavailable, no global circuit-open; bounded worker/permit behavior and cancellation of a stalled exchange remain intact with the breaker disabled. Distinguish shared-client evidence from later real shard/broker acceptance. |
| P92B6-T06 | Two configured destinations with different policies; concurrent dispatch and failure; reject invalid config or fail resource/factory construction after a prior destination; close client. | Independent destination state, resources cleaned on construction failure/shutdown, no leak or permit loss on any exit. |
| P92B6-T07 | Compose public service-only client with real gateway-shaped PKIX identity, test CA and HTTPS fixture, without relational context. | Verified identity/audience and new JTI per call, no delegated credential, actual typed success and validated status/problem code, invalid TLS rejected, reload behavior preserved; no second signer/transport. |
| P92B6-T08 | Existing IAM/Groups remote clients, including actual delegated provider calls and negative paths. | Existing exact proof forwarding, audience binding, transaction guard, response correlation and failure outcomes unchanged; real remote adapters selected, not local fallback. |

**Out of scope:** broker retry/acknowledgment, Finance projection ingress, gateway host implementation, TLS provisioning beyond existing test fixtures, changing authority endpoint business contracts, generic DI framework, new dependency artifacts, metrics redesign or reworking the cancellation mechanism.

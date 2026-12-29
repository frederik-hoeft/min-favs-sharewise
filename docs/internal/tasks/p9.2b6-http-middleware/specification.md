# P9.2b6 - Composable inter-service HTTP middleware

**Status:** H0 accepted. **Scope:** [P9.2b6](../backlog.md#p92---database-ownership-and-incremental-service-extraction). **Plan:** [Implementation plan](plan.md).

The [inter-service HTTP client](../../../architecture/inter-service-http.md) already separates logical dispatch, attempts, signing, transport and response interpretation, but `DestinationRuntime` constructs a fixed chain and always allocates a circuit breaker. The Finance Messaging Gateway (P9.6b) is a second composition of that client: its HTTPS destination is the routing gateway, which fans out to Finance shards. A destination-wide breaker that opens because one shard is unavailable would suppress healthy shards. Broker recovery, rather than immediate HTTP retries, owns redelivery.

P9.2b6 makes dispatch middleware independently implemented building blocks, assembled once at client construction. A thin composer enforces only scope cardinality. Each factory owns its configuration, dependencies and whether it is terminal. Published factory sets encode current domain policy so existing authority hosts keep today's chain without assembling handlers by hand. The client, remote-port and verify-route contracts stay the same. Business protocol interpretation, broker recovery and shard routing stay with their owners.

## Starting point and dependencies

The merged P9.2b2/b3 revision (`abc86a82`, PR #69) is the baseline; rebase to the actual accepted main revision before implementation and verify the unchanged tests. The `sharewise-shared` artifact already contains the client, PKIX signer, shared JSON policy and typed response extension point. `InterServiceHttpClients` is the public composition entry. `DestinationRuntime` owns per-destination JDK client, worker pool and the hardcoded wrapper chain `BulkheadHandler` → `RetryHandler` → `CircuitBreakerHandler` → `PreparedAttemptHandler`. `RetryHandler` also owns interruption checks, attempt-guard invocation and attempt counting; those responsibilities belong on their own attempt handler so omitting retry does not drop them.

P9.6b uses this task's accepted infrastructure, not a separately maintained HTTP/JWT stack. P9.3c receiver implementation can proceed independently; real broker-to-Finance integration requires the shared-client composition and verified HTTPS (P9.2b5). Neither the gateway itself nor the projection endpoints are implemented here.

## Architectural decisions

### D1 - Compose typed factories at the destination boundary

The client remains a long-lived, destination-scoped facade. Factories are registered once when the client is built. Spring may supply them, ordered by priority; the runtime does not depend on Spring and does not interpret handler configuration. Composition is not rebuilt per request.

Two continuation types already exist and stay the composition API: `LogicalDispatch` covers one logical call and returns `Result`; `AttemptDispatch` covers one network attempt and returns `AttemptOutcome`. A retry re-enters the complete attempt chain, including a fresh Service JWT and a full per-attempt timeout, not merely the socket send.

Three factory kinds fold into one pipeline. The composer sorts each list by numeric priority (lower is outer) so registration order does not affect execution, then:

1. folds attempt factories inside-out, passing `Optional.empty()` to the innermost and `Optional.of(inner)` to the rest
2. gives that chain to the single logical-to-attempt adapter
3. folds logical factories around the adapter, each receiving the inner `LogicalDispatch` (always present: at minimum the adapter)

| Factory kind | Composer cardinality | `next` |
| --- | --- | --- |
| Logical handler | zero or more | `LogicalDispatch` (always the adapter or an inner logical handler) |
| Logical-to-attempt adapter | exactly one | the folded `AttemptDispatch` chain |
| Attempt handler | at least one | `Optional<AttemptDispatch>` |

The composer rejects duplicate factory identities, duplicate priorities within a scope, two adapters, zero adapters, or zero attempt handlers. Equal priorities do not fall back to registration order. It does not classify terminal versus wrapper, does not require bulkhead, retry, gate or breaker, and does not read `DestinationResiliencePolicy`. Attempt factories receive `Optional` next and enforce their own emptiness rule: a wrapper given empty next fails in that factory; a terminal given a present next fails in that factory. A missing terminal therefore surfaces as empty next at a wrapper. Logical factories always receive a non-null next.

Factories are independently constructible and testable. Each may close over its own configuration and dependencies (policy slice, guards, signer, `HttpClient`). Per-destination state such as a semaphore or circuit breaker is created when that factory runs for that destination. Shared signing and TLS trust remain host-level collaborators. Construction failure still closes runtimes already acquired for earlier destinations.

Origin validation, body serialization, delegated-credential capture and the initial pre-execution guards stay on `InterServiceHttpClient` before the pipeline. They are client behavior, not a handler. Internal packages stay unpublished. Middleware cannot bypass credential admission or replace HTTPS with an unverified transport unless a host deliberately registers a different attempt factory that still satisfies that factory's own contract when next is empty.

The following handlers are the building blocks the published sets use. Exact type names for new types are an implementation choice; existing handler classes are reused where they already match a role.

| Role | Kind | Own `next` rule | Owns |
| --- | --- | --- | --- |
| Bulkhead | logical | inner logical dispatch | fail-fast permit for the whole logical call, including inner backoff |
| Retry | adapter | attempt chain from the adapter slot | classified replay-safe extra attempts and backoff; `maxRetries >= 1` |
| Once | adapter | same | a single invocation of the attempt chain |
| Attempt gate | attempt | require present | interrupt, per-attempt guards, attempt counting |
| Circuit breaker | attempt | require present | permission and classified accounting; allocates a breaker because this factory runs |
| Prepared attempt | attempt | require empty | fresh Service JWT, bounded cancellable HTTPS, response interpretation |

Retry does not own guards or attempt counting, so omitting it does not drop those checks. A half-open probe that must not be retried is a non-retryable `AttemptOutcome` from the breaker handler; retry does not inspect circuit state.

```mermaid
flowchart TD
    F["Priority-ordered factories<br/>Spring beans or explicit list"] --> C[Composer]
    C -->|"0..n logical"| L["Fold required next"]
    C -->|"exactly one adapter"| X["Logical to attempt"]
    C -->|">=1 attempt"| A["Fold Optional next<br/>innermost next is empty"]
    L --> R["Per-destination runtime"]
    X --> R
    A --> R
```

### D2 - Factory sets encode domain policy

Current authority and gateway recipes are **published factory sets**, not flags on a handler that is always present. Omitting a factory is how a destination has no retry loop and no circuit. Do not add a disabled-breaker sentinel, allocate an ignored breaker, or force a permanently closed state.

`InterServiceHttpClients.create` keeps its public signature and installs the **authority** set, which reproduces today's chain:

```text
logical:  bulkhead
adapter:  retry when DestinationResiliencePolicy.retry().maxRetries() >= 1, otherwise once
attempt:  gate → circuit breaker → prepared attempt
```

A second published **service-delivery** set is what P9.6b consumes:

```text
logical:  bulkhead
adapter:  once
attempt:  gate → prepared attempt
```

Bulkhead appears in both sets because those domain contracts want bounded logical-call concurrency. The composer would accept a pipeline without it. The JDK worker pool size is a separate runtime setting from bulkhead permits; each factory set chooses values that make sense together (the authority and service-delivery sets use the same bound for both). Changing one does not rewrite the other.

`DestinationResiliencePolicy` remains the settings bag on `HttpDestination`. Factories that are registered read the slice they own (`retry()`, `bulkhead()`, `breaker()`, timeouts for the exchange). Unused slices on a destination whose set omitted the matching factory are irrelevant. The authority set maps `maxRetries == 0` to the once adapter so existing `withMaxRetries(0)` callers stay valid; the retry adapter itself requires at least one extra attempt.

| Concern | Authority set | Service-delivery set |
| --- | --- | --- |
| Authentication | Existing service-only or delegated intent | Service-only, gateway identity, Finance audience |
| Logical handlers | Bulkhead | Bulkhead |
| Adapter | Retry or once from `maxRetries` | Once |
| Attempt handlers | Gate, breaker, prepared attempt | Gate, prepared attempt |
| Guards | Host-supplied, including the active-transaction guard | No relational transaction guard; the gate still runs |

A gateway host creates the PKIX signer and client from `sharewise-shared`, listing the service-delivery factories explicitly rather than importing `SharedInfrastructureConfiguration`. Service-only composition does not require a dummy user operation, fake credential source, datasource or activated relational services. No new Maven library, independent signer or second HTTP transport is introduced. Gateway certificate provisioning, audience, typed fact/response DTOs and deployment wiring belong to P9.6b together with P9.3c/P9.2b5.

Each destination keeps an immutable composition and independent connection resources for the client lifetime. There is no dynamic policy reload, per-request pipeline rebuild, per-shard discovery or registry of business destinations.

### D3 - Preserve established security and resilience contracts

The [implemented HTTP architecture](../../../architecture/inter-service-http.md) and accepted [P9.2b2/b3 specification](../p9.2b2-b3-remote-authority/specification.md) remain authoritative for everything except how the dispatch chain is assembled. Preserve synchronous public dispatch, configured HTTPS destination and exact recipient audience, PKIX identity and hot reload, fresh Service JWT per network attempt, the original direct IAM proof across allowed delegated retries, denial versus unavailability, typed response-contract correlation, strict bounded response parsing, timeout and cancellation, and the JVM startup retry-policy contract. Do not expose raw bearer material or reclassify local errors as dependency failures.

Existing authority clients keep their signatures, defaults and behavior through the authority factory set. Initial and per-attempt guard checks still run on the caller thread for one-attempt calls; a whole-logical-call bulkhead permit still covers backoff when that handler is present; per-attempt circuit accounting still applies when the breaker factory is present, including neutral outcomes and the half-open single-trial rule. A classified replay-safe transient failure retries only while extra attempts remain. Uncertain calls never replay automatically. Omitting the breaker does not disable transport error classification; omitting retry does not disable the gate, signing or cancellation. The gateway applies broker recovery to the shared typed result and validated problem code. A malformed response is never correlated success.

## Acceptance criteria

Use deterministic Unit tests for composition and handler behavior with controlled continuations, plus representative signed HTTPS exchanges and existing remote-authority E2E against PostgreSQL. Do not rely on narrow wall-clock margins to prove order or policy. The gateway and broker are not prerequisites for these checks.

| ID | Scenario | Evidence |
| --- | --- | --- |
| P92B6-T01 | Register factories in different orders; duplicate IDs or priorities in a scope, two adapters, zero attempt handlers, or an attempt wrapper given empty next. | Same valid chain and invocation trace for each order; invalid composition fails at construction rather than dispatch; emptiness violations fail inside the offending factory. |
| P92B6-T02 | Authority set: existing defaults, successful attempt, retryable failed then successful attempt, open/half-open breaker, interruption and guard rejection. | Preserve logical-call permit lifetime, guard ordering, attempt counts, fresh per-attempt signing and classified circuit accounting; existing tests remain green. |
| P92B6-T03 | Service-delivery set (once adapter, no breaker factory): a guard that passes initial capture but rejects the attempt, an initially rejecting guard, a pre-interrupted caller, then a valid request. | No replay or dispatch on rejection/interruption; both guard boundaries run on the caller thread; valid call sends once and receives an ordinary typed result; no breaker object or circuit diagnostics. |
| P92B6-T04 | Authority-style retry adapter without a breaker factory; classified transient followed by success; also uncertain, protocol and non-retryable outcomes. | Correct retry decisions and fresh credentials; no circuit admission or accounting; no retry when forbidden. |
| P92B6-T05 | Service-delivery set: two logical Finance groups at one HTTPS destination, one returning repeated retryable errors beyond the default breaker threshold; interleave healthy requests, including concurrent bounded calls. | Every permitted healthy call reaches the provider and succeeds; the failed group remains classified unavailable; no circuit-open; bounded worker/permit behavior and cancellation of a stalled exchange remain intact. Distinguish shared-client evidence from later real shard/broker acceptance. |
| P92B6-T06 | Two configured destinations with different factory sets or policy slices; concurrent dispatch and failure; reject invalid composition or fail resource/factory construction after a prior destination; close client. | Independent destination state; resources cleaned on construction failure and shutdown; no leak or permit loss on any exit. |
| P92B6-T07 | Compose the public service-only client with the service-delivery set, real gateway-shaped PKIX identity, test CA and HTTPS fixture, without a relational context. | Verified identity/audience and new JTI per call, no delegated credential, actual typed success and validated status/problem code, invalid TLS rejected, reload behavior preserved; no second signer/transport. |
| P92B6-T08 | Existing IAM/Groups remote clients, including actual delegated provider calls and negative paths. | Existing exact proof forwarding, audience binding, transaction guard, response correlation and failure outcomes unchanged; real remote adapters selected. |

**Out of scope:** broker retry/acknowledgment, Finance projection ingress, gateway host implementation, TLS provisioning beyond existing test fixtures, changing authority endpoint business contracts, a generic plugin framework, new dependency artifacts, metrics redesign or reworking the cancellation mechanism.

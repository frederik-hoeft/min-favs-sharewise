# Inter-service HTTP

ShareWise uses synchronous authenticated HTTPS when an application operation needs an observation or capability owned by another service. The client in `shared::http` provides the common transport, credential handling and resilience mechanisms. It does not own the other service's business contract or decide when an operation requires a remote call. Those decisions belong to the consumer and the authority behind the published port.

The client and the remote IAM and Group authority adapters are implemented. The production modulith composes local authority ports; independently addressed HTTPS test compositions exercise the remote adapters. Standalone production hosts and Finance messaging/shard routing belong to the wider [microservice transition](../internal/integration/phase-9-foundation.md). A remote response provides no distributed atomicity or continuing guarantee about the provider's state.

## Composition and ownership

The [host](../architecture.md#physical-artifacts-and-composition) selects the local or remote implementation of each authority port at composition time. The remote adapter lives in the authority's client library and depends on the shared HTTP contract, not the authority's application services or database. A local implementation is not a fallback for an unavailable remote one.

A host defines named clients through `InterServiceClientDefinition`. The client name is a local composition key, independent of the caller's certified identity, the destination's logical ID and its audience. Each definition supplies the calling service identity, transport trust-anchor PEM bundle, clock, execution guards, whether to capture operation-admitted user credentials, and its destinations. Each client has at least one destination. Within each client, every `HttpDestination` has a unique `DestinationId`, HTTPS base URI, recipient audience, delegation permission and resilience policy.

The host explicitly imports `InterServiceHttpClientsConfiguration`, registers a definition through an `@InterServiceClient("name")`-annotated `@Bean` method and contributes middleware registrations through Spring. The qualifier must match the name carried by the returned definition. The composition infrastructure groups contributions by client name and creates one qualified singleton `InterServiceHttpClient` per definition using a single resolvable host signing service shared across clients. Consumers inject the desired client with `@InterServiceClient("name")`; IAM and Group remote authority adapters use the well-known `authority` client and require the corresponding destination at startup. A verification-only host need not import outbound composition or register an outbound signer.

One peer may expose endpoints with different delivery contracts. For example, a host can use the same destination ID and HTTPS origin in an authority client and a delivery client without sharing their resilience state. The diagram illustrates this separation; it is not a deployed service topology.

```mermaid
flowchart TB
    Host["Host composition"] --> Definitions["Named definitions and middleware registrations"]
    Definitions --> Authority["authority client"]
    Definitions --> Delivery["delivery client"]
    ConsumerA["Authority adapter"] -->|qualified injection| Authority
    ConsumerB["Delivery adapter"] -->|qualified injection| Delivery
    Authority --> InstanceA["Peer runtime: authority"]
    Delivery --> InstanceB["Peer runtime: delivery"]
    InstanceA -->|HTTPS| Peer["Same peer"]
    InstanceB -->|HTTPS| Peer
```

The destination map, policies and middleware registrations are fixed at construction. Each client owns a runtime for every configured destination, including its own JDK HTTP client, bounded worker executor and composed handler chain. Stateful middleware allocates its resources per destination runtime, not per factory bean or peer identity. Thus two clients addressing the same peer have independent pools, bulkheads and (where installed) circuit breakers. Resources are reused across operations and closed with their owning client at shutdown; failed construction closes resources already acquired. Runtime state is process-local, not a distributed circuit breaker or cluster-wide concurrency quota.

## Call preparation and authentication

An adapter selects a configured destination and supplies an `InterServiceCall`: HTTP method, destination-relative absolute path, optional JSON body, authentication intent and explicit replay safety. Callers do not choose a full URL, arbitrary audience or authorization headers. The client restricts paths and verifies the resolved origin, uses only configured HTTPS destinations with certificate and hostname verification, and disables redirects and implicit proxy retargeting. Its TLS trust is established from the configured Transport CA bundle at construction.

Transport authentication and application credential admission serve different purposes. TLS authenticates the destination DNS identity and protects the exchange; a Service JWT identifies the calling logical service and its certified deployment identity. Its signature is rooted in the separate Credential Signing CA. The receiver still verifies the credential profile and the route's allowed logical principal and exact recipient audience. See [verified credentials](verified-credentials.md#jwt-verification-and-credential-binding) and [request admission](verified-credentials.md#from-inbound-request-to-operation-identity) for the trust and provenance model.

| Authentication intent | Primary bearer | Additional evidence |
| --- | --- | --- |
| `SERVICE_ONLY` | Fresh Service JWT for the configured recipient | None |
| `DELEGATED` | Fresh Service JWT for the configured recipient | Original directly admitted IAM compact in `ShareWise-Delegated-Authorization: Bearer …` |

Service-only authentication is independent of whether the originating operation has a user identity. Delegation requires client-level user-credential capture, destination permission and an available original directly admitted IAM credential, obtained through the `DirectUserCredentialSource` abstraction. Anonymous, service-only and already mediated caller evidence cannot supply that proof. There is no fallback from a failed delegated call to service-only authentication, no re-signing of user evidence and no multi-hop delegation. Retained compact credentials remain opaque infrastructure material rather than application claims.

The facade resolves the destination, enforces execution guards, and captures the serialized request body, the exact delegated credential when requested, and the response contract once on the originating operation thread. Each attempt reaching the prepared terminal handler prepares a fresh Service JWT with the host's deployment credentials and configured destination audience; dispatched retries use the same captured body and original IAM compact but a newly issued Service JWT. The provider verifies both credentials independently on each request, so a valid originally admitted user proof can expire before a later attempt.

## Execution and transaction boundaries

The application-facing API is synchronous. Request preparation, operation-local credential resolution, signing and response interpretation run in the calling operation; only the network exchange uses JDK asynchronous I/O. Transport workers do not inherit the application DI scope or resolve its services.

Host-composed `PreExecutionGuard` checks are read-only. The facade runs them before preparation; both supported middleware templates include an attempt gate that rechecks them before every application attempt, including retries. A rejected invariant throws the guard-owned exception and is not classified as an HTTP denial or dependency failure. Transaction-aware hosts compose the active database transaction guard. Database-independent hosts omit it, so the shared client does not depend on database or broker transaction semantics.

Synchronous authority calls take place outside the consumer's active transaction segments. The authority evaluates its own state and completes its own transaction before returning. The consumer revalidates mutable local preconditions in any subsequent write segment; a valid response does not imply a cross-context lock. See the [transaction architecture](transactions.md#architectural-boundaries) for the consistency contract.

## Dispatch and resilience

### Middleware composition

The dispatch chain separates a logical call from an individual network attempt. Logical handlers wrap an adapter that controls how often the attempt pipeline runs. Attempt handlers operate on one application attempt, and the final handler completes it without invoking a continuation. The public middleware SPI publishes factory, continuation, registration and outcome contracts; the prepared request bytes, raw credentials, response contract and underlying transport remain private to the client.

```mermaid
flowchart LR
    Call["Captured logical call"] --> Logical["Logical wrappers"]
    Logical --> Adapter["Logical-to-attempt adapter"]
    Adapter --> Attempt["Attempt wrappers"]
    Attempt --> Terminal["Terminal handler"]
    Terminal --> Peer["HTTPS peer"]
    Terminal -. outcome .-> Adapter
    Adapter -. optional next attempt .-> Attempt
```

Hosts register `LogicalHandlerRegistration`, `LogicalAttemptAdapterRegistration` and `AttemptHandlerRegistration` beans independently of the client definition. Independent factories can be ordinary DI components with constructor-injected dependencies; templates may construct dependency-free factories directly. A registration associates a factory with a client name and a stable handler ID; logical and attempt registrations also carry an integer priority. Lower priorities wrap higher ones and execute first. IDs and priorities must be unique within the respective category of a client, not globally. A factory can participate in multiple clients at different priorities. Grouped contributions use `MiddlewareContribution`; they expand into the same ordinary registrations. A plain list-valued bean is not implicitly expanded.

A valid chain has zero or more logical wrappers, exactly one logical-to-attempt adapter and at least one attempt handler. Spring assembly rejects unknown targets, duplicate definitions and qualifier collisions; the composer validates cardinality and registration uniqueness, then sorts and folds the chain at construction. Logical factories always receive a continuation. Attempt factories receive an optional continuation: a wrapper must require a present continuation, while a terminal must require an empty one. Even an otherwise unique registration placed inside the terminal violates its continuation contract. Factories must allocate destination-local mutable state when invoked, and handlers must pass the same dispatch call to their continuation.

Registering middleware is a trusted host composition capability, of the same kind as selecting local versus remote authority ports. The published SPI lets the host supply logical wrappers, the adapter and attempt handlers, including a terminal. The composer does not require particular implementations, so a cardinality-valid chain can omit the attempt gate or the prepared HTTPS terminal. Signing, transport and request-preparation collaborators stay unpublished and are supplied only to the internal prepared-attempt factory. Ordinary authority and delivery clients use the templates, which install the attempt gate and that terminal. Extra registrations on a templated client, and any fully custom chain, remain host-owned: they must preserve guard ordering, credential and transport boundaries, and replay safety.

### Middleware templates

`HttpMiddlewareTemplates` supplies two reusable registration sets. A template is a convenience for contributing factories to a named client, not a pipeline mode or a list of mandatory instances with enable flags. Compose additional non-conflicting registrations in the same context; do not install both complete templates on one client.

| Stage | Authority | Service delivery |
| --- | --- | --- |
| Logical wrapper | Fail-fast bulkhead | Fail-fast bulkhead |
| Logical-to-attempt adapter | Retry when policy and outcome permit, otherwise once | Once |
| Attempt wrappers | Attempt gate, circuit breaker | Attempt gate |
| Terminal | Prepare authenticated request, perform bounded HTTPS exchange, interpret response | Same terminal |

The authority template isolates synchronous verification dependencies from repeated transient failures. The service-delivery template is intended for consumers whose surrounding delivery mechanism owns recovery: it dispatches at most one application attempt and has no circuit-breaker registration or state. A peer-wide circuit could otherwise suppress traffic for healthy groups behind the same routing destination when one shard fails. This template does not by itself establish service-only authentication; the host configures the destination and client to disallow delegation. Actual Finance broker delivery and mixed-shard acceptance are separate integration tasks.

The authority path below illustrates how the retry adapter operates within the logical bulkhead. The delivery path uses the same gate and terminal, without circuit permission, accounting or a retry loop.

```mermaid
flowchart TB
    Capture["Validate, check guards and capture call"] --> Permit{"Bulkhead permit?"}
    Permit -->|no| Busy["Return unavailable: bulkhead"]
    Permit -->|yes| Retry["Authority adapter"]
    subgraph Attempt["One application attempt"]
        Guard["Recheck execution guards"] --> Breaker{"Circuit permission?"}
        Breaker -->|yes| Sign["Prepare request and sign fresh Service JWT"]
        Sign --> Transport["Cancellable bounded HTTPS exchange"]
        Transport --> Classify["Interpret wire response or transport failure"]
        Classify --> Account["Complete circuit accounting"]
    end
    Retry --> Guard
    Breaker -->|no| Finish["Return outcome / release permit"]
    Account --> Decision{"Replay-safe, retryable, attempts remain, not a half-open probe?"}
    Decision -->|yes| Backoff["Bounded backoff"]
    Backoff --> Guard
    Decision -->|no| Finish
```

Local failures and exceptions short-circuit the appropriate handlers; acquired permits are released on every final path, including guard rejection and interruption. After initial call capture, the bulkhead is a fail-fast semaphore held for the **whole dispatch lifetime**, including per-attempt signing and any retries or backoff. It does not queue callers waiting for capacity. The client's worker executor also has bounded capacity; local saturation is not evidence that the peer is unhealthy.

When installed, the circuit breaker (Resilience4j) measures classified dependency outcomes for individual attempts, not the final result of a logical call. A transient failure followed by a successful retry contributes one failed and one successful exchange. A closed circuit permits attempts; an open circuit rejects without contacting the peer. After the configured open wait, half-open trials test recovery without performing further logical retries. Admission and completion accounting share a short synchronization boundary: outstanding attempts settle before a new recovery trial begins, so stale completions cannot decide a later half-open trial. Network work stays outside that lock. The breaker uses failure-rate accounting; the configured slow-call threshold is intentionally outside ordinary network-attempt durations. Upstream slowness is handled by the network timeout.

### Timeout and cancellation

Every dispatched network attempt receives its own configured request timeout. The wait covers the connection (subject also to a separate connect timeout), request transfer, response headers and consumption of the complete bounded body. Serialization, signing, certificate reload, response interpretation and retry backoff are outside the network budget. There is no shared shrinking deadline across retries and no hard end-to-end latency SLA.

The transport uses the JDK request timeout for connection and header progress and a bounded wait on the asynchronous response including its body. The latter is necessary because JDK 25 stops the native request timer on receipt of headers. Both use the configured timeout; cancellation coordination does not deliberately extend the accepted response window. On expiry, the client cancels the exchange and aborts the body subscription. Interruption also cancels both, preserves the caller's interrupt status and prevents retry. Cancellation initiates local transport cleanup; it cannot establish that the receiver never executed the request or rolled back its work.

Response bodies are limited to 8 KiB, including errors and chunked responses. The body subscriber cancels on overflow rather than draining an unbounded upstream response. The client classifies overflow as a dependency protocol failure and retains the observed HTTP status.

### Replay safety

When the retry adapter is installed, retry eligibility is a property of the operation's semantics, not an inference from the HTTP status or method alone. The authority verification POSTs are explicitly replay-safe because they read current state without producing a business mutation. Their retries never replay the consumer's enclosing write. Ordinary mutation POSTs are uncertain and are not automatically repeated after timeout, disconnect or an apparent proxy failure. An uncertain outcome may mean the server already executed the command.

In the authority template, each retry requests its own circuit permission and, if permitted, signs again and receives a full per-attempt network timeout. Only classified transient dependency failures qualify; circuit-open or bulkhead rejections, protocol failures, ordinary admission failures and local errors do not. Half-open probes are single-attempt calls regardless of the operation's replay classification.

### Transport replay

The underlying JDK client can perform retries independently of the application pipeline. The JVM must launch with `jdk.httpclient.disableRetryConnect=true` and `jdk.httpclient.enableAllMethodRetry=false`. JDK 25 captures these settings when its internal exchange machinery initializes. The host/client validates the live properties rather than mutating them or forcing that initialization; validation cannot retrospectively prove their original values. See [development launch instructions](../development.md#build-test-and-run).

A residual GET/HEAD retry on a stale keep-alive connection remains possible. An uncertain call cannot use GET or HEAD, so that residual behavior cannot replay an uncertain operation. The application attempt count and circuit accounting describe application-managed attempts; they are not a count of every underlying connection-level dispatch.

## Response interpretation and failure semantics

A completed exchange is not necessarily a meaningful business result. The shared client validates the wire representation first, then uses the caller's `ResponseContract<T>` to determine whether a candidate success is valid or an error is a recognized authority denial. The standard `JsonResponseContract` accepts HTTP 200 with the application/json media type and a nonempty, strictly decoded response; authority adapters additionally correlate the response with the request and admitted subject. Shared infrastructure does not know which identity, membership or business state is valid.

The response pipeline has fixed precedence:

- Reject overflow and present-but-invalid or ambiguous Content-Type before any success or denial mapping.
- Interpret 2xx through the caller's success contract; reject unexpected status, media type, malformed data or failed correlation as a protocol failure. Redirects fail closed.
- For remaining errors, decode a nonempty claimed `application/problem+json` document once, validate recognized members (including any body status against the wire status), and reject malformed representations. Otherwise pass the valid problem code, if present, with the wire status to the caller's denial contract.
- Interpret unrecognized outcomes by their wire status. Ordinary proxy error pages and empty bodies can still carry a transient status without establishing a domain denial.

A valid authoritative denial shows that the dependency responded correctly, unlike a capability admission rejection or an unusable reply. An expected domain observation can therefore be a healthy exchange even when it does not permit the consumer's operation. The following table describes attempt classification; retry and circuit accounting apply only if the corresponding middleware is installed. Retry eligibility remains subject to replay safety, the remaining attempt count and, where applicable, circuit permission.

| Outcome | Result / interpretation | Retryable outcome | Circuit accounting (if present) |
| --- | --- | --- | --- |
| Validated success | Typed response | No | Success |
| Recognized authority denial | `Denied` | No | Success |
| Network timeout, transient non-TLS I/O failure, ordinary 502/503/504 | `Unavailable` | Yes | Failure |
| Other remote 5xx, invalid/mismatched success, malformed or oversized response, unexpected redirect, TLS failure (including trust/hostname failures) | `Unavailable` | No | Failure |
| Ordinary 4xx, including unexpected 401/403/404 or 429 | `Unavailable`, not business denial | No | Neutral |
| Local preparation/signing, missing delegation, interruption, overload, circuit open | `Unavailable` | No | Neutral or no admission |

Proven protocol violations take precedence over status-only transient and neutral rules. Guards and invalid configuration are local invariant violations rather than authority results. Any acquired circuit permission is completed or released on exception paths.

The typed result preserves destination and, where a completed response permits it, wire status and validated problem code. Diagnostic reasons are stable, non-sensitive codes rather than exception messages or response text. For logical calls returning a result from the dispatch pipeline, the destination runtime logs the client name, configured destination ID, outcome category, application attempt count and breaker state (`none` when absent) (INFO for failures, DEBUG for success). The attempt count can include short-circuits that never reached the wire, and pre-dispatch failures or thrown guard exceptions need not produce a dispatch log. Credentials, bodies, user/group/session identifiers and signing material do not belong in diagnostics.

## Policy and configuration

Policies are scoped to a destination within a named client, so a slow authority cannot exhaust another destination runtime's logical-call permits or open its circuit. `DestinationResiliencePolicy` groups validated immutable timeout, retry, bulkhead and circuit-breaker settings. Its defaults are conservative starting values for the authority workload, not empirically tuned throughput targets:

| Policy | Defaults | Rationale |
| --- | --- | --- |
| Timeout | 2 s connect, 5 s request per attempt | Detect unreachable and stalled peers without charging local preparation. |
| Retry | 1 additional attempt, 50 ms backoff | Allow a short transient recovery while limiting amplification. |
| Bulkhead | 32 concurrent dispatched logical calls | Bound concurrent pressure on one dependency. |
| Worker executor | 32 workers, queue capacity 32 | Bound transport executor resources independently of the logical bulkhead. |
| Circuit breaker | 8 counted outcomes, minimum 4, failure threshold 50%; 5 s open wait, 1 half-open trial | Require a modest health sample, stop calls to a failing peer and probe conservatively. |

The canonical defaults and supported ranges live in [`DestinationResiliencePolicy`](../../src/backend/sharewise/shared/src/main/java/de/hsh/favs/sharewise/shared/infra/http/DestinationResiliencePolicy.java); the template IDs and priorities live in [`HttpMiddlewareTemplates`](../../src/backend/sharewise/shared/src/main/java/de/hsh/favs/sharewise/shared/infra/http/HttpMiddlewareTemplates.java). The host selects any destination-specific overrides. Retry count means additional attempts after the first; zero selects the once adapter in the authority template. The service-delivery template ignores retry and breaker settings because those concerns have no registrations there. Configuration is explicit rather than a dynamic policy registry. See [developer composition examples](../development.md#compose-inter-service-http-clients).

## Authority verification as a consumer

IAM and Group own their protocol DTOs, destination/route constants and remote response contracts in their respective client libraries. The receiving authority derives the subject exclusively from admitted evidence; its REST capability and local port use the same authority-owned operation rather than calling a topology-selected consumer port. Both verification endpoints also support direct self-scoped IAM callers. The authority route and domain semantics are described in [synchronous authority verification](verified-credentials.md#synchronous-authority-verification) and [Group issuance and freshness](distributed-authorization.md#issuance-and-freshness).

| Consumer | Port and authority | When consulted | Response correlation |
| --- | --- | --- | --- |
| Groups | `IdentityPort` → IAM | Definite missing caller projection on applicable writes | User and session |
| Finance | `GroupAuthorizationPort` → Groups | Archive authorization freshness | User and group; recognized current role |

Both adapters map a recognized denial to `INELIGIBLE` and an unusable or unavailable response to `UNAVAILABLE`. They preserve the independent domain decision: Finance can receive a valid non-admin membership response, which is a healthy exchange but does not authorize archive. The application fails closed when a current decision is needed. It neither manufactures a favorable result through a resilience fallback nor introduces a fresh synchronous lookup on every operation.

The production modulith selects local implementations, so deployed local smoke does not demonstrate remote communication. The [backend test architecture](tests.md) distinguishes transport tests using real HTTPS from remote-authority scenarios exercising receiving operations and PostgreSQL state. Broker delivery, shard routing and service-only projection endpoints are separate integration concerns; this document specifies the implemented generic client they can build upon.

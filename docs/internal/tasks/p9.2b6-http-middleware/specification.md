# P9.2b6 - Composable inter-service HTTP middleware

**Status:** H0 named-client D1/D2 accepted. S1–S3 under autonomous implementation. **Scope:** [P9.2b6](../backlog.md#p92---database-ownership-and-incremental-service-extraction). **Plan:** [Implementation plan](plan.md).

The [inter-service HTTP client](../../../architecture/inter-service-http.md) already separates logical dispatch, attempts, signing, transport and response interpretation. The Finance Messaging Gateway (P9.6b) is a second composition of that client: its HTTPS destination is the routing gateway, which fans out to Finance shards. A destination-wide breaker that opens because one shard is unavailable would suppress healthy shards. Broker recovery, rather than immediate HTTP retries, owns redelivery.

P9.2b6 makes dispatch middleware independently implemented building blocks, associated with a **named client** through typed registrations and folded once at client construction. A thin composer enforces only scope cardinality and registration-level order. Each factory creates a handler; it does not own client membership or priority. Authority and service-delivery behavior are reusable registration templates, not a closed recipe enum. The client, remote-port and verify-route contracts stay the same. Business protocol interpretation, broker recovery and shard routing stay with their owners.

## Starting point and dependencies

The merged P9.2b2/b3 revision (`abc86a82`, PR #69) is the product baseline. The task branch already extracted a cardinality-only composer, split retry from the attempt gate, and encoded two domain recipes as `InterServicePipeline`. That enum, together with factory-owned ids/priorities and an unqualified host `InterServiceHttpClient`, is the composition encoding this revision replaces.

The `sharewise-shared` artifact already contains the client, PKIX signer, shared JSON policy and typed response extension point. `InterServiceHttpClients` remains the non-Spring composition entry. `DestinationRuntime` owns the per-destination JDK client, worker pool and lifecycle. Retry no longer owns interruption checks, attempt-guard invocation or attempt counting; those live on the attempt gate so omitting retry does not drop them.

P9.6b uses this task's accepted infrastructure, not a separately maintained HTTP/JWT stack. P9.3c receiver implementation can proceed independently; real broker-to-Finance integration requires the shared-client composition and verified HTTPS (P9.2b5). Neither the gateway itself nor the projection endpoints are implemented here.

## Architectural decisions

### D1 - Named clients, registrations and a cardinality-only composer

The client remains a long-lived facade over one or more HTTPS destinations. Composition is assembled once, when that named client is built, and is not rebuilt per request.

Three layers stay distinct. A **factory** can create a handler and is independently constructible; as a Spring singleton it holds only shared dependencies and must not contain destination-local breaker or semaphore state. A **registration** associates that factory with one named client, a pipeline category, an identity and, for ordered categories, a numeric priority. A **handler instance** is the destination-local object created when the factory runs for one `HttpDestination` on one client. Client membership and ordering are properties of the registration, not of the factory. The same factory bean may occupy priority 0 on client A and priority 100 on client B.

A named client is a local composition key. It is not a service principal, credential audience or `DestinationId`. One named client carries a destination list, identity, trust, clock, guards, an optional user-credential source and one immutable middleware registration set. Middleware stays on registrations, not on the definition. A service-delivery client omits the credential source so it cannot capture delegated IAM material. Two named clients in the same Spring context may reuse the same `DestinationId`, HTTPS base URI and audience with different middleware. Isolation is the pair (named client instance, destination id). Consumers select a client by qualified constructor or bean-method injection. They do not look up clients by name at runtime and do not rely on `@Primary`.

Two continuation types remain the fold API: `LogicalDispatch` covers one logical call and returns `Result`; `AttemptDispatch` covers one network attempt and returns `AttemptOutcome`. A retry re-enters the complete attempt chain, including a fresh Service JWT and a full per-attempt timeout.

Three registration categories fold into one pipeline. The composer sorts each ordered category by the registration's priority (lower is outer) so neither Spring bean order nor factory identity controls execution, then:

1. folds attempt factories inside-out, passing `Optional.empty()` to the innermost and `Optional.of(inner)` to the rest
2. gives that chain to the single logical-to-attempt adapter
3. folds logical factories around the adapter, each receiving the inner `LogicalDispatch` (always present: at minimum the adapter)

| Category | Composer cardinality | `next` |
| --- | --- | --- |
| Logical handler | zero or more | `LogicalDispatch` (always the adapter or an inner logical handler) |
| Logical-to-attempt adapter | exactly one | the folded `AttemptDispatch` chain |
| Attempt handler | at least one | `Optional<AttemptDispatch>` |

The composer rejects duplicate identities or priorities **within one client and one category**, two adapters, zero adapters, or zero attempt handlers. The same identity or priority may appear on another client or in another category. Equal priorities do not fall back to registration sequence. The composer does not classify terminal versus wrapper, does not require bulkhead, retry, gate or breaker, and does not read `DestinationResiliencePolicy`. Attempt factories receive `Optional` next and enforce their own emptiness rule: a wrapper given empty next fails in that factory; a terminal given a present next fails in that factory. A missing terminal therefore surfaces as empty next at a wrapper. Logical factories always receive a non-null next.

Factory `create` receives the destination, `next`, and a destination-binding of every collaborator the factory must not capture at construction: at least transport, request preparation, client-level guards, closed/lifecycle state and any diagnostic sink. Shared dependencies stay on the factory. That binding is the same for Spring singletons and standalone registrations. The published SPI exposes only wrapper-safe members of the binding; `HttpClient`, request preparation, signer material and other terminal collaborators are supplied only to the unpublished prepared-attempt factory.

Origin validation, body serialization, delegated-credential capture and the initial pre-execution guards stay on `InterServiceHttpClient` before the pipeline. They are client behavior, not a handler. Construction failure still closes runtimes already acquired for earlier destinations on that client.

Spring discovers **registration beans** and named-client definitions by ordinary typed collection injection into a startup assembler. An independently imported configuration contributes an ordinary registration targeting an existing client without editing that client's definition or a central recipe switch. The assembler groups by explicit client name, flattens any contribution-bundle's explicit members (Spring does not flatten a `List`-valued bean into individual beans), and constructs long-lived named `InterServiceHttpClient` beans. It fails at startup on an unknown client name, a duplicate client definition, or a contribution that cannot be associated. Each client's immutable registration set is then passed to the composer, which enforces cardinality, duplicate id/priority in that client and category, and factory `next` rules. The assembler does not discover concrete factory beans indiscriminately. There is no hidden override, no global Spring `@Order`, and no `@Primary` fallback.

The assembler passes each client's immutable resolved registration set into the runtime through constructor injection. `DestinationRuntime` owns the JDK HTTP client, worker pool, lifecycle and per-destination binding. The composer only validates, orders and folds. Neither knows about Spring, templates, concrete handler classes or recipes, and neither resolves dependencies through `ApplicationContext` lookup. Production and tests share that path; non-Spring callers pass explicit registration lists.

`shared::http` publishes a deliberately narrow middleware SPI: client name and definition, the three registration types, factory interfaces without id or priority, the two continuations, `AttemptOutcome`, and the safe read-only call view wrappers need (public call, destination, attempt count). Continuations on the published SPI do not carry credential-bearing `PreparedCall`. Concrete handlers, `PreparedCall`, raw bearer material, signer and key material, `HttpClient` and unrestricted transport internals stay unpublished. Host modules implement wrapper factories against that view; `DestinationRuntime` supplies terminal collaborators only to the internal prepared-attempt factory. Registering an adapter, attempt wrapper or terminal is a trusted host composition capability. The composer enforces cardinality rather than particular implementations, so a syntactically valid chain can omit the attempt gate or prepared HTTPS terminal. Ordinary clients use the templates, which install both. The SPI is not a service locator. Business adapters choose which named client they talk through; domain code does not select middleware. No new service identity or audience model is implied.

The following handlers are the building blocks the templates use. Exact type names for new types are an implementation choice; existing handler classes are reused where they already match a role.

| Role | Kind | Own `next` rule | Owns |
| --- | --- | --- | --- |
| Bulkhead | logical | inner logical dispatch | fail-fast permit for the whole logical call, including inner backoff |
| Retry | adapter | attempt chain from the adapter slot | classified replay-safe extra attempts and backoff; `maxRetries >= 1` |
| Once | adapter | same | a single invocation of the attempt chain |
| Attempt gate | attempt | require present | interrupt, per-attempt guards, attempt counting |
| Circuit breaker | attempt | require present | permission and classified accounting; allocates a breaker because this factory runs |
| Prepared attempt | attempt | require empty | fresh Service JWT, bounded cancellable HTTPS, response interpretation |

Retry does not own guards or attempt counting, so omitting it does not drop those checks. A half-open probe that must not be retried is a non-retryable `AttemptOutcome` from the breaker handler; retry does not inspect circuit state. Policy-dependent adapter choice (retry versus once from `maxRetries`) belongs to the authority adapter factory, not to the runtime or composer.

```mermaid
flowchart TD
    Def["Named client definition"] --> Asm[Startup assembler]
    Tpl["Authority / delivery templates"] -->|"ordinary registrations"| Asm
    Ind["Independent registration beans"] --> Asm
    Asm -->|"immutable set per name"| Bean["Qualified InterServiceHttpClient"]
    Bean --> Rt["DestinationRuntime"]
    Rt --> C[Composer]
    C -->|"0..n logical"| L["Fold required next"]
    C -->|"exactly one adapter"| X["Logical to attempt"]
    C -->|">=1 attempt"| A["Fold Optional next"]
```

### D2 - Templates contribute ordinary registrations

Authority and service-delivery behavior are **reusable registration templates** for a supplied client name. They emit the same registration types an independent module would emit. There is no closed pipeline enum and no disabled-breaker sentinel. Omitting a registration is how a client has no retry loop and no circuit.

The authority template preserves today's chain: bulkhead; retry when `DestinationResiliencePolicy.retry().maxRetries() >= 1`, otherwise once; attempt gate; circuit breaker; prepared attempt. The service-delivery template is what P9.6b consumes: bulkhead; once; attempt gate; prepared attempt. Unused retry and breaker policy slices on a delivery destination are irrelevant. Diagnostics report `breaker=none` when the breaker factory is absent.

Template priorities are defaults chosen by that template, not intrinsic factory properties. Templates and independent contributions may be composed when their registrations do not collide; conflicting ids or priorities in the same client and category fail rather than merge.

Bulkhead appears in both templates because those domain contracts want bounded logical-call concurrency. The composer would accept a pipeline without it. The JDK worker pool size is a separate runtime setting from bulkhead permits; each client chooses values that make sense together. Changing one does not rewrite the other.

`DestinationResiliencePolicy` remains the settings bag on `HttpDestination`. Factories that run read the slice they own. The authority adapter factory maps `maxRetries == 0` to once so existing `withMaxRetries(0)` callers stay valid; the retry adapter itself requires at least one extra attempt.

| Concern | Authority template | Service-delivery template |
| --- | --- | --- |
| Authentication | Existing service-only or delegated intent | Service-only, gateway identity, Finance audience |
| Logical handlers | Bulkhead | Bulkhead |
| Adapter | Retry or once from `maxRetries` | Once |
| Attempt handlers | Gate, breaker, prepared attempt | Gate, prepared attempt |
| Guards | Host-supplied, including the active-transaction guard | No relational transaction guard; the gate still runs |

Spring `@Configuration`, `@Bean`, `@Import` and constructor injection are sufficient. A small `BeanRegistrar` is acceptable if it clearly helps apply a template to several names; a fluent registration DSL is not required. Static helpers may register bean definitions or return ordinary registrations; a runtime must not call them to obtain dependencies. HTTP composition stays outside `SharedInfrastructureConfiguration`.

`InterServiceHttpClients.create` remains the non-Spring entry: destinations, identity, trust, optional credentials, clock, guards and explicit registrations (or a template helper that produces those registrations). Standalone tests, including retry-without-breaker, use that same registration composition.

A gateway host creates the PKIX signer and a named service-delivery client from `sharewise-shared`. Service-only composition does not require a dummy user operation, fake credential source, datasource or activated relational services. No new Maven library, independent signer or second HTTP transport is introduced. Gateway certificate provisioning, audience, typed fact/response DTOs and deployment wiring belong to P9.6b together with P9.3c/P9.2b5.

Each destination on a named client keeps an immutable composition and independent connection resources for the client lifetime. There is no dynamic policy reload, per-request pipeline rebuild, per-shard discovery, custom Spring scope or child context per named client. Operation-scoped user evidence capture stays on the existing operation/client boundary.

### D3 - Preserve established security and resilience contracts

The [implemented HTTP architecture](../../../architecture/inter-service-http.md) and accepted [P9.2b2/b3 specification](../p9.2b2-b3-remote-authority/specification.md) remain authoritative for everything except how the dispatch chain is assembled. Preserve synchronous public dispatch, configured HTTPS destination and exact recipient audience, PKIX identity and hot reload, fresh Service JWT per network attempt, the original direct IAM proof across allowed delegated retries, denial versus unavailability, typed response-contract correlation, strict bounded response parsing, timeout and cancellation, and the JVM startup retry-policy contract. Do not expose raw bearer material or reclassify local errors as dependency failures.

Existing authority consumers keep their signatures, defaults and behavior through the authority template and a qualified client bean. Initial and per-attempt guard checks still run on the caller thread for one-attempt calls; a whole-logical-call bulkhead permit still covers backoff when that handler is present; per-attempt circuit accounting still applies when the breaker factory is present, including neutral outcomes and the half-open single-trial rule. A classified replay-safe transient failure retries only while extra attempts remain. Uncertain calls never replay automatically. Omitting the breaker does not disable transport error classification; omitting retry does not disable the gate, signing or cancellation. The gateway applies broker recovery to the shared typed result and validated problem code. A malformed response is never correlated success.

IAM and Groups remote port configurations inject the named authority client at both the configuration constructor (`requireDestination`) and the operation-scoped port factory. Local-port selection and the consumer's fail-fast required-destination check remain. Multiple named clients in one context do not resolve ambiguously.

## Acceptance criteria

Use deterministic Unit tests for composition and handler behavior with controlled continuations, representative signed HTTPS exchanges, a real Spring application context for named-client assembly, and existing remote-authority E2E against PostgreSQL. Do not rely on narrow wall-clock margins to prove order or policy. The gateway and broker are not prerequisites for these checks.

| ID | Scenario | Evidence |
| --- | --- | --- |
| P92B6-T01 | Shuffle registration sequence at fixed priorities; then register the same factory under different priorities; duplicate ids or priorities within one client and category; two adapters; zero attempt handlers; an attempt wrapper given empty next. Same id or priority on another client or category remains valid. | Fixed priorities yield the same chain regardless of list sequence. Different priorities change outer/inner order and follow the registration, not factory identity or Spring bean order. Invalid composition fails at construction; emptiness violations fail inside the offending factory. |
| P92B6-T02 | Authority template: existing defaults, successful attempt, retryable failed then successful attempt, open/half-open breaker, interruption and guard rejection. | Preserve logical-call permit lifetime, guard ordering, attempt counts, fresh per-attempt signing and classified circuit accounting; existing tests remain green. |
| P92B6-T03 | Service-delivery template (once adapter, no breaker factory): a guard that passes initial capture but rejects the attempt, an initially rejecting guard, a pre-interrupted caller, then a valid request. | No replay or dispatch on rejection/interruption; both guard boundaries run on the caller thread; valid call sends once and receives an ordinary typed result; no breaker object or circuit diagnostics. |
| P92B6-T04 | Authority-style retry adapter without a breaker registration, composed through the same generic registration lists; classified transient followed by success; also uncertain, protocol and non-retryable outcomes. | Correct retry decisions and fresh credentials; no circuit admission or accounting; no retry when forbidden; no third production recipe. |
| P92B6-T05 | Service-delivery template: two logical Finance groups at one HTTPS destination, one returning repeated retryable errors beyond the default breaker threshold; interleave healthy requests, including concurrent bounded calls. | Every permitted healthy call reaches the provider and succeeds; the failed group remains classified unavailable; no circuit-open; bounded worker/permit behavior and cancellation of a stalled exchange remain intact. Distinguish shared-client evidence from later real shard/broker acceptance. |
| P92B6-T06 | One named client with two destinations and different policy slices (the authority adapter factory still chooses retry versus once per destination from `maxRetries`); fail resource construction after a prior destination; close the client. | Independent destination state under one registration set; resources cleaned on construction failure and shutdown. Two templates are not registered on one client. |
| P92B6-T07 | Compose the public service-only client with the service-delivery template, real gateway-shaped PKIX identity, test CA and HTTPS fixture, without a relational context. | Verified identity/audience and new JTI per call, no delegated credential, actual typed success and validated status/problem code, invalid TLS rejected, reload behavior preserved; no second signer/transport. |
| P92B6-T08 | Existing IAM/Groups remote clients, including actual delegated provider calls and negative paths, with qualified named-client injection at both the configuration constructor and the operation-scoped port factory. | Existing exact proof forwarding, audience binding, transaction guard, response correlation and failure outcomes unchanged; real remote adapters selected; no ambiguous client resolution. |
| P92B6-T09 | One Spring application context, two named client definitions targeting the same destination/URL, both templates, plus an independent middleware registration from another configuration. The same factory bean is registered on both clients at different priorities. | Invocation traces show client association and registration-level order; the independent registration affects only its intended client; omitted handlers are genuinely absent. |
| P92B6-T10 | Unknown client on a registration, duplicate client definition, duplicate id or priority in one client and category, missing or multiple adapters, wrapper/terminal violations. | Fail-fast at startup or standalone construction; same priorities or ids in distinct client or category scopes succeed. |
| P92B6-T11 | Two named clients targeting the same peer: repeated classified failures open the authority breaker; delivery continues; bounds, permits and shutdown stay independent. | Authority `circuit_open` does not disrupt delivery; constructor rollback and existing timeout, interruption, peer-abort and permit-recovery evidence remain. |

**Out of scope:** broker retry/acknowledgment, Finance projection ingress, gateway host implementation, TLS provisioning beyond existing test fixtures, changing authority endpoint business contracts, a generic plugin framework, a fluent registration DSL, new dependency artifacts, metrics redesign, reworking the cancellation mechanism, dynamic or per-request composition, and a child context or custom Spring scope per named client.

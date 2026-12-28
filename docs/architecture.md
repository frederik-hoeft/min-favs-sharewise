# Application architecture

ShareWise runs as a modular monolith. The backend separates application-operation lifetime, transaction ownership and bounded-context persistence so that sharing a process and database does not imply shared business authority. The [architecture overview](architecture-overview.md) relates this structure to the target microservices architecture. This document describes the application structure; the [technical stack](stack/overview.md) and [domain model](data-model-design.md) describe the wider target design.

## System organization

ShareWise uses a hexagonal (ports-and-adapters) architecture inside each bounded context. The business modules are User & Identity Management (`identity`), Group Management (`groups`) and Financial Management (`finance`). IAM owns account and session workflows; Group Management owns groups, their metadata, memberships, roles and invitations; Finance owns the group-root and actor schema, the operations that apply Group-originated creation and membership facts, immutable Expense and Settlement history and revision-aware financial projections, including exact group and actor balances, and the pure [accounting model](internal/integration/phase-3-foundation.md#p33-accounting-contract) for exact Money, bounded payment constituents and equal/fixed allocations. Shared infrastructure (`shared`) and host health endpoints (`system`) have separate modules.

Each module owns its data, domain model and ports. Other modules access it only through explicitly published contracts. Sharing PostgreSQL does not authorize cross-context joins, foreign keys, repositories or business transactions. A synchronous cross-context call requires a reviewed integration boundary with explicit operation-scope and independent transaction semantics; module dependency declarations alone do not establish that contract.

```mermaid
flowchart TB
    inbound[HTTP adapters] --> app[Operation-specific application services]
    app --> rules[Domain rules and value objects]
    app --> ports[Outbound ports]
    ports --> data[Database adapters]
    data --> db[(Module-owned database tables)]
```

Runtime calls typically travel from inbound adapters to the application core and through outbound ports. Source dependencies point toward the interfaces owned by the core; the infrastructure adapters implement those interfaces. The diagram describes responsibilities rather than requiring a separate facade or package for each layer.

### Module structure and published APIs

Spring Modulith derives application modules from direct sub-packages of `de.hsh.favs.sharewise`, regardless of which Maven artifact supplies a class. A module is a logical business or technical boundary, not necessarily a JAR. The host-local `system` module contains health probes under `system.api.v1`; it consumes `shared::health` and `shared::web`. Business HTTP controllers live under their owning context. The host composes one `/api/**` security chain, using the IAM client contribution for bearer admission (IAM primary or Service JWT, optional delegated compact) and shared supplementary credential ingress, plus the IAM authority contribution for cookie authentication protections. The [verified credentials architecture](architecture/verified-credentials.md) describes the distinction between credential evidence and resource authorization.

A module's **top-level package is its published API**: the operation-focused command and query contracts and immutable records that other modules may use. Implementation, domain internals and adapters live in sub-packages. These remain internal to the module even when Java requires a type to be `public` for wiring across the module's own packages. A sub-package becomes part of the API only through an explicit Spring Modulith **named interface**, referenced as `module::name`, and only where a module publishes a genuinely separate contract. Types that need no access from other packages stay package-private.

Every module is a closed module and declares its permitted dependencies with `@ApplicationModule(allowedDependencies = {...})` in its base `package-info.java`, listing each module API or named interface it uses. A new cross-module dependency therefore changes that declaration and is visible in review. Wildcard named-interface grants (`module::*` and `module::**`) are forbidden; consumers must name each permitted contract, and `shared` can be accessed only through explicitly named interfaces. The host-local `system` module may depend only on `shared::health` and `shared::web`. Other explicit cross-context grants remain subject to architectural review: verification cannot establish whether an unused permission has been approved. The declaration records a dependency but does not approve it: a synchronous cross-context call still requires the reviewed integration boundary described above. Dependencies on `shared` are listed explicitly, for example `"shared :: di"`, rather than implicitly allowed for all modules.

`shared` declares `allowedDependencies = {}`, so infrastructure can never depend on a business context, and the module graph stays acyclic and extractable. Its top-level package publishes nothing; each infrastructure capability has its own named interface. For example, the DI contracts in `shared.infra.di` are published as `shared::di`, the authorization evidence API in `shared.infra.claims` as `shared::claims`, application-generated UUIDv7 identities and canonical UUID ordering in `shared.infra.identifiers` as `shared::identifiers`, the JWT primitives in `shared.infra.security` as `shared::security`, destination HTTP in `shared.infra.http` as `shared::http`, and the controller error/validation contracts in `shared.infra.web` as `shared::web`, while Spring implementations under `internal` sub-packages are not published.

The `groups` module shows this layout in a business context. Its top-level package publishes the organizational role and the [Group authorization contracts](architecture/distributed-authorization.md#evidence-admission-and-semantic-authorization) through which other modules can interpret attested membership or verify it synchronously; internal application and persistence types remain private. The `groups::events` named interface publishes only its versioned creation and membership events, which Finance consumes asynchronously; the Spring adapter in `groups.internal.events` publishes them for the application services. The Group, membership and invitation HTTP adapters in `groups.api.v1` dispatch operation-scoped application services in `groups.internal.application`, which use the domain values in `groups.internal.domain` and outbound ports implemented by jOOQ adapters in `groups.internal.persistence`. The application packages group commands, queries, ports and projections by responsibility: `group` owns creation, metadata and workspace reads; `membership` owns roster changes and live membership authorization; `invitation` owns the invitation lifecycle; and `access` owns group-root locking and caller-projection reconciliation. Shared Group failure contracts sit at the application root; result-based transaction conveniences belong to the shared transaction API. Metadata changes, membership administration and invitation administration share the root-lock capability; redemption verifies the invitation before selecting and locking the root by its selector, then revalidates under the lock. Membership and invitation services do not depend on metadata operations. The module declares `identity` for `IdentityContext` and `IdentityPort`, `identity::events` for registration facts, and the shared `claims`, `di`, `jooq`, `result`, `security`, `transactions`, `validation` and `web` contracts. Its caller-projection reconciliation, operation-oriented persistence projections and group mutation protocol are described in [Group persistence](architecture/persistence.md#group-persistence). The shared opaque token mechanism supports both IAM refresh and Group invitations without coupling their lifecycle policies.

### Physical artifacts and composition

The Maven reactor under `src/backend/sharewise` enforces physical dependency boundaries in addition to the logical ones. Code that needs to interpret an issuer's evidence or request an authoritative observation does not need that issuer's persistence, HTTP controllers or signing authority. IAM and Group Management therefore each own a client library and an authority library; both retain their logical module's package namespace. Finance owns its application and adapters in a single library.

| Reactor directory | Responsibility |
| --- | --- |
| `shared` | Reusable technical contracts and infrastructure, independent of business contexts. |
| `iam-client`, `groups-client` | Authority-owned public contracts, events, credential verification, operation-scoped semantic contexts and remote authority-port adapters. |
| `iam`, `groups` | Authoritative state, application operations, persistence and HTTP adapters, local authority-port implementations and credential issuance. |
| `finance` | Financial operations, persistence and inbound adapters. |
| `test-support` | Reusable test fixtures; test-scoped only. |
| `hosts/modulith` | Executable host, composition, common runtime configuration, combined migrations and whole-application tests. |

```mermaid
flowchart TD
    Host[Modulith host] --> IAM[IAM authority]
    Host --> Groups[Groups authority]
    Host --> Finance[Finance]
    IAM --> IC[IAM client]
    Groups --> GC[Groups client]
    Groups --> IC
    Finance --> GC
    Finance --> IC
    GC --> IC
    IC --> Shared[Shared infrastructure]
    GC --> Shared
    IAM --> Shared
    Groups --> Shared
    Finance --> Shared
    Host --> Shared
```

Arrows denote permitted production artifact dependencies, including those available transitively, not runtime calls. Neither client library depends on its authority implementation, and Finance has no authority artifact on its own compile classpath. The host explicitly imports shared infrastructure, each business context's authority configuration, the local authority-port configurations and the API security chain. Authority configurations load issuance, persistence and HTTP; they do not bind `IdentityPort` or `GroupAuthorizationPort`. The host selects those ports separately so a later extracted host can import the remote adapters instead. The application root scans only the host's system package. Composition packages publish a host-facing `::composition` named interface, not a business integration API; business modules must not depend on it. This prevents a broad application-root scan from accidentally loading a signing authority, a repository or an unrelated listener into a consumer.

The production modulith binds the published authority ports to local implementations. The IAM and Group client libraries also contain remote adapters of the same contracts over [inter-service HTTP](#inter-service-http). Test compositions and later extracted hosts select those adapters; business operations use the ports without branching on topology. Standalone production hosts remain extraction work. The [transaction architecture](architecture/transactions.md#architectural-boundaries) defines the call boundary regardless of adapter selection.

### Inter-service HTTP

`shared::http` publishes destination-scoped authenticated HTTPS for topology-selected authority adapters. `InterServiceHttpClient` captures a logical call on the operation thread, then dispatches through a fixed pipeline: one bulkhead permit for the whole call, classified retry, per-attempt circuit permission, a fresh Service JWT for the destination audience (and the captured IAM compact when the call is delegated), a JDK `HttpClient` exchange, and caller-owned response interpretation. Each network attempt has a cancellable response timeout covering connection, headers and complete bounded body consumption. Local preparation, signing and retry backoff sit outside that timeout. Retry applies only to explicitly replay-safe operations, including the read-only verification POSTs; ordinary writes remain uncertain and are not replayed.

IAM and Group expose `POST /api/iam/v1/domain-principal/verify` and `POST /api/groups/v1/domain-principal/verify` for direct self-scoped callers and the permitted delegated Service Principal (`groups` at IAM, `finance` at Groups). Remote adapters correlate the response with the admitted identity captured at the start of the call. The process must start with `jdk.httpclient.disableRetryConnect=true` and `jdk.httpclient.enableAllMethodRetry=false` so JDK 25 does not silently retry connect or non-GET methods. A residual GET/HEAD retry on a stale keep-alive connection remains; uncertain GET/HEAD calls are rejected so that residual cannot replay a non-replay-safe operation. The production modulith still uses local ports; k3d smoke does not exercise the remote hops.

## Packaging and runtime boundary

The locally runnable deployment packages a static frontend, a Spring Boot modular-monolith backend and one PostgreSQL 18 database. A public ingress is the only host-exposed service: it terminates TLS, serves the static export and forwards `/api/*` unchanged over a private application network. The backend alone accesses PostgreSQL. The browser does not connect to PostgreSQL or require a Next.js runtime server. Deployment packaging does not change bounded-context ownership or introduce a distributed business-service boundary.

The [deployment topology](architecture/deployment.md) explains the shared workload graph, the developer, staging and production profiles, repository ownership and GitOps lifecycle. Local development and disposable smoke use Traefik on k3d with working-tree images. Staging Flux rehearses the same graph from CI-released digests. The production overlay names `https://sharewise.hoeft.foo`; native university K3s cutover is a separate rollout task. Operator commands live in the [deployment guide](../deploy/README.md).

PostgreSQL initializes separate runtime and Flyway migration roles on an empty persistent data volume. The Spring `production` profile requires distinct runtime secret files and starts Flyway before readiness; the ingress and the backend expose independent health checks. These startup guarantees do not imply automatic rollout, backup, or password rotation for a populated database. Flyway migrations stay forward-only. See the [persistence foundation](architecture/persistence.md) for database authority.

CI publishes the backend and frontend as separate images and verifies a matching, digest-qualified set (`production` backend and `static` frontend, each with a `target` field) before recording a release descriptor. The `latest` aliases are not a transaction or an authoritative deployment reference. [CI and test guidance](development/tests.md#ci-and-diagnostics) owns the versioning and registry contract.

## Operation- and data-flow-oriented services

Published interfaces expose meaningful command and query operations. DI-managed, normally stateless application services implement them; small cohesive services can be used directly without a pass-through facade. Application input and output contracts use **immutable Java records** where suitable, independently of JPA entities and transport-specific types. Cross-context references use stable business terminology and opaque IDs; navigable entity graphs remain within their owning module.

Input adapters can use the published `shared::validation` `DomainObjectFactory` contract to convert transport DTOs into validated commands, returning `Result<Command, ValidationErrors>`. Domain/application validators remain authoritative; adapters map structured errors into protocol-specific responses, such as HTTP `ProblemDetail`, without requiring domain objects to depend on transport types.

Outbound data ports describe use-case operations rather than generic `findAll()/save()` repositories. They encapsulate targeted queries and conditional SQL mutations instead of loading entire aggregates. Domain invariants and port semantics remain application-owned, while physical queries and ORM entities remain internal to adapters. Integration tests verify database-enforced invariants.

Command and query paths need not be symmetrical. Queries generally return direct projections without change tracking or rich aggregate reconstruction; commands retrieve only facts or state required to validate and commit the operation. Read/write separation does not imply separate databases, event sourcing, or a generic message bus.

## Transaction-aware ports

The application core decides when to commit through an operation-scoped `Transactions` port. The implemented [transaction architecture](architecture/transactions.md) defines its outcomes, sequential physical segments, rollback-only behavior, lifecycle and Spring-managed persistence participation. The [operation DI scope](architecture/dependency-injection.md) owns service lifetime independently of physical transaction boundaries; inbound adapters dispatch operations without owning their commits.

Application services use domain-oriented outbound ports and interpret typed business results to select the disposition of each segment. Infrastructure adapters implement those ports with segment-bound jOOQ or JPA accessors; business APIs do not expose database connections, persistence sessions or transaction status. A segment is local to the owning application's data boundary, not an authorization to write another context's tables.

Finance builds its group-scoped serialization on this transaction infrastructure. An internal group-root port provisions and locks a root in a caller-owned segment, locks an existing root without creating one, or opens a locked provisioning root. The lookup result distinguishes absence from a snapshot of an existing lifecycle state and provides a typed readiness check; the lock remains held until physical transaction completion. Finance's projection service owns one segment per Group-originated fact: it takes the root lock before reading retained actors, applies group activation or a per-actor, source-versioned membership transition, and commits only when that changes state. Its inbound event adapter in `finance.internal.events` receives Group events and dispatches one projection operation per delivery through `shared::di`. The Expense and Settlement mutation services serialize on the same root lock through a common monetary workflow: each admits the caller's Group membership evidence, then checks subject-specific lifecycle, actor eligibility, authority and version preconditions under the lock before advancing the revision and appending the change through the unified financial ledger in one segment. The read services in `finance.internal.query` admit the same evidence but take no lock: each uses a dedicated reader capability to obtain one committed snapshot of the group with a single SQL statement. `finance.internal.api` exposes both as HTTP routes. Finance therefore consumes `groups::events`, the published Group authorization contracts in `groups`, the operation-scoped caller identity of `identity`, and the shared `claims`, `di`, `identifiers`, `jooq`, `result`, `transactions`, `validation` and `web` contracts. It publishes no cross-context API, and Group Management does not depend on Finance. See [Finance persistence](architecture/persistence.md#finance-persistence) for the schema, serialization, projection, monetary mutation and read contracts.

## Integration boundaries

The [verified-credential architecture](architecture/verified-credentials.md) establishes operation-scoped identity and admitted evidence. [Distributed authorization](architecture/distributed-authorization.md) defines Group attestations, independent source verification and correlation, semantic authorization, and challenge-driven client recovery. IAM owns credentials and sessions; Group owns membership facts; resource-owning operations enforce their own business invariants. Contexts exchange business facts through durable application events recorded in the producer's transaction and consumed idempotently in the consumer's own transaction; the [messaging architecture](architecture/messaging.md) describes the implemented registry, delivery and recovery. The [security design](stack/security.md) describes IAM and session lifecycle, and the [messaging design](stack/messaging.md) describes the target asynchronous integration beyond the current implementation.

## Infrastructure integration

The [technical stack overview](stack/overview.md) maps technologies to runtime responsibilities. The [persistence architecture](architecture/persistence.md) defines database authority and adapter access.

Backend services use Spring constructor injection. Stateless shared infrastructure normally remains singleton-scoped, while the [application-operation DI scope](architecture/dependency-injection.md) gives stateful entry services, participants and adapters one explicitly dispatched lifetime. Operation-scoped `Transactions` uses Spring's programmatic transaction manager (normally `TransactionTemplate`) to physically finalize each segment. The dispatcher and REST adapters do not own application transaction completion. Generated jOOQ types and Hibernate entities stay inside persistence adapters.

Application operations generally use straightforward imperative Java; virtual threads remain subject to connection-pool capacity and database locking. Architectural tests enforce allowed module dependencies; the [backend test architecture](architecture/tests.md) separates offline validation, rollback-isolated PostgreSQL checks and durable-commit scenarios.

## Architecture checks

Tests cover domain invariants, invalid input, concurrency races and commit, rollback and failure paths; integration tests exercise real adapters. Fixtures are deterministic, with property-based or invariant tests where they add meaningful coverage. Module dependencies remain acyclic, and architectural changes are reviewable and documented without introducing pass-through abstractions.

Module boundaries are verified with every backend build. A test analyzes the compiled application with Spring Modulith and fails on access to another module's unpublished types, on dependencies missing from a module's `allowedDependencies` declaration, and on cycles between modules. Project-owned checks additionally fail for conditions that Spring Modulith accepts: a module that declares no whitelist, which it treats as unrestricted; a module configured as globally shared through `@Modulithic(sharedModules = ...)`, which it adds to every other module's allowed dependencies without a declaration; an `OPEN` module; wildcard or overly broad module dependency grants (including any `system` dependency other than `shared::health` and `shared::web`); and an implementation package published through a named interface. Small fixture applications in the test sources show that each of these violations is detected and that declared dependencies on published APIs pass. Verification is static bytecode analysis and needs neither a running application nor a database.

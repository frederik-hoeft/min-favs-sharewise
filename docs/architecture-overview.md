# ShareWise architecture overview

ShareWise is a group expense-sharing and bookkeeping application. Members record expenses and settlements, calculate balances and inspect historical financial states. The application records payments made outside ShareWise; it does not execute payments or enforce debts.

Two concerns drive the architecture: financial operations require a coherent and reconstructable state, while organizational and financial responsibilities should remain independently evolvable and scalable. The modular monolith establishes these boundaries within a shared deployment. The target microservice architecture preserves them while distributing execution, persistence and integration across independently deployable services.

## 1. Current modular monolith architecture

### Architectural principles

ShareWise follows Domain-Driven Design (DDD), organizing the system around bounded contexts with distinct business responsibilities, models and sources of authority. Context boundaries follow business cohesion and consistency requirements rather than technical layers or individual entities.

Each context follows Hexagonal Architecture (Ports and Adapters). Application services coordinate domain operations through explicit contracts; HTTP, messaging and persistence adapters translate between those contracts and their respective technologies. Dependency inversion keeps business logic independent of transport, persistence and deployment topology. Application operations own their transaction boundaries, while operation-scoped dependency injection provides a consistent execution context independently of the ingress mechanism.

The architecture favors local ACID transactions where immediate consistency is necessary and asynchronous integration where eventual consistency is sufficient. This distinction preserves business invariants without introducing unnecessary coordination between contexts. The Twin Peaks Model informs the relationship between domain design and technical realization: consistency requirements shape the boundaries, and the available transaction, messaging and deployment mechanisms inform their practical realization.

### System topology and context boundaries

The browser runs a statically exported Next.js/React application. A public ingress terminates TLS, serves those static assets and routes same-origin `/api` requests to a Java/Spring Boot backend. The backend runs as a single process and uses PostgreSQL for authoritative relational state. Its executable host explicitly composes the business and shared infrastructure libraries in a Maven reactor; the IAM and Group client libraries let consumers verify evidence and depend on authority contracts without importing authority implementations.

Local development uses Traefik on a k3d cluster. Staging Flux and the intended production overlay preserve the same public HTTPS origin contract. The [deployment topology](architecture/deployment.md) explains the shared workload graph and profile ownership; operator commands live in the [deployment guide](../deploy/README.md). Native university K3s cutover is a separate rollout task.

```mermaid
flowchart TB
    Client[Browser / Next.js] -->|HTTPS| Edge[Ingress]
    Edge -->|REST| Host
    subgraph Host[Spring Boot modular monolith]
        IAM[Identity Management]
        Groups[Group Management]
        Finance[Financial Management]
        Events[Spring Modulith event delivery]
        IAM -->|Registration facts| Events
        Events --> Groups
        Groups -->|Group and membership facts| Events
        Events --> Finance
        Groups -->|Authoritative lookup on miss| IAM
        Finance -->|Fresh membership lookup| Groups
    end
    subgraph DB[PostgreSQL]
        ID[(Identity schema)]
        GD[(Groups schema)]
        FD[(Finance schema)]
        Registry[(Publication registry)]
    end
    IAM --> ID
    Groups --> GD
    Finance --> FD
    Events --- Registry
```

The three business contexts have distinct ownership:

| Bounded context | Responsibilities |
| --- | --- |
| User & Identity Management (IAM) | User accounts, credentials, profiles, sessions, authentication and primary identity assertions. |
| Group Management | Organizational groups, memberships, roles, invitations and authoritative membership assertions. |
| Financial Management (Finance) | Financial groups and actors, expenses, allocations, settlements, accounting, financial lifecycle and revision history. |

File and Notification Management are additional boundaries in the wider [domain model](data-model-design.md), outside the scope of this overview. Shared infrastructure and host-level health endpoints are technical modules, not independent business contexts.

Across these [physical artifact boundaries](architecture.md#physical-artifacts-and-composition), Spring Modulith enforces closed logical modules, explicitly published interfaces and declared dependencies across those artifacts. Architecture tests reject undeclared dependencies, access to module internals and dependency cycles. Each context owns its persistence schema and accesses it through private adapters using jOOQ or JPA. The shared PostgreSQL deployment provides physical transaction infrastructure but does not confer shared business ownership: business operations do not join or mutate another context's tables directly.

See the [application architecture](architecture.md), [persistence architecture](architecture/persistence.md), [frontend architecture](architecture/frontend.md) and [technical stack](stack/overview.md) for the detailed component model.

### Cross-context integration

The contexts integrate primarily through Event-Driven Architecture and Publish/Subscribe. IAM publishes registration facts to Groups, which maintains a durable local registry of user references. Groups publishes group creation and membership changes to Finance, which maintains its own financial group and actor representations. This is a form of Event-Carried State Transfer (ECST): consumers retain the state necessary for their own operations rather than synchronously querying the source for every request. These command-side replicas contain only the information relevant to the consuming context; their authoritative source remains the publishing context.

Groups supplements event delivery with a cache-aside-style reconciliation mechanism. When group creation or invitation redemption encounters a missing local caller reference, the operation rolls back its transaction, verifies current user and session eligibility with IAM and, if eligible, provisions the reference in a separate transaction before retrying the original operation once. This narrow synchronous fallback removes registration-to-membership replication lag from the user experience without making IAM a dependency of the normal Group mutation path.

Spring Modulith's JDBC Event Publication Registry records publication obligations atomically with the producing business transaction. Consumers process facts in independent transactions. The registry retains failed deliveries for recovery, providing the local equivalent of a Transactional Outbox. Consumers implement the Idempotent Consumer pattern through durable uniqueness constraints and, for membership changes, source-revision comparisons. Stale facts cannot overwrite newer membership state; conflicting facts at the same revision are rejected. The integration model therefore tolerates duplicate and out-of-order delivery without depending on global event ordering.

For the detailed delivery and reconciliation contracts, see [messaging](architecture/messaging.md) and [Group persistence](architecture/persistence.md#missing-caller-projection-reconciliation).

### Decentralized authentication and authorization

Identity and domain authority are separate responsibilities. IAM authenticates users and issues primary JWT access credentials. Groups issues supplementary, group-scoped JWT attestations of membership and role. Resource-owning application operations interpret the admitted credentials and enforce their own authorization rules and business invariants.

This combines the Access Token pattern with claims-based, decentralized authorization. Independently trusted issuer profiles preserve credential provenance, scope and correlation with the authenticated user and session. The model supports attribute-based authorization (ABAC), including group-specific roles, rather than reducing permissions to global role assignments.

The browser obtains supplementary credentials through challenge-driven acquisition and caches them for subsequent requests. Finance can verify identity and membership evidence locally, then check current local actor state and financial invariants without invoking a remote authorization authority on every operation. This supports service autonomy while accepting bounded credential staleness: signed evidence attests to an observation and remains usable within its permitted lifetime, not necessarily until an upstream permission changes. Published synchronous authority ports provide a distinct mechanism for operations that require current authoritative observations.

See [verified credentials](architecture/verified-credentials.md) and [distributed authorization](architecture/distributed-authorization.md) for trust, evidence admission and freshness semantics.

### Financial consistency and historical state

Finance owns expenses, allocations, settlements, balance calculations and the financial lifecycle together. These capabilities share invariants within a financial group. For example, financial mutations must respect the group's lifecycle, and a terminal archival decision in the domain model depends on a consistent accounting state. Distributing these responsibilities across services would move such invariants across transaction boundaries.

The FinancialGroup aggregate establishes the conceptual consistency boundary; it does not require loading all of a group's entities into an in-memory object graph. Financial mutations serialize through a database lock on the group root and advance a group-local revision within the same transaction as the corresponding financial changes and journal entries. Independent groups do not require a shared global revision sequence.

Finance uses immutable financial entity versions and a unified change journal to reconstruct historical states. Command operations enforce invariants and update authoritative data; query operations construct revision-aware projections through dedicated readers and database-side queries. This separation follows Command Query Separation and provides a foundation for CQRS without requiring separate read and write stores. The persistence model is revision-based temporal persistence, rather than Event Sourcing: entity versions and their journal references are authoritative, not a replay of integration events.

See the [domain model](data-model-design.md) and [Finance persistence](architecture/persistence.md#finance-persistence) for accounting, ordering and snapshot guarantees.

## 2. Target microservices architecture

This section describes the target architecture in its intended steady state. It preserves the domain and consistency boundaries of the modular monolith while introducing independent service deployments, databases and network-based integration.

### Service decomposition and data ownership

The target follows Decomposition by Subdomain: IAM, Groups and Finance form three independently deployable business services. Each retains its domain model, application operations and ports-and-adapters organization. Network and broker adapters implement integration contracts at the service boundary. The existing public interfaces and API namespaces provide seams for incremental extraction using the Strangler Fig pattern, rather than a replacement of the business application.

Database per Service establishes independent persistence ownership and access control. Each service or Finance shard owns a PostgreSQL instance, credentials and migrations, without direct access to other services' data. Instances may share a physical host. Cross-service integration relies on published contracts rather than distributed database transactions.

The public API Gateway retains a same-origin REST interface for the frontend and routes requests to their respective services. The implemented edge is packaged Traefik on k3d and the intended native K3s host, as described in the [deployment topology](architecture/deployment.md). Business logic and authorization remain at the resource-owning service, following the principle of Smart Endpoints and Dumb Pipes.

![Target microservices architecture: public and private REST ingress, event delivery and shard-owned databases](assets/target-microservices-architecture.svg)

The gateways and broker are technical integration components, not additional business bounded contexts. Their responsibilities are transport, routing and reliable delivery; the business services remain the authorities for their data and operations.

### Reliable event-driven integration

RabbitMQ provides asynchronous Publish/Subscribe channels for versioned integration facts. Each producer uses a Transactional Outbox to atomically persist business state and the obligation to publish an event. A publication relay delivers committed facts to the broker and retains the obligation until durable broker acceptance and successful routing are established. Publishers are independent of subscriber identities; expected subscription topology is a deployment responsibility. Unroutable publications remain outstanding for delayed retry. The existing Spring Modulith publication mechanism provides the basis for this design.

Delivery is at least once. Stable event identities, durable publication state and retries allow recovery after a process or network failure. A consumer acknowledges delivery only after successful processing and transaction completion. Consumer effects remain idempotent across retries; source-revision guards protect replicated state from out-of-order updates. For membership facts, Finance applies strictly newer per-actor revisions and acknowledges non-newer facts as no-ops. The producer owns the one-state-per-revision invariant. A Transactional Inbox supplements natural idempotency where a consumer cannot otherwise durably establish that its effect has already been applied.

ECST and the conditional IAM lookup remain the integration model between business contexts. Temporary downstream unavailability does not roll back an already committed upstream business operation; the consumer catches up through reliable delivery. The topology therefore avoids distributed ACID transactions and does not require a Saga for ordinary projection propagation. A Saga is relevant only where a genuine cross-service business process requires coordinated local transactions and compensation.

### Service authentication and resilience

Each resource-owning service independently verifies primary user JWTs and relevant supplementary domain attestations, preserving the existing decentralized authorization model. The same separation between admitted evidence, authoritative observations and local business permissions applies across process boundaries.

Workload authentication extends the existing credential-profile architecture. A calling workload signs a short-lived, audience-restricted service JWT with a purpose-specific leaf under the Credential Signing CA and a distinct issuer/type/profile. The receiving service verifies the credential against that CA and the certified signer identity, then authorizes the specific internal capability. A service credential authenticates the workload, not a delegated user: authority requests on behalf of a user also require authenticated principal and session binding. Private service endpoints are not exposed through public ingress. The detailed trust model builds on the [security design](stack/security.md#api-boundaries-and-client-behavior) and the [verified credentials architecture](architecture/verified-credentials.md).

Remote authority adapters use the shared [inter-service HTTP](architecture/inter-service-http.md) facility, which isolates dependency failures and bounds synchronous network work. Hosts compose named clients for different endpoint workloads; the authority template retries only explicitly replay-safe operations with classified transient failures. The service-delivery template has no application retry or circuit breaker, leaving recovery to its caller. An unavailable authority remains distinct from an authoritative denial. Operations requiring current evidence fail closed, and no authorization decision is manufactured by a resilience fallback. These mechanisms preserve service autonomy without concealing the availability cost of synchronous dependencies. The production modulith still binds local ports; later extracted hosts will select the remote adapters.

### Scaling strategy: functional and data decomposition

ShareWise applies the three dimensions of the Scale Cube according to its workload and consistency requirements:

| Dimension | Architectural realization |
| --- | --- |
| X-axis: replication | Multiple interchangeable application replicas for a service or Finance shard, sharing the corresponding authoritative database. |
| Y-axis: functional decomposition | Independent IAM, Groups and Finance services, each with its own business responsibilities and persistence. |
| Z-axis: data partitioning | Complete financial groups distributed across independently deployed Finance shards. |

Finance remains one cohesive service type. Splitting Expense Management, Settlement Management and Balance Management would require distributed coordination to uphold their shared financial invariants. Data partitioning instead exploits the independence of financial groups and preserves local ACID transactions, revision ordering and consistent historical projections.

Each shard is a deployment of the same Finance application with its own database. An application instance is shard-affine: its operations have one unambiguous persistence context, and it has no knowledge of the global shard topology. Each complete financial group belongs to exactly one authoritative shard, including its actors, financial records and revision history.

The Finance Routing Gateway implements Content-Based Routing using the group UUIDv7. Hierarchical radix-based partitioning over its random suffix enables deterministic assignment and independent subdivision of existing partitions. A logical partition need not correspond one-to-one with a physical deployment. The routing hierarchy can evolve without changing the domain model or requiring a hierarchy of router processes. Partition reassignment preserves single-writer authority for every affected group.

```mermaid
flowchart TB
    Router[Finance Routing Gateway]
    Router -->|Suffix 4| S4[Shard 4]
    Router -->|Suffix 5| P5[Logical partition 5]
    Router -->|Suffix 6| S6[Shard 6]
    P5 -->|Suffix 95| S95[Shard 95]
    P5 -->|Suffix a5| SA5[Shard a5]
    P5 -->|Suffix b5| SB5[Shard b5]
```

The diagram illustrates selected branches after subdivision, rather than a complete partition map. Subdividing partition `5` leaves other suffix assignments unchanged. This approach distributes independent group workloads but does not remove contention within a particularly active group. The group remains the unit of financial serialization.

### Unified Finance ingress

The Finance Messaging Gateway bridges asynchronous integration events into private HTTP operations. It consumes Finance-relevant facts from RabbitMQ, translates them into requests carrying a service credential and forwards them through the Finance Routing Gateway. User-facing REST requests and event-originated operations therefore use one authoritative shard-routing mechanism. This avoids maintaining independent partition assignments in HTTP routing and broker bindings.

```mermaid
sequenceDiagram
    participant B as RabbitMQ
    participant M as Messaging Gateway
    participant R as Finance Routing Gateway
    participant F as Finance shard
    B->>M: Deliver integration event
    M->>R: Authenticated internal HTTP request
    R->>F: Route by group ID
    F->>F: Apply fact in local transaction
    F-->>R: Committed / idempotent success
    R-->>M: Success
    M-->>B: Acknowledge delivery
```

The Messaging Gateway combines the Messaging Gateway and Message Translator patterns. It owns no business state or database: the broker owns durable delivery, and Finance owns durable processing. Multiple gateway replicas operate as Competing Consumers. A lost response after a successful Finance commit can cause redelivery, which is safe because Finance processes duplicate and stale facts idempotently.

Failed deliveries remain recoverable with bounded retry frequency and no automatic abandonment. Downstream failures must not prevent healthy shards from making progress. The two gateways refine the resilience mechanisms and their placement together, preserving one authoritative partition map and the Messaging Gateway's independence from shard topology. The [P9 foundation](internal/integration/phase-9-foundation.md#finance-partitioning-and-unified-ingress) leaves the routing implementation open to meet correctness, performance and maintainability requirements.

### Deployment and observability

The architecture uses independently deployable containerized services, stateless gateways, RabbitMQ and service-owned PostgreSQL databases. Local development and staging run the modulith on k3d; staging is Flux-managed from the infrastructure repository. Native university K3s cutover is a separate rollout task. The [deployment topology](architecture/deployment.md) records that implemented platform. Independently deployed services, RabbitMQ and shard-owned databases remain target contracts in the [P9 foundation](internal/integration/phase-9-foundation.md#deployment-platform-and-gitops). The architecture does not depend on a particular container scheduler; the Finance Routing Gateway owns the single partition map independently of its selected implementation. Modulith image promotion already uses reviewed infrastructure merge requests and Flux on staging; P9.4a/b extend that workflow to the distributed topology.

Service-level health checks, application metrics and structured logs expose the behavior of individual components. Prometheus and Grafana provide a common observability foundation for measuring service throughput, latency, publication backlog, failure rates, financial lock contention and workload distribution across shards. These measurements distinguish application bottlenecks from persistence bottlenecks and provide evidence for scaling decisions. Single-host deployments demonstrate logical distribution and partition independence, not host-level high availability.

Service-local optimizations remain independent of the decomposition. Physical CQRS, materialized balance projections and PostgreSQL WAL-based read replication are optional extensions where measurements justify them. Any read-replication design must preserve Finance's committed read-after-write and snapshot consistency contracts. Similarly, more advanced orchestration and online repartitioning are driven by operational requirements rather than by the service architecture itself.

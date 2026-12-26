# Technical stack overview

**Status:** Technical overview of the preliminary target architecture. The implementation status of each technology is listed below; the [development guide](../development.md) describes the current local runtime.

ShareWise's frontend uses **Next.js, React and TypeScript**. The public ingress serves the static export, terminates TLS and routes `/api/*` requests to the **Java/Spring Boot API**. Local development and staging use Traefik on k3d. The backend runs initially as a **modular monolith**, whose Maven reactor separates client contracts, authority implementations, shared infrastructure and the executable host. The logical ports-and-adapters boundaries span those artifacts; see [physical artifacts and composition](../architecture.md#physical-artifacts-and-composition). **PostgreSQL** provides local transactional storage; durable asynchronous communication through **Spring Modulith** supports IAM-to-Group registration and Group-to-Finance projections. Separately deployed services and a message broker are supported extraction options, not dependencies of the modulith.

## Runtime architecture

The diagram shows a representative request path, not a required synchronous call chain between business modules. The application core defines its own ports; infrastructure implements them.

```mermaid
flowchart TB
    browser["Browser · React / TypeScript"] --> edge["Ingress · static assets, TLS and /api routing"]
    edge --> assets["Static frontend assets · HTML / CSS / JS"]
    edge --> api["Spring MVC · REST and readiness endpoints"]
    subgraph backend["Spring Boot · modular monolith"]
        api --> core["Application services · domain logic and ports"]
        core --> adapters["Persistence adapters · jOOQ or JPA"]
    end
    adapters --> db[("PostgreSQL · Flyway-managed schema")]
```

The ingress serves exported frontend files without a Next.js server and forwards same-origin API requests to **Spring MVC** without rewriting their paths. Spring Security protects the implemented IAM registration, login, refresh/logout, account profile and password-change APIs, the Group Management API and the Finance Expense and Settlement mutation and read routes, including the shared journal and balances, and the lifecycle transitions route for closing, reopening and archiving. See [security](security.md) for implemented identity and domain authorization behavior, the [deployment topology](../architecture/deployment.md) for the Kubernetes profiles, and the [deployment guide](../../deploy/README.md) for operator commands.

For changes that may propagate asynchronously, a producer commits its business data together with **Spring Modulith publication records** in PostgreSQL. A transactional listener subsequently applies the event in a separate local transaction, using a consumer-owned inbox or an equivalent business-data idempotency rule. This is local, durable delivery rather than direct cross-module database writes; a broker is introduced only when separately deployed services require it. See [messaging](messaging.md) for the reliability, recovery, and service-extraction model.

## Technologies by responsibility

| Area | Technologies and responsibility | State |
| --- | --- | --- |
| Web UI | **Next.js 16**, **React 19**, **TypeScript**, Mantine, Phosphor icons and SCSS Modules | **Implemented:** [Quiet clarity](../design/sharewise-design-foundation.md) design, public landing page, authenticated Group directory/workspace and Account page, fixture-verified Finance workspace with Expense, Settlement, balance, lifecycle and historical views (complete live Finance acceptance pending), IAM session coordinator and shared API client; production static export served through the public ingress |
| Backend and HTTP | **Java 25**, **Spring Boot 4.2**, **Spring MVC**; REST endpoints, RFC 9457 `ProblemDetail` error handling, `@ConfigurationProperties`, health probes (`/api/system/v1/health`), `Result<T, E>` outcomes, and dependency-injected application services within a modular monolith | **Implemented:** HTTP error/validation and DI conventions in `shared`, system health in `system`, IAM account/credential/session services and HTTP routes, the Group Management HTTP API, and the Finance Expense and Settlement mutation and revision-aware read routes, including balances; Finance lifecycle API pending |
| Module boundaries | **Spring Modulith** application modules: top-level package as published API, named interfaces, declared `allowedDependencies`, build-time verification of module dependencies | **Implemented:** [module structure](../architecture.md#module-structure-and-published-apis) and verification tests; `shared`, `identity`, `groups`, `finance` and the host-local `system` module are present |
| DI and operation lifetime | **Spring beans**, custom application-operation `Scope`, Java 25 `ScopedValue` and an inbound-agnostic dispatcher; scoped state independent of physical transactions | **Implemented:** [DI architecture](../architecture/dependency-injection.md) |
| Authentication and authorization | **Spring Security** and JOSE with PKIX ES256 trust (Credential Signing CA and certified signer purpose/identity) for IAM, Group and Service JWTs; operation-scoped identity, password login/change, durable refresh sessions, CSRF/Origin and request policies; Group attestations and challenge-driven recovery are implemented | **Implemented IAM flows:** [verified credentials](../architecture/verified-credentials.md), registration/login, refresh/logout, profile editing and password changes; Service Principal and delegated admission; [distributed authorization](../architecture/distributed-authorization.md) provides Group issuance, semantic checks and client recovery; IAM-to-Group projection-miss reconciliation is implemented as described in [Group persistence](../architecture/persistence.md#missing-caller-projection-reconciliation) |
| Database and schema | **PostgreSQL** for authoritative, module-owned relational state; **Flyway** for reviewed SQL migrations | **Implemented:** PostgreSQL 18 in the dev container, Flyway baseline with one schema per context, migration and application roles; PostgreSQL Integration (`*IT`) and E2E (`*E2E`) tests in separate CI gates; no H2 dependency |
| Transaction management | **Spring `TransactionTemplate`**, application-owned `Transactions` port and sequential physical segments | **Implemented:** [transaction architecture](../architecture/transactions.md); independent PostgreSQL acceptance remains under P1.5 |
| Persistence adapters | **jOOQ** for typed, dialect-aware SQL operations; **Spring Data JPA / Hibernate** for managed entities; guarded segment-bound facades | **Implemented:** transaction-bound jOOQ/JPA accessors, Flyway-managed IAM, Group Management and Finance tables, generated jOOQ metadata with a dedicated CI generation gate, IAM account/profile/session adapters, Group Management's [group, membership and invitation adapters](../architecture/persistence.md#group-persistence), [Finance root provisioning and locking](../architecture/persistence.md#group-root-provisioning-and-locking), actor projection, shared [financial ledger writes](../architecture/persistence.md#financial-ledger-and-change-journal) and [revision-aware reads](../architecture/persistence.md#revision-aware-reads); lifecycle persistence pending |
| Asynchronous integration | **Spring Modulith**, JDBC-backed **Event Publication Registry**, transactional listeners and consumer-owned inbox/idempotency | **Implemented:** JDBC publication registry, IAM registration publication and idempotent Group listener; generic inboxes and broker externalization remain planned |
| Edge / deployment | Public ingress serves static assets, terminates TLS and routes `/api/*` to Spring. **Local development and staging** use Traefik on k3d. | **Implemented:** one Kubernetes workload graph for developer k3d, disposable smoke/benchmark and Flux-managed staging from a GitLab infrastructure repository, with pinned cert-manager issuing Credential Signing and Transport leaves. The production overlay is reviewed desired state; native university K3s cutover is a separate rollout task. See [deployment topology](../architecture/deployment.md). |
| External integrations | Adapter-owned file storage, notification delivery and other external services; no provider or storage technology is selected by this overview | **To be selected** per integration |

The target architecture comprises five bounded contexts: User & Identity, Group, Finance, File and Notification Management. Backend modules retain ownership of their tables, public contracts, queries and business transactions within the shared PostgreSQL deployment. Service extraction replaces integration adapters rather than rewriting context-owned operations. Cross-module state propagation uses versioned integration facts where eventual consistency is appropriate; immediate authoritative decisions may use deliberately narrow published interfaces. These module-boundary rules are described in the [application architecture](../architecture.md), and business consistency requirements are owned by the [domain model](../data-model-design.md).

## Development, verification and deployment

**Maven 3.10** builds and tests the Java application; **Node.js 24 and npm** manage the Next.js application. The checked-in Maven wrapper and npm lockfile establish repeatable dependencies. Backend test execution has independent Unit, Integration and E2E gates using JUnit/Spring, mocks/fakes where appropriate and PostgreSQL for persistence correctness. See the [test architecture](../architecture/tests.md) for coverage boundaries and the [developer test guide](../development/tests.md) for commands and environment setup.

Development tooling includes **Dockerfiles**, a **VS Code Dev Container**, and **GitLab CI** jobs for source checks, backend/frontend builds, Unit/Integration/E2E testing, SAST and secret detection. Local development deploys the modulith on k3d. GitLab uses a daemonless Kaniko builder to publish backend/frontend images from protected `main` pushes or explicit protected `dev-*` Git tags, and verifies their matching registry digests in a paired release artifact. Promotion of the mutable `latest` aliases is restricted to `main`; deploying or rolling back that pair is a reviewed infrastructure change, not a CI write to the cluster. See [deployment topology](../architecture/deployment.md), [operator deployment](../../deploy/README.md), [CI and tests](../development/tests.md#ci-and-diagnostics), and the [development guide](../development.md). The [implementation backlog](../internal/tasks/backlog.md) tracks remaining work, including P9.2b5 internal TLS and P9.4a/b distributed packaging.

## Detailed architecture and decisions

The detailed architecture and technology decisions are documented in:

- [Application architecture](../architecture.md): modular monolith, dependency direction, published APIs, application services and transaction boundaries.
- [Frontend architecture](../architecture/frontend.md): Next.js route ownership, shared UI, browser API boundary and intended domain-first service organization.
- [Frontend development guide](../development/frontend.md): practical implementation, testing and UI conventions.
- [Operation-scope DI architecture](../architecture/dependency-injection.md), [pending integrations](dependency-injection.md) and [selection rationale](dependency-injection-alternatives.md): explicit service lifetime, Spring bean resolution and cleanup.
- [Transaction management architecture](../architecture/transactions.md): application-owned outcomes, sequential segments, failure semantics and guarded jOOQ/JPA access.
- [Persistence architecture](../architecture/persistence.md), [implementation status](persistence.md) and [alternatives](persistence-alternatives.md): PostgreSQL, Flyway, schema ownership, roles, adapter access and transaction participation.
- [Messaging architecture](messaging.md) and [alternatives](messaging-alternatives.md): Spring Modulith, durable publication, inboxes, idempotency, retention and later broker externalization.
- [Verified-credential architecture](../architecture/verified-credentials.md), [security design](security.md) and [alternatives](security-alternatives.md): IAM/JOSE foundations, session and refresh workflows, and security decisions. See [distributed authorization](../architecture/distributed-authorization.md) for Group attestations and client recovery.
- [Domain model](../data-model-design.md): bounded-context ownership, business invariants and consistency contracts; not a technology specification.
- [Development guide](../development.md): actual dependencies, local setup, build/test commands and container configuration.

IAM token profiles, session lifecycle and account updates have dedicated backend and frontend tests; final browser acceptance is tracked under P2.1c, while public-host provisioning requires its own verification. File storage, notification transport and any future message broker are selected through their own integration requirements.

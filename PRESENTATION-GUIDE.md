# ShareWise: architecture and presentation guide

This guide prepares the team for the FAVS project presentation. It explains how ShareWise is built, how its parts interact, which patterns it uses and how we plan to migrate it to microservices. It summarizes the authoritative documentation under [`docs/`](docs/) and links to it for detail; where this guide and those documents differ, the documents win.

The professor's brief splits the talk into two halves: **demo, architecture and lessons learned** (Part A) and **the microservices outlook** (Part B). Section 1 is the summary to memorize, section 2 proposes an agenda, and section 23 collects likely questions with answers.

## 1. The one-minute summary

ShareWise is a group expense-sharing and bookkeeping application, comparable in purpose to a shared-expenses app. Members create groups, invite others, record expenses and settlements (reports of money paid outside the app), see who owes whom, and look at the group's finances at any earlier point in time. ShareWise never moves money.

Technically, it is a **Next.js frontend** served as static files by **Nginx**, which also terminates TLS and forwards `/api/*` to a **Java 25 / Spring Boot modular monolith** backed by **PostgreSQL**. The backend is divided into three **bounded contexts** (Identity, Groups, Finance) that are enforced as **Spring Modulith modules**. Inside each context we use **hexagonal architecture** (ports and adapters). The contexts communicate mostly through **durable asynchronous events** recorded in the producer's database transaction (a local transactional outbox), and they authorize requests **without calling each other** by verifying signed JWTs: IAM issues identity tokens, Groups issues membership attestations, and Finance verifies both locally.

The system is built, tested and packaged by **GitLab CI**, published as digest-pinned images, and deployed with **Docker Compose** to the course VM through a scripted deploy with backup, smoke check and rollback.

The microservices plan keeps the same three contexts as **three services** (decomposition by subdomain), gives each its **own database**, replaces in-process events with **RabbitMQ** behind a **transactional outbox**, keeps Nginx as the **API gateway**, and scales Finance by **sharding complete financial groups** across Finance instances. We migrate incrementally with the **Strangler Fig** pattern.

## 2. Suggested presentation structure

| Part | Share | Content | Sections |
| --- | --- | --- | --- |
| A1 Demo | ~10 % | Short live walkthrough on the deployed VM | 3, 10 |
| A2 Architecture | ~30 % | Topology, modules, interactions, security, consistency, deployment | 4 to 12 |
| A3 Learnings | ~10 % | What surprised us and what we would keep | 13 |
| B1 Target and decomposition | ~20 % | Target diagram, why three services, data ownership | 14 to 15, 18 |
| B2 Communication and patterns | ~20 % | Sync vs async, outbox, idempotency, auth across services, resilience | 16, 17, 20 |
| B3 Scaling and roadmap | ~10 % | Scale cube, Finance sharding, migration steps | 19, 21 |

A good storyline is: *"We built a modular monolith whose module boundaries already behave like service boundaries. Here is the evidence, and here is how each boundary becomes a network boundary."* Every Part A topic then has a natural Part B counterpart.

---

# Part A: the system as built

## 3. What ShareWise does

The domain has three areas of responsibility, which become the three bounded contexts:

- **Identity (IAM):** register, log in, stay logged in (refresh), log out, edit the display name, change the password.
- **Group Management:** create groups, edit name and description, invite members through shareable links (optionally limited in time or number of uses), promote and demote administrators, remove members, leave a group. A group always keeps at least one member and one administrator.
- **Finance:** record expenses split *equally* or with *fixed* amounts, record settlements between two members, correct or remove either, compute exact balances, close, reopen and archive a group's finances, and browse the full history at any revision.

The balance of a member is:

```text
balance = paid expense totals - assigned expense shares
        + settlements sent    - settlements received
```

A positive balance means the member is owed money; all balances in a group sum to zero. Amounts are exact integer cents (EUR in the MVP); no floating point is involved.

The financial lifecycle governs what may change:

| State | Expenses | Settlements | History |
| --- | --- | --- | --- |
| `OPEN` | editable | editable | readable |
| `CLOSED` | frozen | editable (to settle up) | readable |
| `ARCHIVED` | read-only | read-only | readable |

Archiving is final and only allowed when every balance is zero.

**File** (attachments) and **Notification** management are designed in the [domain model](docs/data-model-design.md) but not implemented.

### Demo script (about 3 to 4 minutes)

1. Open `https://sharewise.internal/` (see [section 10](#10-build-cicd-and-deployment) for access), register user *Alice*.
2. Create group *Mallorca trip*, create an invitation link.
3. In a second browser profile, register *Bob* and redeem the link. Point out: Bob joins immediately even though the IAM-to-Groups registration event may not have arrived yet (the reconciliation fallback in [section 6.3](#63-synchronous-calls-domain-principal-providers-and-consumers)).
4. As Alice, add an expense of 100 € split equally. Show the balances (+50 / -50).
5. Correct the expense to 120 €. Open the history and select the earlier revision to show the old balances. Point out: nothing was overwritten.
6. As Bob, record a settlement of 60 € to Alice. Balances are zero.
7. Close and archive the group. Show that edits are rejected but history remains readable.

Rehearse on the VM beforehand: the SOCKS proxy, the hosts-file entry and the self-signed certificate are the most likely failure points, so keep a local Compose stack (`https://localhost:8443/`) as a fallback.

## 4. Big picture: runtime topology

```mermaid
flowchart TB
    Browser["Browser<br/>Next.js / React static app"] -->|HTTPS| Nginx
    subgraph Host["Docker Compose on the course VM"]
        Nginx["Nginx<br/>TLS, static files, /api proxy,<br/>1 MiB body limit"]
        subgraph Backend["Spring Boot modular monolith (one JVM)"]
            IAM["identity<br/>accounts, sessions, JWTs"]
            Groups["groups<br/>groups, memberships, invitations,<br/>membership attestations"]
            Finance["finance<br/>expenses, settlements, balances,<br/>lifecycle, history"]
            Shared["shared<br/>DI scope, transactions, JWT,<br/>web errors, jOOQ access"]
        end
        PG[("PostgreSQL 18<br/>schemas: identity, groups,<br/>finance, messaging, flyway")]
    end
    Nginx -->|"/api/* (private network)"| Backend
    Backend -->|"private data network"| PG
```

Only Nginx publishes ports. The backend is reachable only from Nginx, and PostgreSQL only from the backend, on separate Docker networks. The frontend has **no Node.js server at runtime**: `next build` produces static HTML/JS/CSS, so all dynamic behavior is browser code calling the REST API on the same origin. Same origin means no CORS, and the refresh cookie can be `SameSite=Strict`.

API namespaces already mirror the future services:

| Prefix | Owner |
| --- | --- |
| `/api/iam/v1/...` | Identity |
| `/api/groups/v1/...` | Group Management |
| `/api/finance/v1/groups/{groupId}/...` | Finance |
| `/api/system/v1/health` | Host health probe |

This is one of the main seams for the migration: Nginx can later route each prefix to a different service without the frontend noticing.

### The edge: what Nginx does

Nginx terminates TLS (1.2 and 1.3 only) and routes by path: `/api/*` goes to the backend, `/_next/static/*` (long-cached, immutable build output) and all other paths go to the exported frontend files in the Nginx container. Before a request reaches the backend, Nginx also applies basic request filtering and hardening:

- requests naming any hostname other than the configured one are rejected with `421`, checked for both TLS SNI and the HTTP `Host` header;
- request bodies over 1 MiB are rejected with `413`, and header sizes are capped;
- dotfiles in the static export are never served (`404`);
- client-supplied forwarding headers are overwritten or removed, so a client cannot spoof its origin or the proxy chain;
- the Nginx version is hidden.

The team's overview diagram labels this "Basic WAF". There is no WAF engine such as ModSecurity and no rate limiting, so if asked, describe it as request filtering and edge hardening and list the rules above. The configuration is `src/frontend/nginx/production.conf.template`.

### The team's modulith overview diagram

Our overview diagram shows the same topology as above in more detail. It is also available as [PNG](docs/assets/modulith-overview.png) and [PDF](docs/assets/modulith-overview.pdf); the editable source is [modulith-overview.graphml](docs/assets/src/modulith-overview.graphml).

![Modulith overview: browser, Nginx edge, backend modules with REST, jOOQ, event and domain-principal ports, and PostgreSQL schemas](docs/assets/modulith-overview.svg)

Its abbreviations:

| Label | Meaning | Explained in |
| --- | --- | --- |
| REST | The module's HTTP controllers, reached through Nginx under `/api/*` | Section 4 |
| jOOQ | The module's persistence adapter on its own schema | Section 9 |
| SAE pub / SAE sub | Spring Modulith application event publisher / subscriber | Section 6.2 |
| DPP / DPC | Domain Principal Provider / Consumer: a published port that answers authoritatively who the caller currently is in a domain, and the module that calls it | Section 6.3 |

Four points to state when presenting it, because the drawing alone can mislead:

- The event box has its own JDBC arrow to the `messaging` schema, but a publication record is written **in the producer's own transaction**, together with its business change. That atomicity is the outbox guarantee.
- The dotted DPP/DPC lines are the only two synchronous calls between modules, and both are rare: Groups calls IAM only when a user is missing from its registry, and Finance calls Groups only before archiving. Ordinary Finance requests are authorized with signed attestations, which the diagram does not show; pair it with the sequence diagram in section 7.
- "Local Storage" in the Nginx box means the static files inside the Nginx container, not the browser's `localStorage`. The browser deliberately keeps the access JWT in memory only.
- The technical `shared` and `system` modules, the health endpoint and the separate migration and runtime database roles are intentionally omitted.

## 5. Backend: a modular monolith with enforced boundaries

### Modules

Spring Modulith treats each direct sub-package of `de.hsh.favs.sharewise` as a module:

| Module | Owns | May depend on |
| --- | --- | --- |
| `identity` | Accounts, profiles, password hashes, sessions, refresh tokens, IAM access JWTs | only `shared` |
| `groups` | Groups, memberships, roles, invitations, a local registry of known user IDs, membership attestations | `identity` (caller identity, eligibility lookup), `identity::events`, `shared` |
| `finance` | Financial group roots, actors, expenses, allocations, settlements, change journal, balances, lifecycle | `groups` (attestation contracts), `groups::events`, `identity` (caller identity), `shared` |
| `shared` | Technical infrastructure only, no business logic | nothing |
| `system` | Health endpoint | `shared::health` |

The dependency graph is acyclic and points one way: **Identity ← Groups ← Finance**. Nobody depends on Finance, and Identity depends on no business module. This direction matters for the migration order in [section 21](#21-migration-roadmap).

### Rules that keep the modules honest

- A module's **top-level package is its published API** (commands, queries, immutable records). Everything under `internal` is private, even if Java requires `public`.
- Each module lists every dependency in `@ApplicationModule(allowedDependencies = {...})`. A new cross-module dependency therefore shows up in code review.
- An **architecture test runs on every build** and fails on access to another module's internals, undeclared dependencies and cycles. Project-specific checks additionally reject wildcard grants and "open" modules.
- **No cross-context database access**: no joins, foreign keys or writes into another context's schema. Contexts refer to each other only by opaque UUIDs.

These rules are why we can credibly claim that the monolith is "microservice-ready": the boundaries are enforced by the build, not only by convention.

### Hexagonal architecture inside each module

```mermaid
flowchart LR
    HTTP["Inbound adapters<br/>REST controllers, event listeners"] --> App["Application services<br/>(one per operation)"]
    App --> Domain["Domain rules and value objects<br/>Money, allocations, roles"]
    App --> Ports["Outbound ports<br/>(use-case specific)"]
    Ports --> Adapters["Persistence adapters<br/>jOOQ / JPA"]
    Adapters --> DB[("Module-owned schema")]
```

Application services depend on ports they own; adapters implement them. Ports describe use cases ("lock this group's root", "append a ledger entry"), not generic `findAll()/save()` repositories, and queries return database-side projections instead of loading whole object graphs. Controllers translate HTTP into immutable command records and translate typed results (`Result<T, E>`) into RFC 9457 `ProblemDetail` error responses.

### Two pieces of custom infrastructure

Both are good talking points because they exist specifically to keep business code independent of HTTP and of the future deployment:

- **Operation-scoped dependency injection.** Every application operation, whether it starts from an HTTP request, an event or a scheduled job, runs through an `OperationDispatcher` that opens a custom Spring scope (`@Scope("operation")`, based on Java's `ScopedValue`). Services in that operation share state such as the caller's verified identity without depending on the HTTP request. An event listener therefore invokes exactly the same service as a REST call. See [dependency injection](docs/architecture/dependency-injection.md).
- **Application-owned transactions.** Services decide transaction boundaries through a `Transactions` port and return an explicit outcome (commit or rollback plus result). One operation can run several sequential transaction "segments". Controllers never own commits. See [transactions](docs/architecture/transactions.md).

## 6. How the components interact

### 6.1 A synchronous request: recording an expense

```mermaid
sequenceDiagram
    participant B as Browser
    participant N as Nginx
    participant S as Spring Security
    participant C as ExpenseController
    participant D as OperationDispatcher
    participant F as Expense service
    participant DB as PostgreSQL (finance schema)
    B->>N: POST /api/finance/v1/groups/{id}/expenses<br/>Authorization: Bearer (IAM JWT)<br/>ShareWise-Attestation: (Group JWT)
    N->>S: forward unchanged
    S->>S: verify both JWT signatures, audiences, expiry<br/>check both belong to the same user and session
    S->>C: admitted request
    C->>D: dispatch CreateExpense command in new operation scope
    D->>F: execute
    F->>DB: BEGIN; SELECT ... FOR UPDATE on group root
    F->>F: check membership evidence, lifecycle OPEN,<br/>payer and participants active, amounts valid
    F->>DB: next revision, insert immutable expense version,<br/>allocations and change-journal record
    F->>DB: COMMIT
    F-->>C: Result (created, revision)
    C-->>B: 201 Created / ProblemDetail on failure
```

Note what Finance **does not** do: it does not call Groups to ask "is this user a member?". It verifies the signed membership attestation locally and checks its own replicated actor table. That is what makes Finance extractable without a synchronous dependency on Groups.

### 6.2 Asynchronous integration: events between contexts

State that another context needs is **replicated by events** (Event-Carried State Transfer). Each consumer keeps only what it needs:

```mermaid
flowchart LR
    IAM["identity"] -->|"UserRegisteredV1"| Groups["groups<br/>table groups.users<br/>(known user IDs)"]
    Groups -->|"GroupCreatedV1<br/>GroupMemberAddedV1<br/>GroupMemberRemovedV1"| Finance["finance<br/>tables finance.groups (roots)<br/>finance.actors (members)"]
```

How delivery works, using Spring Modulith's **JDBC Event Publication Registry**:

1. The producer publishes the event **inside its business transaction**. The registry writes one row per listener into `messaging.event_publication` in the same transaction. Rollback discards both; commit keeps both. This is the **transactional outbox** pattern, implemented locally.
2. After commit, an `@Async @TransactionalEventListener` in the consumer runs on a small thread pool and dispatches the consumer's application operation, which commits in **its own transaction**.
3. On success, the registry row is deleted. On failure it stays and is marked `FAILED`.
4. Recovery is automatic: incomplete rows are republished on restart, rows stuck for over ten minutes are marked failed, and failed rows are resubmitted every minute with exponential backoff (1 to 30 minutes). Nothing is abandoned automatically.

Because a crash between the consumer's commit and the registry update causes redelivery, every consumer is **idempotent**:

- Groups inserts user IDs with `INSERT ... ON CONFLICT DO NOTHING`.
- Finance guards each actor with the Group **membership revision** carried in the event. An older revision is ignored as stale, the same revision is a duplicate, and an added and removed fact at the same revision is a detected producer bug. Duplicate and out-of-order delivery is therefore harmless, and no global ordering is needed.

Events are versioned (`V1`), immutable, carry only IDs plus a revision and timestamp, and no personal data. A breaking change creates `V2`.

The trade-off is **eventual consistency**: for a short time after creating a group, its Finance root may still be `PROVISIONING` and Finance answers "not ready". The UI tolerates this.

See [messaging](docs/architecture/messaging.md).

### 6.3 Synchronous calls: domain principal providers and consumers

Events replicate state, but two operations need a **current, authoritative** answer about the caller. For these, a module publishes a **Domain Principal Provider (DPP)**: a synchronous Java port that verifies who the caller is in that domain right now. The module calling it is a **Domain Principal Consumer (DPC)**.

| Provider (DPP) | Published port | Answers | Consumer (DPC) and when |
| --- | --- | --- | --- |
| IAM | `IdentityPort.verifyCurrent()` | Is the caller's account active and their session still valid? | Groups, only when the caller is missing from its user registry |
| Groups | `GroupAuthorizationPort.verifyCurrent(groupId)` | Is the caller currently a member, and with which role? | Finance, only before archiving a group |

The Groups provider also backs attestation issuance: `POST /api/groups/v1/domain-principal/attestations` signs the same current-membership answer as a short-lived JWT for the browser (section 7). The signed form serves the frequent case without a call; the synchronous port serves the rare case that cannot accept staleness.

**The IAM provider in action.** A newly registered user who immediately redeems an invitation might act before `UserRegisteredV1` reaches Groups. Instead of failing, Groups uses a narrow **cache-aside style fallback**: it rolls back, asks IAM through `IdentityPort` whether the account and session are eligible, inserts the user ID with the same idempotent insert the event uses, and retries the operation once. Whichever path arrives first wins; the other becomes a no-op. The normal path never calls IAM. See [Group persistence](docs/architecture/persistence.md#missing-caller-projection-reconciliation).

**The Groups provider in action.** Archiving is final, so Finance does not rely on a possibly stale attestation: it verifies the caller's administrator role through `GroupAuthorizationPort`, outside its own transaction, and fails closed if Groups cannot answer.

In the microservices target, each provider becomes a private, authenticated service-to-service REST endpoint (the security design sketches `/api/{authority}/v1/domain-principal/verify`), guarded by a timeout and circuit breaker ([section 20](#20-resilience-and-observability)).

## 7. Security: authentication and decentralized authorization

The core idea: **IAM authenticates, domain authorities attest, resource owners authorize.**

**Authentication (IAM).** Login returns a short-lived, ES256-signed **access JWT** (held only in browser memory) and an opaque **refresh token** in an `HttpOnly`, `Secure`, `SameSite=Strict` cookie. Refresh rotates the token transactionally; reusing an old refresh token revokes the whole session family (theft detection). Cookie-based endpoints require a CSRF token and an exact `Origin` check. Browser tabs coordinate refresh with the Web Locks API so two tabs never refresh simultaneously.

**Authorization (Groups as domain authority).** Putting group memberships into the IAM token would couple IAM to Groups; asking Groups on every Finance request would couple Finance to Groups at runtime. Instead, Groups issues short-lived **membership attestations**: separate JWTs, signed with Groups' own key, stating "user X in session Y is a member/admin of group Z". They are bound to the IAM session (`principal_iss`, `principal_sid`), not to one access token, so they survive access-token rotation.

**Challenge-driven acquisition.** The frontend does not hard-code which endpoint needs which attestation:

```mermaid
sequenceDiagram
    participant B as Browser
    participant F as Finance
    participant G as Groups
    B->>F: GET balances (IAM JWT only)
    F-->>B: 401 attestation_required<br/>{authority: groups, kind: membership, scope: groupId}
    B->>G: POST /api/groups/v1/domain-principal/attestations (IAM JWT)
    G->>G: check current membership
    G-->>B: signed membership attestation
    B->>F: GET balances (IAM JWT + ShareWise-Attestation)
    F->>F: verify both locally, check own actor state
    F-->>B: 200 balances
```

The browser caches the attestation and learns which requests need it, so subsequent requests carry it immediately. The trade-off is **bounded staleness**: an attestation stays valid for its short lifetime even if membership changes meanwhile. Operations that need a current answer (archiving a group) verify with Groups authoritatively instead.

See [distributed authorization](docs/architecture/distributed-authorization.md) and [security](docs/stack/security.md).

## 8. Finance: consistency and history

Finance is the correctness-critical core, and its design explains why it stays one service later.

- **One aggregate per financial group.** The `FinancialGroup` is the consistency boundary for its actors, expenses, settlements and journal. This does not mean loading it into memory: every mutation locks one root row (`SELECT ... FOR UPDATE`), which serializes writes **per group** while different groups proceed in parallel.
- **Group-local revision counter.** Each committed mutation increments the group's revision in the same transaction as its data and journal entry. Revisions order changes within a group; there is no global sequence.
- **Immutable versions (copy-on-write).** A correction or removal inserts a new complete version (removal inserts a tombstone); old rows are never updated. Each change has exactly one `ChangeRecord` in the journal, enforced by database `CHECK` constraints.
- **Optimistic concurrency on top of the lock.** A correction sends the version it expects to replace; if someone changed it meanwhile, the request fails instead of overwriting.
- **Point-in-time reads.** "Show revision 4" selects the latest version of each record at or before revision 4, omits tombstones and aggregates stored amounts, in a single SQL statement on one consistent snapshot. Reads take no locks.
- **Stored allocations.** Each expense version stores the computed shares, so history never depends on re-running split algorithms.

This is **command-query separation** with dedicated read models, but not event sourcing: the versioned tables are the source of truth, not a replay of events.

## 9. Persistence

- One PostgreSQL 18 database with **one schema per context** (`identity`, `groups`, `finance`) plus `messaging` (event registry) and `flyway`.
- **Flyway** applies reviewed, forward-only SQL migrations, organized per context. Separate database roles exist for migration (DDL) and runtime (DML only).
- **jOOQ** with generated, type-safe metadata is the main data-access tool; JPA is available. Generated types stay inside the adapters.
- **UUIDv7** identifiers are generated by the application (time-ordered, so suitable for indexes and later for shard routing).
- No foreign keys cross schemas. This does not mean there is no referential integrity: Finance enforces it with local foreign keys to its own `finance.groups` and `finance.actors` tables. Group Management's events keep these tables up to date, and the upstream group and user IDs are stored only as opaque UUIDs. Two one-time "bootstrap" migrations copy existing users and groups to the newly introduced consumers; they are the only place one context reads another's tables.

Current limitation worth admitting: the single runtime role can technically access all schemas. Isolation is enforced by code and architecture tests, not by the database. Per-service credentials are a first migration step ([section 21](#21-migration-roadmap)).

See [persistence](docs/architecture/persistence.md).

## 10. Build, CI/CD and deployment

**GitLab CI** runs, in stages: frontend lint and type checks, backend and frontend builds, backend Unit tests, Integration tests against PostgreSQL, jOOQ code-generation verification, E2E tests, SAST and secret detection.

**Images.** On protected `main` (and opt-in `dev-*` tags), CI builds the backend and frontend images with **Kaniko** (no Docker daemon, no privileged runner needed), pushes them to the GitLab Container Registry with version `MAJOR.MINOR.PIPELINE_IID`, and writes a `release.json` that pins **both image digests** together. A digest is immutable; tags like `latest` are not, so deployments reference digests.

**Production host.** The app runs on the eduDScloud VM `docker-01` (private address `192.168.180.2`, hostname `sharewise.internal`). Two scripts manage it:

- `bootstrap-host.sh` prepares the VM once (directories, configuration, TLS certificate, signing keys) and re-verifies it on later runs.
- `deploy.sh` deploys a release by version: it fetches and validates `release.json` through the GitLab API, pulls the images by digest, **backs up the database**, starts the stack, runs a **smoke check** (health endpoint `UP`, front page `200`) and records the deployment. `rollback` returns to the previous release. Because Flyway migrations are forward-only, rolling back across a migration may require restoring the backup.

Secrets (database passwords, JWT signing keys, TLS key) are never in the repository or images; they live in dedicated Docker volumes, and the IAM signing key is generated by a one-shot container without network access.

**Accessing the deployed app** for the demo: the VM has no public DNS. Open the SOCKS tunnel (`ssh edudscloud_lab`), map `192.168.180.2 sharewise.internal` in the hosts file, configure Firefox to use SOCKS v5 on `localhost:1080`, open `https://sharewise.internal/` and accept the self-signed certificate after comparing its fingerprint. Details are in the [host runbook](deploy/host/README.md).

The hosts entry replaces the DNS record that a private address does not have. The name itself is required because the deployment is bound to one origin. The certificate covers only `sharewise.internal`, and browsers send no TLS SNI for an IP address, so Nginx's default server rejects the handshake. A valid SNI with a different HTTP `Host` header gets `421`. Above TLS, the IAM issuer is the origin `https://sharewise.internal`, credential endpoints require an exactly matching `Origin` header, and refresh and CSRF cookies are host-only. Opening `https://192.168.180.2/` would therefore fail even with a trusted certificate. A real installation would replace the hosts entry with a DNS record and the self-signed certificate with a trusted one; nothing else changes.

## 11. Tests and quality gates

Backend tests are split into three suites with different guarantees ([test architecture](docs/architecture/tests.md)):

| Suite | Runs against | Proves |
| --- | --- | --- |
| Unit | no database | domain rules, accounting, validation, module boundaries |
| Integration (`*IT`) | real PostgreSQL, test transaction rolled back | SQL, constraints, adapters |
| E2E (`*E2E`) | real PostgreSQL, real commits | event delivery, recovery, concurrency races, full HTTP flows |

The E2E suite covers every delivery order of Group-to-Finance events, duplicates, stale and contradicting facts, and lost completions. The codebase has roughly 490 production and 340 test Java files.

## 12. Patterns used

### In the current system

| Pattern | Where | Why |
| --- | --- | --- |
| Domain-Driven Design, bounded contexts | IAM, Groups, Finance | Separate models and sources of authority |
| Aggregate | `FinancialGroup` | One consistency boundary per group |
| Modular monolith | Spring Modulith | Service-like boundaries without distribution cost |
| Hexagonal architecture (ports and adapters) | Inside each module | Business logic independent of HTTP, DB, deployment |
| Dependency inversion / DI | Operation scope, constructor injection | Same service for REST, events, jobs |
| Command-query separation (CQRS-lite) | Finance mutation vs query services | Optimized reads without a second database |
| Publish/subscribe, event-driven architecture | IAM → Groups → Finance | Loose coupling between contexts |
| Event-Carried State Transfer | Groups user registry, Finance actors | Consumers do not query producers per request |
| Transactional outbox | Event Publication Registry | Event and business change commit atomically |
| Idempotent consumer | `ON CONFLICT DO NOTHING`, revision guards | Safe at-least-once delivery |
| Cache-aside reconciliation | Groups → IAM on missing user | Hides replication lag without a runtime dependency |
| Access token (JWT) | IAM | Stateless authentication |
| Claims-based / attribute-based authorization | Group attestations | Group-specific roles verified locally |
| Pessimistic locking | Finance group-root row lock | Serialize writes per group |
| Optimistic concurrency | Expected version on corrections | Prevent lost updates |
| Temporal (versioned) persistence, copy-on-write | Expenses, settlements, journal | Exact historical reconstruction |
| Result type, Problem Details (RFC 9457) | Services, controllers | Explicit, typed failure handling |
| Reverse proxy / edge | Nginx | TLS, static files, single origin |

### Added in the microservices target

| Pattern | Role |
| --- | --- |
| Decomposition by subdomain | Three services along the existing contexts |
| Database per service | Independent ownership and credentials |
| API gateway | Nginx routes by path prefix |
| Smart endpoints, dumb pipes | Gateways and broker contain no business logic |
| Strangler Fig | Incremental extraction behind the gateway |
| Message broker (RabbitMQ), at-least-once delivery | Cross-process events |
| Transactional inbox (where needed) | Idempotency where no natural invariant exists |
| Service-to-service JWT (workload identity) | Authenticated private calls |
| Circuit breaker, timeouts, retry with backoff, bulkhead | Contain failures of remote dependencies |
| Dead letter channel | Isolate permanently broken messages |
| Scale cube (X, Y, Z axes) | Replication, decomposition, sharding |
| Content-based routing | Finance Routing Gateway routes by group ID |
| Messaging gateway, message translator, competing consumers | Finance Messaging Gateway turns AMQP into HTTP |

## 13. What we learned (candidate talking points)

These are suggestions derived from the project; pick the ones each speaker can tell from experience.

- **Consistency requirements decide boundaries, not entities.** Expenses, settlements and balances share invariants, so they belong together; organizational membership does not, so it lives in another context.
- **A modular monolith is the cheap way to find the right boundaries.** Moving a boundary inside one process is a refactoring; moving it between services is a migration. Enforcing boundaries with architecture tests made them real.
- **Asynchronous does not mean unreliable, but it costs effort.** Atomic event recording, idempotent consumers, revision-based ordering, recovery and operator procedures were substantial work even inside one process.
- **Eventual consistency is visible to users.** Registration-to-membership lag needed a dedicated fallback; Finance needed a "not ready yet" state.
- **Distributed authorization is a design topic of its own.** Signed attestations remove runtime coupling but introduce key management, trust configuration and staleness trade-offs.
- **Deployment is part of the architecture.** Digest-pinned releases, backups before deploys, smoke checks and forward-only migrations shaped how we work, as did the private VM network.
- **AI-assisted development needs strong guardrails.** Specifications, staged plans, human review gates, architecture tests and a PostgreSQL-backed test suite were what kept AI-generated code correct. See the [AI development workflow](docs/development/ai-development-workflow.md).

---

# Part B: migration to microservices

## 14. Target architecture

![Target microservices architecture](docs/assets/target-microservices-architecture.svg)

The target keeps the three contexts and introduces network boundaries between them:

- **Nginx as public API gateway** keeps one origin for the browser and routes `/api/iam`, `/api/groups` and `/api/finance` to their services.
- **IAM Service** and **Group Service**, each with its own database and outbox.
- **RabbitMQ** carries integration events (registration, group and membership facts).
- **Finance** runs as several **shards**: identical Finance instances, each with its own PostgreSQL database and a disjoint set of complete financial groups.
- **Finance Routing Gateway** routes each Finance request to the right shard by group ID.
- **Finance Messaging Gateway** consumes Finance-relevant events from RabbitMQ and forwards them as authenticated private HTTP requests through the same routing gateway.

The gateways and broker are technical components. They own no business data and make no business decisions. The full description is in the [architecture overview](docs/architecture-overview.md#2-target-microservices-architecture).

## 15. Service decomposition

**Three services, along the existing bounded contexts** (decomposition by subdomain):

| Service | Owns | Publishes | Consumes |
| --- | --- | --- | --- |
| IAM | Accounts, sessions, IAM JWT signing | `UserRegisteredV1`, public verification key | - |
| Groups | Groups, memberships, invitations, attestation signing | `GroupCreatedV1`, `GroupMemberAddedV1/RemovedV1`, public key | IAM events; IAM eligibility lookup (private, on miss) |
| Finance | Everything financial | nothing (no consumers yet) | Group events; Groups admin check for archival (private) |

**Why not more services?** Splitting Finance into Expense, Settlement and Balance services would put shared invariants (lifecycle checks, a single revision sequence, balances summing to zero, atomic journal) across transaction boundaries. We would need distributed transactions or sagas for every financial write. Finance therefore stays one service type and is scaled by **data partitioning** instead (section 19).

**Why not fewer?** IAM and Groups have different change rates, different security sensitivity (credentials vs. memberships) and different load. They already communicate only through events and one narrow call.

**File and Notification** would become further services when implemented: Notification is a natural pure event consumer, and File would verify Group/Finance attestations like Finance does.

**The `shared` module** becomes a versioned technical library (JWT verification, DI scope, transactions, error format) used by each service. It contains no business code, so sharing it does not couple domains. Published contracts such as event records and attestation claim formats become explicit, versioned contract artifacts.

## 16. Communication between services

The guiding rule is unchanged from the monolith: **propagate facts asynchronously; call synchronously only when an immediate authoritative answer is required.**

| Interaction | Mechanism | Why |
| --- | --- | --- |
| Browser → any service | REST over HTTPS via Nginx gateway | One origin, routing by prefix |
| IAM → Groups: user registered | Event via RabbitMQ | Groups keeps its own user registry |
| Groups → Finance: group created, member added/removed | Event via RabbitMQ → Messaging Gateway → private HTTP to the right shard | Finance keeps its own actor table |
| Groups (DPC) → IAM (DPP): is this user eligible? (only on a registry miss) | Private REST with service JWT | Hides replication lag; rare |
| Finance (DPC) → Groups (DPP): is the caller currently an admin? (archival only) | Private REST with service JWT | Archival needs a fresh answer |
| Finance authorization on every request | **No call**: local verification of IAM JWT + Group attestation | Service autonomy |

**Reliable event delivery** works like today, with the broker in between:

1. The producer writes business data and the publication record in **one local transaction** (transactional outbox; the Spring Modulith registry is the starting point).
2. A relay publishes to RabbitMQ after commit and marks the publication complete only after the broker **confirms** durable acceptance. A broker outage delays delivery; it never rolls back or loses a committed change.
3. Consumers acknowledge a message only **after** their own transaction commits.
4. Delivery is **at least once**. Duplicates are harmless because consumers are idempotent (unique keys, membership-revision guards); a **transactional inbox** is added only where no natural invariant exists.
5. Messages that can never succeed (contract violations) go to a **dead letter channel** for diagnosis.

**No distributed transactions, no sagas for replication.** Propagating a membership change is not a business process that can fail and need compensation; the consumer just catches up. A saga would only be introduced for a genuine multi-service business workflow, which ShareWise does not currently have.

**Why the Finance Messaging Gateway?** Finance is sharded. If RabbitMQ bindings routed events to shards directly, we would maintain the partition map twice (HTTP routing and broker bindings). The gateway converts each event into an HTTP request through the one routing gateway, so there is a single source of shard assignment. It holds no state; several replicas compete for messages.

## 17. Security across services

- **User requests:** every service verifies the IAM JWT and, where needed, Group attestations locally with the issuers' **public keys**. The existing issuer-qualified trust configuration already treats IAM and Groups as independent issuers, so this carries over without redesign.
- **Service-to-service requests:** the calling service signs a short-lived, audience-restricted **service JWT** with its own key and a distinct issuer and profile. The receiver authorizes the specific internal capability. A service token authenticates the workload, not a user; calls made on behalf of a user additionally carry the user's identity and session binding.
- **Private endpoints** (the domain principal providers' verification endpoints, event-ingress routes) are not exposed through the public gateway.
- **Revocation** remains bounded by short token lifetimes. Faster revocation (session-revoked events, consumer-side revocation lists) is an optional extension.

## 18. Data ownership: database per service

Each service gets its **own logical database, credentials and Flyway migrations**; physical PostgreSQL hosts may be shared where that is operationally sensible. Because there are already no cross-schema joins or foreign keys, the existing schemas move almost unchanged:

| Today | Target |
| --- | --- |
| `identity` schema | IAM database |
| `groups` schema | Groups database |
| `finance` schema | One database per Finance shard |
| `messaging.event_publication` (shared) | One outbox per producing service |

The two bootstrap migrations that copy data between contexts must run before the split, or be replaced by a replay or snapshot export through published contracts.

## 19. Scaling: the scale cube

| Axis | Meaning | ShareWise |
| --- | --- | --- |
| X: replication | Multiple identical instances behind a load balancer | Any service, including each Finance shard, sharing its database |
| Y: functional decomposition | Split by responsibility | IAM, Groups, Finance |
| Z: data partitioning | Split by data key | Complete financial groups distributed across Finance shards |

**Finance sharding.** Financial groups are independent of each other, so a group is the natural partition key. Each shard runs the same Finance image with its own database and owns all data of its groups (root, actors, expenses, settlements, history). Every financial transaction stays a **local ACID transaction** on one shard; no cross-shard coordination is needed. Finance instances do not know the global topology.

The **Finance Routing Gateway** routes by the group's UUIDv7 using **hierarchical radix partitioning** over its random suffix: for example, all groups ending in hex digit `5` go to one partition; if it becomes hot, it splits by the last two digits (`95`, `a5`, `b5`, ...) without touching other partitions. A logical partition need not map one-to-one to a physical instance.

Limit to state honestly: sharding spreads many groups across instances but does not speed up a single, extremely active group, because each group remains serialized by its root lock.

## 20. Resilience and observability

- **Synchronous calls** use bounded timeouts, a **circuit breaker** and retries with exponential backoff only where the operation is safe to retry. "Authority unavailable" is never turned into "permission granted": operations that need a current answer **fail closed**.
- **Event delivery** retains messages on transient failures, retries with backoff, and uses **bulkheads** so one unavailable shard cannot exhaust capacity for healthy shards.
- **Observability:** health checks, structured logs and metrics per service, collected with **Prometheus** and visualized with **Grafana**: throughput, latency, outbox backlog, failure rates, lock contention and load per shard. These measurements decide whether further optimizations (read replicas, materialized balances) are worth it.
- **Deployment:** containerized services, stateless gateways, RabbitMQ and service-owned databases, still on **Docker Compose**. A single host demonstrates logical distribution and partitioning, not high availability; Kubernetes is not required by the design.

## 21. Migration roadmap

**Status:** the target architecture is documented; the extraction order and cutover details are not yet decided (backlog Phase 9). The following is our proposed sequence.

The method is **Strangler Fig**: the monolith keeps running, and one context at a time is redirected to a new service behind the gateway, with a rollback path at each step.

1. **Harden the boundaries inside the monolith.** Give each context its own database role restricted to its own schema; move the event registry toward per-context outboxes; publish event and attestation contracts as versioned artifacts. This step changes no topology and is fully reversible.
2. **Introduce RabbitMQ while still a monolith.** Externalize the existing events to the broker through the outbox and consume them from the broker in parallel with the local listener. Consumers are idempotent, so overlapping delivery is safe. Retire the local listener only after the broker path is proven, including with broker outages and crashes.
3. **Extract Finance first.** It is the best first candidate: no module depends on it, it already authorizes without runtime calls, it consumes Group facts only through events, and it is the component that needs to scale. It receives its own database and deployment; Nginx routes `/api/finance/*` to it; the archival admin check becomes a private call to Groups. Cut over by draining outstanding publications, and keep the in-monolith Finance deployable for rollback.
4. **Extract Groups (and with it, IAM remains alone in the former monolith).** The IAM eligibility lookup becomes a private REST call with a service JWT and a circuit breaker. At this point the "monolith" is the IAM service.
5. **Shard Finance.** Add the Finance Routing Gateway and Messaging Gateway, start with one shard, then split partitions as measurements justify.
6. **Add observability and resilience testing** across services: fault injection for network failures, delayed and duplicate events, and rollback rehearsals.

The criterion for every step (from the [backlog](docs/internal/tasks/backlog.md#phase-9---evaluate-and-implement-selective-service-extraction)): the original business invariants remain testable across the new boundary, committed changes always keep a recoverable publication, and the extracted service owns its storage and deploys independently.

## 22. Trade-offs we accept

- **More moving parts.** Broker, gateways, several databases and service keys increase operational effort. The benefit is independent deployment and scaling; we would not migrate without a concrete driver such as load or team ownership.
- **Eventual consistency between services.** Replicas lag briefly; the UI and the reconciliation fallback handle it.
- **Credential staleness.** Attestations may outlive a membership change for their short lifetime.
- **Hot groups.** A single very active group is not accelerated by sharding.
- **Distributed debugging.** Requires correlation IDs, tracing and metrics that the monolith did not strictly need.

## 23. Likely questions

**Why did you start with a monolith?** Boundaries are cheap to correct inside one process. We designed service-ready boundaries (published APIs, own schemas, durable events, local authorization) and enforced them with architecture tests, so extraction replaces adapters rather than rewriting business logic.

**How do you guarantee an event is not lost?** The event is written in the same database transaction as the business change (transactional outbox). If the transaction commits, the event is recoverable; if it rolls back, the event never existed. Delivery is retried until the consumer succeeds.

**What about duplicates and ordering?** Delivery is at least once, so consumers are idempotent. Membership events carry a per-group revision; Finance ignores older or duplicate revisions, so ordering by the broker is not required.

**Exactly-once?** Not promised. We provide at-least-once delivery with idempotent effects, which yields the same observable result.

**Why not let Finance call Groups to check membership?** It would make every Finance request depend on Groups' availability and latency. Signed attestations let Finance decide locally; only archival requires a fresh authoritative check.

**What happens if RabbitMQ is down?** Producers keep committing; publications accumulate in their outbox and are delivered when the broker returns. Consumers catch up. No business transaction fails because of the broker.

**What happens if Groups is down?** Finance keeps working for callers holding valid attestations. New attestations and group operations fail until Groups recovers; archival fails closed.

**Do you need sagas?** Not for current flows. Replicating facts needs no compensation. We would introduce a saga only for a real multi-service business process.

**Why shard by group and not by user?** All financial invariants are per group; a group fits on one shard and every transaction stays local. Sharding by user would split groups across shards.

**Why UUIDv7?** Application-generated, time-ordered (good for B-tree indexes), globally unique without coordination, and its random suffix gives an even routing distribution.

**Is the shared database a problem today?** Ownership is enforced by Spring Modulith and code review, not by the database: the runtime role can access all schemas. Separate roles per context is the first migration step.

**Why do I need a hosts entry instead of just the IP address?** The VM has no DNS record, so the hosts file supplies one. The name is needed because certificate, SNI and `Host` checks, the token issuer, the `Origin` check and the host-only cookies are all tied to `https://sharewise.internal` (see [section 10](#10-build-cicd-and-deployment)). A stable name also survives an address change, which would otherwise change the issuer and end every session.

**Why do I need a hosts entry instead of just the IP address?** The VM has no DNS record, so the hosts file supplies one. The name is needed because certificate, SNI and `Host` checks, the token issuer, the `Origin` check and the host-only cookies are all tied to `https://sharewise.internal` (see [section 10](#10-build-cicd-and-deployment)). A stable name also survives an address change, which would otherwise change the issuer and end every session.

**Why is this not event sourcing?** The versioned tables are the source of truth. History comes from immutable versions plus a journal, not from replaying events. Integration events only notify other contexts.

**How was AI used?** Code was AI-assisted under a documented workflow: specification, plan, implementation in reviewed phases, independent review and human approval, with architecture tests and PostgreSQL-backed tests as objective checks.

## 24. Further reading

| Topic | Document |
| --- | --- |
| Overall architecture and target microservices | [docs/architecture-overview.md](docs/architecture-overview.md) |
| Current modulith diagram | [docs/assets/modulith-overview.svg](docs/assets/modulith-overview.svg) |
| Technology map | [docs/stack/overview.md](docs/stack/overview.md) |
| Module structure and conventions | [docs/architecture.md](docs/architecture.md) |
| Domain model, invariants, lifecycle | [docs/data-model-design.md](docs/data-model-design.md) |
| Event delivery and recovery (implemented) | [docs/architecture/messaging.md](docs/architecture/messaging.md) |
| Broker externalization and service extraction | [docs/stack/messaging.md](docs/stack/messaging.md#service-extraction) |
| Authentication and sessions | [docs/stack/security.md](docs/stack/security.md) |
| Group attestations and challenge flow | [docs/architecture/distributed-authorization.md](docs/architecture/distributed-authorization.md) |
| Database, schemas, Finance persistence | [docs/architecture/persistence.md](docs/architecture/persistence.md) |
| Frontend structure | [docs/architecture/frontend.md](docs/architecture/frontend.md) |
| Local deployment | [deploy/README.md](deploy/README.md) |
| Production host operations and access | [deploy/host/README.md](deploy/host/README.md) |
| Backlog and roadmap | [docs/internal/tasks/backlog.md](docs/internal/tasks/backlog.md) |

# ShareWise

ShareWise is a group expense-sharing and bookkeeping application. Members record expenses and settlements of payments made outside the application, calculate their current balances, and inspect the group's financial position at earlier revisions. It does **not** move money, verify external payments, or enforce debts.

The repository is an **early implementation baseline**, not a finished product. The backend contains platform foundations, IAM account and session workflows, Group Management's group creation, metadata editing, membership administration and shareable invitations, and Finance group/actor persistence with transaction-bound root locking, immutable Expense and Settlement mutations, revision-aware reads and exact net balance projections. Closing, reopening and archiving a group's finances are implemented. The frontend has a selected visual design, the responsive, sign-in-gated group workspace and invitation acceptance, static demonstration routes and shared API transport. The architecture documents describe implemented components; the stack design and domain model describe the wider product contracts.

## Repository layout

| Path | Purpose |
| --- | --- |
| `src/backend/sharewise/` | Java 25 / Spring Boot 4.2 Maven starter |
| `src/frontend/` | Next.js 16.4 / React 19 / TypeScript frontend |
| `docs/architecture-overview.md` | **Start here:** architectural principles, current modular monolith and target microservices architecture |
| `docs/stack/overview.md` | Technical architecture, technology map and links to detailed stack decisions |
| `docs/data-model-design.md` | Domain ownership, financial invariants, and historical revision semantics |
| `docs/architecture.md` | Component-level hexagonal/modulith architecture and service conventions |
| `docs/architecture/distributed-authorization.md` | Primary/domain trust, claim admission, authorization challenges and frontend caches |
| `docs/architecture/frontend.md` | Frontend module ownership and browser API boundary |
| `docs/architecture/tests.md` | Backend Unit, Integration and E2E boundaries, isolation and evidence guarantees |
| `docs/architecture/persistence.md` | Implemented database ownership, migrations, privileges and persistence adapter boundaries |
| `docs/stack/messaging.md` | Preliminary cross-context event delivery, idempotency and recovery design |
| `docs/stack/security.md` | IAM, JWT/refresh, invitations and security design |
| `docs/development.md` | Local development, build and validation guidance |
| `docs/development/tests.md` | Backend test suites, PostgreSQL fixtures, local commands and CI diagnostics |
| `docs/development/frontend.md` | Frontend implementation and validation guide |
| `docs/development/ai-development-workflow.md` | AI-assisted task planning, requirements, test design, iterative QA and human review |
| `docs/file-management-acl-proposal.md` | Optional **unaccepted generic file ACL** design building on the domain-attestation trust model |
| `.agents/skills/` | Repository-local agent skills |

The diagrams under `docs/assets/` are design material; the ER-style persistence diagram may show physical revision IDs and storage conventions that are intentionally absent from the conceptual domain model.

## Development

The devcontainer (`.devcontainer/`) provisions a Java 25 toolchain, Maven, Node.js 24 and npm. It requires container/build-image and network access for initial setup. Without the devcontainer, install the corresponding toolchains locally.

Backend:

```sh
cd src/backend/sharewise
./mvnw -Punit-tests clean verify
./mvnw spring-boot:run
```

Frontend (separate terminal):

```sh
cd src/frontend
npm ci
npm run dev
```

The frontend runs on port 3000 and the backend on port 8080 in the provided starter setup. The backend exposes a readiness endpoint at `/api/system/v1/health`; the full financial APIs are not yet implemented.

For local production-style Compose startup and teardown, use the [deployment guide](deploy/README.md). Production images are published from protected GitLab refs; the [CI guide](docs/development/tests.md#ci-and-diagnostics) describes versioning and paired digest evidence.

For setup and application builds, consult the [development guide](docs/development.md). The backend [test guide](docs/development/tests.md) covers the separate PostgreSQL Integration and E2E gates. The backend runs on PostgreSQL 18 with Flyway migrations; the dev container provides the database.

## Architecture and contribution guidance

ShareWise is a modular monolith designed around five bounded contexts: **User & Identity**, **Group**, **Financial**, **File**, and **Notification Management**. The design anticipates independently deployed services, with published module APIs, durable integration events, and independent data ownership. Finance owns a group-scoped root-locking boundary and an immutable revision ledger shared by Expenses and Settlements.

Start with the [architecture overview](docs/architecture-overview.md) for the current system and target microservices architecture. The [technical stack overview](docs/stack/overview.md) explains where the technologies fit. Read [architecture](docs/architecture.md) and [domain model](docs/data-model-design.md) before implementing business features. Coding agents should also read [AGENTS.md](AGENTS.md); its associated [engineering-quality skill](.agents/skills/engineering-quality/SKILL.md) provides reusable architectural and engineering-quality guidance.

# ShareWise

ShareWise is a group expense-sharing and bookkeeping application. Members record expenses and settlements of payments made outside the application, calculate their current balances, and inspect the group's financial position at earlier revisions. It does **not** move money, verify external payments, or enforce debts.

ShareWise runs as a modular monolith with implemented IAM, Group Management and Finance capabilities, including account and session workflows, group membership and invitations, expenses, settlements, balances, financial lifecycle transitions and historical views. The repository is an implementation baseline rather than a finished product. The architecture preserves the consistency of each financial group while preparing the bounded contexts for independent deployment. The [architecture overview](docs/architecture-overview.md) explains the current system and the target microservice architecture.

## Documentation

Start with the [documentation index](docs/README.md), which routes readers to the relevant architecture, design, development and planning material.

- [Architecture and domain model](docs/README.md#understand-the-system): System topology, ownership, business contracts and implemented mechanisms.
- [Development guides](docs/development/README.md): Environment setup, testing, frontend development and contribution workflows.
- [Deployment](deploy/README.md): Local k3d cluster, staging Flux, smoke, benchmark and links to host operations.
- [Implementation planning](docs/internal/README.md): Roadmap, phase foundations, specifications, plans and acceptance records.

## Repository layout

The [backend](src/backend/sharewise/) is a Java 25 / Spring Boot Maven reactor with business and client libraries composed by the modulith host; the [frontend](src/frontend/) is a Next.js / React / TypeScript application. Runtime packaging and deployment configuration live in [deploy/](deploy/). Product documentation lives in [docs/](docs/README.md), and repository-local agent guidance is maintained in [AGENTS.md](AGENTS.md) and [.agents/skills/](.agents/skills/).

## Development

The devcontainer (`.devcontainer/`) provisions a Java 25 toolchain, Maven, Node.js 24 and npm. It requires container/build-image and network access for initial setup. Without the devcontainer, install the corresponding toolchains locally.

Backend:

```sh
cd src/backend/sharewise
./mvnw -Punit-tests clean verify
java -Djdk.httpclient.disableRetryConnect=true -Djdk.httpclient.enableAllMethodRetry=false -jar hosts/modulith/target/sharewise-0.0.1-SNAPSHOT.jar
```

Frontend (separate terminal):

```sh
cd src/frontend
npm ci
npm run dev
```

The frontend runs on port 3000 and the backend on port 8080 in the provided starter setup. The backend exposes a readiness endpoint at `/api/system/v1/health`.

For the local Kubernetes deployment, use the [deployment guide](deploy/README.md). The [deployment topology](docs/architecture/deployment.md) explains the developer, staging and production profiles. The backend uses PostgreSQL 18 with Flyway migrations; the Dev Container supplies a development database, and k3d runs the deployed PostgreSQL. The [development environment](docs/development.md) explains configuration and builds; the [development guides](docs/development/README.md) cover PostgreSQL Integration and E2E tests, frontend development, CI and deployment acceptance.

## Architecture and contribution guidance

Before implementing business features, read the [application architecture](docs/architecture.md) and [domain model](docs/data-model-design.md). The [AI-assisted development workflow](docs/development/ai-development-workflow.md) defines task planning, quality gates and human review. Coding agents must also follow [AGENTS.md](AGENTS.md) and the applicable repository-local skills.

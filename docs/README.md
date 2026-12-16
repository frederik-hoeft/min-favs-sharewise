# ShareWise documentation

Start with the [architecture overview](architecture-overview.md) to understand the current modular monolith, its bounded contexts and the target microservice architecture. The documentation separates implemented architecture, product and technology design, development guidance and implementation planning so that readers can distinguish current guarantees from proposed contracts.

## Understand the system

- [Domain model and financial history](data-model-design.md): Business ownership, group membership, expenses, settlements, accounting and revision semantics.
- [Application architecture](architecture.md): Module boundaries, hexagonal architecture and operation-oriented service composition.
- [Architecture topics](architecture/README.md): Detailed explanations of credentials, authorization, transactions, persistence, messaging, frontend and tests.
- [Technical stack and design decisions](stack/README.md): Technology selection, target contracts and supporting alternatives.
- [Visual design](design/README.md): The selected visual direction and its presentation conventions.
- [Diagrams and editable sources](assets/README.md): System topology, domain and relational models, and authorization flows.

## Develop and operate

- [Development environment](development.md): Toolchains, devcontainer, local configuration and builds.
- [Development guides](development/README.md): Backend tests, frontend development, deployment acceptance and contribution workflows.
- [Deployment guide](../deploy/README.md): Local production-style startup, runtime configuration and smoke checks.
- [Production host runbook](../deploy/host/README.md): Host setup, release deployment, rollback and recovery for the existing deployment.

## Plan and review changes

- [Implementation planning](internal/README.md): Shared phase foundations, backlog and task-level specifications, plans and acceptance evidence.
- [File access-control proposal](file-management-acl-proposal.md): An optional, unadopted design for scoped attestations and generic file ACLs.

When adding or moving documentation, update the nearest directory index and keep the full contract in its authoritative document.

Back to the [repository overview](../README.md).

# Application architecture topics

The [architecture overview](../architecture-overview.md) describes the system as a whole; [application architecture](../architecture.md) explains how its modules and application operations are organized. Use the documents below for the implemented mechanisms and their guarantees. Future designs and technology-selection rationale belong in the [stack documentation](../stack/README.md).

## Application execution and data ownership

- [Operation-scoped dependency injection](dependency-injection.md): Operation lifetime, service resolution, dispatch and nested scopes.
- [Application transaction management](transactions.md): Application-owned transaction segments, commit and rollback semantics.
- [Persistence foundation](persistence.md): Database ownership, migration roles, persistence adapters and generated metadata.
- [Cross-context event messaging](messaging.md): Transactional publication, asynchronous delivery, recovery and integration facts.
- [Inter-service HTTP](inter-service-http.md): Destination composition, authenticated request dispatch, response contracts, timeout, retry and failure isolation.

## Identity and authorization

- [Verified credentials and operation identity](verified-credentials.md): Credential profiles, verification, admission and operation-scoped evidence.
- [Challenge-driven distributed authorization](distributed-authorization.md): Authority trust, scoped attestations, local authorization and client-side requirement learning.

## Clients and verification

- [Frontend architecture](frontend.md): Route composition, domain ownership, browser API transport and financial workspace.
- [Backend test architecture](tests.md): Unit, Integration and E2E isolation boundaries and the evidence each provides.

## Runtime packaging

- [Deployment topology](deployment.md): Shared Kubernetes workload graph, parallel monitoring plane (dashboards and optional Grafana Discord alerting), developer/staging/production profiles, GitOps ownership and the pending native host gate.

Back to [documentation index](../README.md).

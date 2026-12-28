# Technical stack and design decisions

The [technical stack overview](overview.md) maps the technologies to their responsibilities and records implementation status. These documents explain selected approaches, target designs and alternatives; the [application architecture](../architecture/README.md) is authoritative for implemented behavior. Read status notes before using a proposal as an implementation contract.

## Identity and security

- [Identity and authorization design](security.md): IAM sessions, credentials, domain attestations, authority verification and remaining extraction work.
- [Security alternatives](security-alternatives.md): Rationale behind the selected authentication and authorization model.
- [Claims-context design reference](claims-context-proposal.md): Superseded design reference; use the implemented credential and authorization architecture for current contracts.

## Execution and persistence

- [Dependency injection](dependency-injection.md): Implementation status and links to the operation-scope architecture.
- [Dependency injection alternatives](dependency-injection-alternatives.md): Rationale for the Spring-based operation-scope selection.
- [Persistence](persistence.md): Implementation status and planned persistence adapters.
- [Persistence alternatives](persistence-alternatives.md): Technology-selection rationale for the persistence foundation.

## Integration

- [Messaging design](messaging.md): Target event-delivery architecture and its relationship to the implemented publication registry.
- [Messaging alternatives](messaging-alternatives.md): Rationale for the selected integration mechanism.
- [Phase 9 foundation](../internal/integration/phase-9-foundation.md): Proposed distributed deployment and integration contracts, subject to P9.0 approval. Implemented local Kubernetes/GitOps behavior lives in the [deployment topology](../architecture/deployment.md).

Back to [documentation index](../README.md).

# Architecture and domain diagrams

These exports illustrate ShareWise's system topology, domain model and authorization flows. Read them with the [architecture overview](../architecture-overview.md), [domain model](../data-model-design.md) and [distributed authorization architecture](../architecture/distributed-authorization.md), which explain their status and semantics. The [editable diagram sources](src/README.md) are kept separately.

## System topology

- **Modular monolith** ([SVG](modulith-overview.svg) · [PDF](modulith-overview.pdf) · [PNG](modulith-overview.png)): Current topology and module boundaries.
- **Microservices overview** ([SVG](microservices-overview.svg) · [PDF](microservices-overview.pdf) · [PNG](microservices-overview.png)): Microservice topology design material.
- [Target microservices architecture](target-microservices-architecture.svg): Target distributed topology in the architecture overview.
- **Finance** ([SVG](finance.svg) · [PDF](finance.pdf) · [PNG](finance.png)): Finance topology design material.
- **Finance routing gateway** ([SVG](finance-routing-gateway.svg) · [PDF](finance-routing-gateway.pdf) · [PNG](finance-routing-gateway.png)): Group-wise partition routing.
- **Hexagonal architecture** ([SVG](hexagonal-architecture.svg) · [PDF](hexagonal-architecture.pdf) · [PNG](hexagonal-architecture.png)): Application and adapter boundaries.

## Domain and data models

- **Domain overview** ([SVG](domain-model-overview.svg) · [PNG](domain-model-overview.png)): Conceptual domain and aggregate ownership.
- **Finance domain** ([SVG](domain-model-finance.svg)): Financial domain model.
- **Versioned data-model sketch** ([SVG](data-model-versioned.svg)): Earlier physical copy-on-write model; read with the domain model.
- **Relational ER diagram** ([SVG](er-data-model.svg) · [PDF](er-data-model.pdf)): Authoritative visual persistence model for the phase handoffs.

## Authorization

- **Authorization request flow** ([SVG](authz-request-flow.svg)): Credential acquisition and request flow.
- **Authorization policy learning** ([SVG](authz-policy-learning.svg)): Challenge-driven requirement learning.

Back to the [documentation index](../README.md).

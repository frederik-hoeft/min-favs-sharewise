# P9.2b1/b4 - H1 discussion notes and decisions

**Status:** H1 follow-up record. **Specification:** [Agreed architecture](specification.md). **Plan:** [Implementation plan](plan.md). Original review wording: [h1-acceptance-review.md](h1-acceptance-review.md). Round-2 wording: [h1-rereview.md](h1-rereview.md). Round-3 wording: [h1-round3-review.md](h1-round3-review.md).

Decided items below are the H1-F contract (closed at `dd8dce64`) and record the handoff split for P9.2b2/b3; the [combined successor specification](../p9.2b2-b3-remote-authority/specification.md) revises the forward timeout and HTTP composition contract. Remaining H1-H work is grouped in the plan. They do not claim deferred work is already implemented. The open BouncyCastle question does not block H1-H.

## Composed remote admission (T06)

P9.2b1/b4 does not add another DestinationHttpClient composition for operation-source → outbound client → recipient ingress. That remaining case belongs to P9.2b2 (Groups→IAM) and P9.2b3 (Finance→Groups). Tests must select the real remote adapters rather than a local/module-port smoke path: exact original operation-admitted IAM forwarding, recipient capability and mediator provenance, and prevention of unintended multi-hop delegation, including negative paths.

## Outbound HTTP ownership (T09, T11, T21)

The authoritative split lives in [specification D4 and C9](specification.md#d4---outbound-http-infrastructure-and-resilience) and in the P9.2b1/b2/b3 backlog entries. This task owns authentication, explicit delegation, bounded parsing, structured transport outcomes (capability/ingress 403 is unavailability), verified HTTPS, destination isolation, the current circuit breaker and GET-only replay-safe retry. P9.2b2/b3 own typed response interpretation and the remaining resilience composition (per-destination bulkhead, cancellable per-network-attempt response timeout, classified transient-only retry including replay-safe verification POST, independent attempt circuit accounting). The combined successor specification supersedes the former whole-call budget and defines the dispatch-handler composition; no generic interceptor framework. Do not treat the deferred properties as implemented here.

## Compose cutover (T01)

The currently deployed Compose instance remains on its existing release until K3s replaces it. Playground data may move with an optional PostgreSQL dump/restore. Signing keys, certificates and JWT continuity across the raw-key-to-PKIX boundary are out of scope; users reauthenticate. There is no in-place Compose cutover and no automatic rollback across that format boundary. Fresh PKIX Compose provisioning and ordinary same-format behavior stay supported while Compose remains in the repository. H1-F5 removed the unreliable cross-format rollback guard rather than adding dual-key compatibility. k3d leaf renewal and CA replacement stay in this task (D5/C12).

## `JwtSignerName` coupling

Retain the canonical category/purpose/deployment URI SAN wire format. Move IAM- and Groups-specific purpose restrictions and convenience factories out of generic `JwtSignerName` / `JwtSignerPolicy` into the owning authority client or profile definitions (H1-F2). The shared parser validates canonical syntax; generic policy matches category and purpose exactly; the service protocol binds its certified logical principal and deployment. Composition supplies the authority-owned policy. Verification does not accept arbitrary caller-provided names.

## Registered JWT claim names in `PkixJwtSignatureService`

Investigate Nimbus `JWTClaimsSet.getRegisteredNames()` and reuse it where the semantics match the fields copied through typed setters. Otherwise hoist a single named immutable set out of the signing path (H1-F2). Distinguish serialization-reserved names from credential-specific prohibited or required claims. `JwtCredentialClaims` remains the home of profile claim rules.

## Comment density in the PKIX JWT layer

Document trust boundaries, accepted and forbidden states, fail-closed behavior, ordering and concurrency or lifecycle assumptions. High-risk non-trivial helpers and internal APIs get meaningful JavaDoc plus inline rationale where control flow is subtle (H1-F6). Do not restate each line. Trivial members need no boilerplate.

## Header and token budgets

One canonical location per layer: backend protocol constants, frontend protocol constants, and infrastructure configuration. A single documentation section records purpose, values, units, relationships and pointers; each location comments a link back (H1-F6). Keep distinct per-token, count, aggregate and proxy/server limits, including separator overhead. Do not generate a cross-language manifest. Do not silently duplicate magic numbers within a layer. The server header-size limit is a shared host infrastructure setting, separate from credential-protocol limits.

## BouncyCastle inclusion

`bcpkix-jdk18on` 1.80 is a test-scoped dependency of `shared` (`PkixTestCertificates`) and a main-scoped dependency of `test-support` (`CredentialCertificates`). Production code uses JCA/PKIX and Nimbus only. `shared` cannot depend on `test-support`, so the cert factory is duplicated.

This remains an open H1 question: whether BouncyCastle stays test-only, whether the two factories stay duplicated, and whether a future test-only helper module is worth the extra artifact. It does not block H1 aggregate.

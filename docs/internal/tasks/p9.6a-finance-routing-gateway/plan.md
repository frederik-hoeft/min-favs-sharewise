# P9.6a - Implementation plan

**Status:** Proposed for human review (H0). Implementation has not started and does not start before H0 approval. Follows the default human-gated [AI development workflow](../../../development/ai-development-workflow.md). **Specification:** [P9.6a specification](specification.md).

## H0 - Specification and plan approval

- [ ] Human reviews and approves the [specification](specification.md) and this plan, including:
    1. Spring Cloud Gateway Server WebMVC with Resilience4j, and the JDK `HttpClient` fallback if [OQ-1](specification.md#open-questions) finds no compatible train.
    2. Port-based route classification ([OQ-3](specification.md#open-questions)).
    3. The gateway response contract (D6), which P9.6b depends on.
- [ ] Resolve [OQ-2](specification.md#open-questions) (group IDs are UUIDv7) before approval.
- [ ] Commit and push the approved specification and plan to the task branch before dependent implementation.
- [ ] Record the baseline commit.

P9.6a does not depend on RabbitMQ (P9.3a) or on an extracted Finance service (P9.2c1). It is verified against in-process mock shards and, for T13, against the modulith on k3d.

## Verification strategy

- Unit and component tests: `./mvnw -pl hosts/finance-routing-gateway -am -Punit-tests verify`; full reactor `-Punit-tests verify` at each phase gate. Existing `hosts/modulith` architecture tests must stay green.
- Java code uses explicit local and loop variable types (no `var`).
- Each phase ends with `python3 scripts/ci/check-source-encoding.py`, `python3 scripts/ci/check-script-modes.py`, `git diff --check`, a self-review against the specification and the [review checklist](../../../../.agents/skills/engineering-quality/references/review-checklist.md), and a human review of the increment.

## Phase A - Module skeleton and routing engine

**Covers:** D1–D3, D8; INV-1–INV-3; P96A-T01–T04.

- [ ] Add the canonical UUIDv7 check to `shared::identifiers` with unit tests.
- [ ] Add `hosts/finance-routing-gateway` to the reactor with Spring Boot WebMVC and Actuator only; the Spring Cloud and Resilience4j dependencies follow in Phase B after OQ-1.
- [ ] Implement typed `@ConfigurationProperties` for shards, partitions, the plaintext flag and the three ports.
- [ ] Implement the radix-16 trie with last-character-first ordering, longest-suffix lookup and fail-closed validation.
- [ ] Implement the raw-URI classifier filter with port-based route classes.
- [ ] Unit tests for P96A-T01–T04.

**Gate:** The module builds in the reactor; routing and validation tests pass offline; the gateway classpath contains no business module, database or security dependency.

## Phase B - Proxy, response contract and per-shard resilience

**Covers:** D4–D6; INV-4–INV-7; P96A-T05–T09, P96A-T11.

- [ ] Resolve OQ-1; add the selected proxy and Resilience4j dependencies, importing any Spring Cloud BOM only in this module.
- [ ] One route per allowlisted shard, selected by a trie-backed predicate, forwarding raw path, query, body and credential headers; built-in hop-by-hop handling; no redirects and no retries.
- [ ] Per-shard circuit breaker and bulkhead (`maxWaitDuration=0`) as route filters; `4xx` and `500` not counted as failures.
- [ ] Gateway-originated `ProblemDetail` responses exactly as in D6; no credential material in logs or bodies.
- [ ] Component tests with two in-process mock shards for P96A-T05–T09 and T11, including sustained mixed load during a shard B outage and recovery.

**Gate:** Forwarding and isolation tests pass deterministically under concurrency; self-review confirms no fallback, no retry and no credential logging.

## Phase C - TLS, observability, packaging and deployed evidence

**Covers:** D7; INV-6; P96A-T10, P96A-T12, P96A-T13.

- [ ] Spring Boot SSL bundles for outbound shard HTTPS and inbound connectors; fail closed without trust material unless the plaintext flag is set.
- [ ] Actuator probes on the management port; bounded Micrometer and Resilience4j metrics.
- [ ] Component tests P96A-T10 (test CA) and P96A-T12 (tags and redaction).
- [ ] Reproducible Dockerfile without fixtures or secrets, following P9.4a packaging conventions.
- [ ] P96A-T13: disposable k3d namespace with the gateway in front of the modulith on a single-shard map; run Finance journeys and `bench-k3d.sh --scenario hot-spread` with and without the gateway; record the overhead. The developer and production topologies stay unchanged until P9.2c1/P9.6c.

**Gate:** TLS, observability and redaction tests pass; the image builds; T13 evidence is recorded, or its unavailability is reported explicitly.

## Phase D - Integration with P9.6b and aggregate acceptance (H1)

- [ ] End-to-end local check with the P9.6b CLI simulator through the gateway to two mock shards (P96B-T07).
- [ ] Refresh and revalidate the offline Maven handoff for the new descriptors through the maintainer workflow; confirm CI collects the new module's test reports.
- [ ] Full reactor Unit gate.
- [ ] **H1:** Human reviews the complete diff, test results, isolation and overhead evidence and any unavailable checks.

## Phase E - Documentation and final review (H2)

- [ ] After H1, reconcile steady-state documentation (`docs/architecture.md`, `deploy/README.md` where image or port conventions change) following the [documentation skill](../../../../.agents/skills/documentation/SKILL.md).
- [ ] **H2:** Independent review, local smoke once the gateway is in the deployed topology, manual acceptance and merge authorization. Mark P9.6a in the backlog only after acceptance.

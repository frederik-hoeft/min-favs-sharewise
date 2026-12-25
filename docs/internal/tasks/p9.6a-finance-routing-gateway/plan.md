# P9.6a - Implementation plan

**Status:** Approved at H0 (2026-12-25). Commit and push this approved baseline before writing Phase A code. Follows the default human-gated [AI development workflow](../../../development/ai-development-workflow.md). **Specification:** [P9.6a specification](specification.md).

## H0 - Specification and plan approval

- **Approved H0 baseline:** `29e0a76c` on `task/p9.6-finance-gateways` (clean except untracked `docs/lecture_slides/`).
- **H0 decisions recorded (2026-12-25):**
    1. **Zero reactor dependencies (option a):** Neither gateway depends on `sharewise-shared` (which transitively pulls Spring Security, `spring-security-oauth2-jose`, `spring-orm`, JPA, jOOQ and Spring Modulith APIs). Each gateway contains the small pure-Java RFC 9562 UUIDv7 check locally, keeping the Phase A classpath gate intact.
    2. **UUIDv7 check scope (OQ-2):** Approved. `groups.groups.id` uses PostgreSQL `DEFAULT uuidv7()` (`V202611251200__groups_core_tables.sql`) and no SQL migrations seed non-v7 group IDs. Existing tests that bypass the gateway use synthetic non-v7 literals or `UUID.randomUUID()` (`GroupInvitationSchemaE2E`, `GroupMigrationE2E`, Finance unit/E2E tests, and mocked `deploy/tests/test_api_http_smoke.py`); future tests sending traffic through P9.6a must use valid UUIDv7 group IDs.
    3. **P9.3c alignment (OQ-4):** Confirmed against proposed `task/p9.3c-finance-projection-ingress` (`/api/finance/v1/groups/{groupId}/internal/events/{group-created,member-added,member-removed}`).
    4. **Port-based classification (OQ-3) and response contract (D6):** Approved.

- [x] Human reviews and approves the [specification](specification.md) and this plan, including:
    1. Spring Cloud Gateway Server WebMVC with Resilience4j, and the JDK `HttpClient` fallback if [OQ-1](specification.md#open-questions) finds no compatible train for Spring Boot 4.2.0 (needed before Phase B).
    2. Port-based route classification ([OQ-3](specification.md#open-questions)): public connector, internal connector and management port.
    3. The gateway response contract (D6), which P9.6b depends on.
    4. Zero reactor dependencies (option a) and Phase A UUIDv7 scope (OQ-2).
    5. Initial configuration defaults (OQ-5 timeouts/bulkhead/breaker, OQ-6 1 MiB internal body limit, OQ-7 TLS DNS/cert names) — provisional defaults until Phase C / P9.4e.
- [x] Reconcile the zero-reactor-dependency decision in specification D1, D3 and Phase A below.
- [x] Commit and push the approved specification and plan to `task/p9.6-finance-gateways` before dependent implementation.
- [x] Record the final approved H0 baseline commit (`29e0a76c`).

P9.6a does not depend on RabbitMQ (P9.3a) or on an extracted Finance service (P9.2c1). It is verified against in-process mock shards and, for T13, against the modulith on k3d.

## Verification strategy

- Unit and component tests: `./mvnw -pl hosts/finance-routing-gateway -am -Punit-tests verify`; full reactor `-Punit-tests verify` at each phase gate. Existing `hosts/modulith` architecture tests must stay green.
- Java code uses explicit local and loop variable types (no `var`).
- Each phase ends with `python3 scripts/ci/check-source-encoding.py`, `python3 scripts/ci/check-script-modes.py`, `git diff --check`, a self-review against the specification and the [review checklist](../../../../.agents/skills/engineering-quality/references/review-checklist.md), and a human review of the increment. If `python3` is unavailable in the local sandbox, check UTF-8/LF/no-BOM directly and record the script check as pending CI/host verification.

## Phase A - Module skeleton and routing engine

**Covers:** D1–D3, D8; INV-1–INV-3; P96A-T01–T04.

- [x] Add a local pure-Java canonical RFC 9562 UUIDv7 check inside `hosts/finance-routing-gateway` (no dependency on `shared`) with unit tests.
- [x] Add `hosts/finance-routing-gateway` to the reactor with Spring Boot WebMVC and Actuator only; the Spring Cloud and Resilience4j dependencies follow in Phase B after OQ-1.
- [x] Implement typed `@ConfigurationProperties` for shards, partitions, the plaintext flag and the three ports.
- [x] Implement the radix-16 trie with last-character-first ordering, longest-suffix lookup and fail-closed validation.
- [x] Implement the raw-URI classifier filter with port-based route classes.
- [x] Unit tests for P96A-T01–T04.

**Gate:** The module builds in the reactor; routing and validation tests pass offline; the gateway classpath contains no business module, database or security dependency. *(Verified 2026-12-25: full reactor `-Punit-tests -DtestParallelism=2 clean verify` passed 987 tests incl. `ApplicationModuleStructureTests` 16/16; after Phase A review fixes, `hosts/finance-routing-gateway` passed 52/52 offline tests and `BOOT-INF/lib/` contains 42 JARs with zero business/DB/security dependencies.)*

## Phase B - Proxy, response contract and per-shard resilience

**Covers:** D4–D6; INV-4–INV-7; P96A-T05–T09, P96A-T11.

- [x] Resolve OQ-1; add the selected proxy and Resilience4j dependencies, importing any Spring Cloud BOM only in this module.
- [x] One route per allowlisted shard, selected by a trie-backed predicate, forwarding raw path, query, body and credential headers; built-in hop-by-hop handling; no redirects and no retries.
- [x] Per-shard circuit breaker and bulkhead (`maxWaitDuration=0`) as route filters; `4xx` and `500` not counted as failures.
- [x] Gateway-originated `ProblemDetail` responses exactly as in D6; no credential material in logs or bodies.
- [x] Component tests with two in-process mock shards for P96A-T05–T09 and T11, including sustained mixed load during a shard B outage and recovery.

**Gate:** Forwarding and isolation tests pass deterministically under concurrency; self-review confirms no fallback, no retry and no credential logging. *(Verified 2026-12-25: full reactor `-Punit-tests -DtestParallelism=2 clean verify` passed 1,002 tests incl. `ApplicationModuleStructureTests` 16/16 and `sharewise-finance-routing-gateway` 62/62; OQ-1, transitive JARs and built-in hop-by-hop filter scope recorded in [specification.md](specification.md).)*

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

# P9.6b - Implementation plan

**Status:** Proposed for human review (H0). Implementation has not started and does not start before H0 approval. Follows the default human-gated [AI development workflow](../../../development/ai-development-workflow.md). **Specification:** [P9.6b specification](specification.md).

## H0 - Specification and plan approval

- [ ] Human reviews and approves the [specification](specification.md) and this plan, including:
    1. AMQP transport with the logical type in message properties (D2).
    2. The transport-neutral core, the test-only CLI simulator and the AMQP listener as a separate adapter.
    3. No shard awareness and no global circuit breaker (D3).
    4. The outcome classification (D5), including `404` as recoverable ([OQ-4](specification.md#open-questions)).
- [ ] Confirm P9.3a's OQ-3 (whether the 30 s fixed retry delay fits shard outage expectations) and finish the remaining open items ([OQ-5–OQ-7](specification.md#open-questions)); P9.3a (OQ-1, OQ-2) and P9.3c (OQ-3, OQ-4) contract alignment is recorded in the specification. Phase D still waits on the merged implementations.
- [ ] Commit and push the approved specification and plan to the task branch before dependent implementation.
- [ ] Record the baseline commit.

## Verification strategy

- Phases A–C need no RabbitMQ, PostgreSQL or deployed services: `./mvnw -pl hosts/finance-messaging-gateway -am -Punit-tests verify`. Phase B additionally runs the CLI against a local P9.6a with mock shards.
- Phase D needs a real RabbitMQ broker with the P9.3a topology.
- Java code uses explicit local and loop variable types (no `var`).
- Each phase ends with the source-encoding, script-mode and `git diff --check` checks, a self-review against the specification and the [review checklist](../../../../.agents/skills/engineering-quality/references/review-checklist.md), and a human review of the increment.

## Phase A - Module, decoder and delivery core

**Covers:** D1–D5, D8; INV-1–INV-5; P96B-T01–T06.

- [ ] Add `hosts/finance-messaging-gateway` to the reactor with Spring Boot WebMVC (for the management port), Actuator and Jackson. `spring-boot-starter-amqp` follows in Phase D.
- [ ] Reuse the canonical UUIDv7 check in `shared::identifiers` (added by P9.6a Phase A, or here if P9.6b starts first).
- [ ] `IncomingGroupMessage`, the three fact commands and `StrictGroupFactDecoder` per D2.
- [ ] `ServiceCredentialProvider` port and `FinanceProjectionHttpClient` over the JDK `HttpClient`: bounded timeouts, no retries, one target URL, strict correlation.
- [ ] `ProjectionDeliveryService` with the D5 classification.
- [ ] Unit and mock-HTTP component tests P96B-T01–T06.

**Gate:** Tests pass offline; the module has no partition logic, circuit breaker or business module dependency.

## Phase B - CLI simulator

**Covers:** D6; INV-6; P96B-T07.

- [ ] CLI runner in test sources only, reading JSON-lines AMQP message representations, with `--target-url`, `--concurrency` and `--fail-on-non-ack`.
- [ ] Sample JSON-lines fixtures for all three types and usage notes in the test resources.
- [ ] P96B-T07 against a local P9.6a with mock shards A (healthy) and B (failing).

**Gate:** `CLI → P9.6b → P9.6a → mock shards` shows continuous A acknowledgments while B fails fast with retries.

## Phase C - TLS, observability and packaging (H1)

**Covers:** D8; INV-6; P96B-T09.

- [ ] SSL bundle for outbound HTTPS; management port with probes and bounded metrics; redaction.
- [ ] Reproducible Dockerfile without the simulator, stubs or secrets; production startup fails without a configured credential provider when authentication is enabled.
- [ ] **H1:** Human reviews Phases A–C before the external integrations.

**Gate:** Phases A–C verified offline; packaging and redaction checks pass.

## Phase D - RabbitMQ, P9.3c and P9.2b1 integration

**Prerequisites:** P9.3a topology and answers to OQ-1/OQ-2, P9.3c routes (OQ-3), P9.2b1 signer (OQ-5).

- [ ] Align the decoder with P9.3a's message properties and the HTTP client with P9.3c's contract; replace the stub with the P9.2b1 credential provider.
- [ ] Spring AMQP listener per D7: manual acknowledgment, bounded prefetch and concurrency, P9.3a's retry and dead-letter mechanism, AMQPS, startup queue check.
- [ ] P96B-T08 against real RabbitMQ, first targeting the modulith, then P9.6a by configuration only.
- [ ] Refresh and revalidate the offline Maven handoff for the new descriptors; confirm CI collects the new module's test reports.

**Gate:** P96B-T08 passes; no loss window, immediate requeue loop or automatic abandonment.

## Phase E - Documentation and final review (H2)

- [ ] After aggregate acceptance, reconcile steady-state documentation (`docs/architecture.md`, `docs/architecture/messaging.md`, `deploy/README.md`) following the [documentation skill](../../../../.agents/skills/documentation/SKILL.md).
- [ ] **H2:** Independent review, local smoke once the broker-backed topology is deployed, manual acceptance and merge authorization. Mark P9.6b in the backlog only after acceptance.

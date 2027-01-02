# P9.6b - Implementation plan

**Status:** Approved at H0 (2026-12-25). Commit and push this approved baseline before writing Phase A code. Follows the default human-gated [AI development workflow](../../../development/ai-development-workflow.md). **Specification:** [P9.6b specification](specification.md).

## H0 - Specification and plan approval

- **Approved H0 baseline:** `29e0a76c` on `task/p9.6-finance-gateways` (clean except untracked `docs/lecture_slides/`).
- **Cross-task contract alignment already recorded:**
    - Proposed P9.3a (`origin/task/p9.3ab-broker-publication-spec`): `OQ-1` (AMQP properties, `membershipRevision` JSON integer, no `__TypeId__`, 4 KiB body limit) and `OQ-2` (`finance.group-projection`, 30 s retry queue, `sharewise.dead-letter` on a separate channel, `user_id` moved to `x-original-user-id`, `basicNack(requeue=false)` on transfer failure).
    - Proposed P9.3c (`origin/task/p9.3c-finance-projection-ingress`): `OQ-3` (three V1 paths, `200 OK` `COMMITTED`/`NO_OP`, `400 validation_failed`), `OQ-4` (valid facts never yield `404`/`409`/`422`), and Service Principal `finance-messaging-gateway` (`OQ-5`).
- **H0 decisions recorded (2026-12-25):**
    1. **Zero reactor dependencies (option a):** Aligned with P9.6a. The gateway does not depend on `sharewise-shared` and uses a local pure-Java RFC 9562 UUIDv7 check matching P9.6a.
    2. **UUIDv7 check scope (OQ-6):** Approved. `groups.groups.id` uses PostgreSQL `DEFAULT uuidv7()` and no SQL migrations seed non-v7 group IDs; only direct-DB/mocked tests bypassing the gateways use synthetic non-v7 IDs.
    3. **30 s fixed retry delay (P9.3a OQ-3):** Still to be confirmed with the P9.3a owner before Phase D; does not block Phases A–C.

- [x] Human reviews and approves the [specification](specification.md) and this plan, including:
    1. AMQP transport with the logical type in message properties (D2).
    2. The transport-neutral core, the test-only CLI simulator and the AMQP listener as a separate adapter.
    3. No shard awareness and no global circuit breaker (D3).
    4. The outcome classification (D5), including `404` as recoverable (OQ-4), `user_id` → `x-original-user-id` and `basicNack(requeue=false)` on failed dead-letter transfer.
    5. Zero reactor dependencies (option a) and provisional delivery limits (OQ-7: 4 KiB body limit aligned; prefetch, concurrency and timeouts provisional until P9.4e).
- [ ] Confirm P9.3a OQ-3 (30 s fixed retry delay) with the P9.3a owner and confirm `finance-messaging-gateway` with P9.3c / P9.2b1 (OQ-5). Phase D still waits on the merged implementations.
- [x] Reconcile the zero-reactor-dependency decision in specification D1, D2 and Phase A below.
- [x] Commit and push the approved specification and plan to `task/p9.6-finance-gateways` before dependent implementation.
- [x] Record the final approved H0 baseline commit (`29e0a76c`).

## Verification strategy

- Phases A–C need no RabbitMQ, PostgreSQL or deployed services: `./mvnw -pl hosts/finance-messaging-gateway -am -Punit-tests verify`. Phase B additionally runs the CLI against a local P9.6a (after P9.6a Phase B) with mock shards.
- Phase D needs a real RabbitMQ broker with the P9.3a topology.
- Java code uses explicit local and loop variable types (no `var`).
- Each phase ends with `python3 scripts/ci/check-source-encoding.py`, `python3 scripts/ci/check-script-modes.py`, `git diff --check`, a self-review against the specification and the [review checklist](../../../../.agents/skills/engineering-quality/references/review-checklist.md), and a human review of the increment. If `python3` is unavailable in the local sandbox, check UTF-8/LF/no-BOM directly and record the script check as pending CI/host verification.

## Phase A - Module, decoder and delivery core

**Covers:** D1–D5, D8; INV-1–INV-5; P96B-T01–T06.

- [x] Add `hosts/finance-messaging-gateway` to the reactor with Spring Boot WebMVC (for the management port), Actuator and Jackson. `spring-boot-starter-amqp` follows in Phase D.
- [x] Implement the canonical RFC 9562 UUIDv7 check locally inside `hosts/finance-messaging-gateway` (matching P9.6a's rule, with no dependency on `shared`).
- [x] `IncomingGroupMessage`, the three fact commands and `StrictGroupFactDecoder` per D2.
- [x] `ServiceCredentialProvider` port and `FinanceProjectionHttpClient` over the JDK `HttpClient`: bounded timeouts, no retries, one target URL, strict correlation.
- [x] `ProjectionDeliveryService` with the D5 classification.
- [x] Unit and mock-HTTP component tests P96B-T01–T06.

**Gate:** Tests pass offline; the module has no partition logic, circuit breaker or business module dependency. *(Verified 2026-12-25: `hosts/finance-messaging-gateway` `-Punit-tests -DtestParallelism=2 clean verify` passed 37/37 offline tests with zero deprecation warnings and zero `var` usages; `BOOT-INF/lib/` contains 42 JARs with zero `sharewise-*`, security/OAuth, database/JPA/jOOQ/JDBC, Modulith, AMQP, Spring Cloud or Resilience4j dependencies.)*

## Phase B - CLI simulator

**Covers:** D6; INV-6; P96B-T07.

- [x] CLI runner in test sources only, reading JSON-lines AMQP message representations, with `--target-url`, `--concurrency` and `--fail-on-non-ack`.
- [x] Sample JSON-lines fixtures for all three types and usage notes in the test resources.
- [x] P96B-T07 against a local P9.6a with mock shards A (healthy) and B (failing).

**Gate:** `CLI → P9.6b → P9.6a → mock shards` shows continuous A acknowledgments while B fails fast with retries. *(Verified 2026-12-25: `hosts/finance-messaging-gateway` `-Punit-tests -DtestParallelism=2 clean verify` passed 42/42 offline tests incl. `GroupFactCliSimulatorTests` (4/4) and `P96bRoutingGatewayIntegrationTests` (1/1, launching the packaged P9.6a JAR: 20/20 shard A ACK, 20/20 shard B RETRY with breaker opening after 4 upstream `503`s and failing fast with `finance_shard_unavailable`). Production JAR contains zero simulator classes or fixtures.)*

## Phase C - TLS, observability and packaging (H1)

**Covers:** D8; INV-6; P96B-T09.

- [x] SSL bundle for outbound HTTPS; management port with probes and bounded metrics; redaction.
- [x] Reproducible Dockerfile without the simulator, stubs or secrets; production startup fails without a configured credential provider when authentication is enabled. *(Built `sharewise-finance-messaging-gateway:p96b-check` on 2026-12-25: `368.9 MB`, `openjdk 25.0.5.1+2-1~deb13u1-Debian`, user `10001:10001`, port `8081`, `/app/app.jar` only (`22.4 MB`), `0` forbidden JARs, `0` simulator/stub hits, exits `1` fail-closed without a `ServiceCredentialProvider` bean when `auth-enabled=true`.)*
- [x] **H1:** Human reviews Phases A–C before the external integrations. *(Approved 2026-12-25 after review against D1–D8, INV-1–INV-6, P96B-T01–T07/T09 and the engineering review checklist: zero Critical/High/Medium findings; 2 Low non-blocking notes — `GroupFactCliSimulator.copyValue` `VALUE_NUMBER_INT` overflow handling inside object envelopes, and confirming P9.2b1 signer exception handling in Phase D.)*

**Gate:** Phases A–C verified offline; packaging and redaction checks pass. *(Verified 2026-12-25: full 11-module reactor `-Punit-tests -DtestParallelism=2 clean verify` passed **1,049/1,049** tests incl. `sharewise-modulith` 486/486, `sharewise-finance-routing-gateway` 65/65, and `sharewise-finance-messaging-gateway` 44/44 incl. `P96B-T07` and `P96B-T09`; Dockerfile built and fail-closed startup verified; encoding 1,571 tracked files and 46 scripts clean.)*

## Phase D - RabbitMQ, P9.3c and P9.2b1 integration

**Prerequisites:** P9.3a topology and answers to OQ-1/OQ-2, P9.3c routes (OQ-3), P9.2b1 signer (OQ-5).

P9.3c owns the joint integration (its D6) and implements this phase on `task/p9.3c-broker-integration`, with the agreement of the P9.6b owner (2026-12-31). P9.3c OQ-5 replaces the first H0 decision: the gateway depends on `shared` for the signer and the P9.2b6 client.

- [x] Align the decoder with P9.3a's message properties and the HTTP client with P9.3c's contract; replace the stub with the P9.2b1 signer and the P9.2b6 client.
- [x] Spring AMQP listener per D7: manual acknowledgment, bounded prefetch and concurrency, P9.3a's retry and dead-letter mechanism, startup queue check, and AMQPS with verified certificate chain and host name. A complete AMQPS session awaits a broker with a TLS listener.
- [x] P96B-T08 against real RabbitMQ, first targeting the modulith, then P9.6a by configuration only. *(Verified 2027-01-02 on `task/p9.6b-p9.3c-integration` against live `rabbitmq:4.2-management` and `postgres:18`: `FinanceMessagingGatewayE2E` **9/9** in 91.75 s covering modulith convergence, `NO_OP` after lost response, unavailable-group retry without blocking others, dead-letter confirmation with `user_id` → `x-original-user-id` and retry on failed transfer, unusual broker properties, image hygiene, reconnect and dual-path convergence; `FinanceMessagingGatewayRoutingE2E` **1/1** in 14.64 s covering `RabbitMQ → P9.6b → P9.6a internal HTTPS → mock shards A & B` with shard A acknowledging while shard B fails with `503`, retries and recovers after restoration. Production code in P9.6b unchanged between both targets.)*
- [ ] Refresh and revalidate the offline Maven handoff for the new descriptors (maintainer workflow). *(CI report collection confirmed 2027-01-02: `.gitlab-ci.yml` includes `src/backend/sharewise/**/pom.xml` in the cache key and collects `src/backend/sharewise/**/target/surefire-reports/TEST-*.xml` and `failsafe-reports/TEST-*.xml`.)*

**Gate:** P96B-T08 passes; no loss window, immediate requeue loop or automatic abandonment. *(Verified 2027-01-02; H1 Low note 1 also resolved in `GroupFactCliSimulator.copyValue` with `generator.writeNumber(parser.getString())` and regression test — `sharewise-finance-messaging-gateway` **99/99** unit/component tests green incl. `GroupFactCliSimulatorTests` **5/5**, `GroupFactConsumerTests` **12/12**, `BrokerTlsTests` **1/1**, `P96bRoutingGatewayIntegrationTests` **1/1**.)*

**Cross-branch status check (2027-01-02, read-only against `origin/task/p9.3c-broker-integration` at `19a3009d`):** That branch merges `task/p9.6-finance-gateways` at `7a200caf` (`ede1746d`) and implements the first two Phase D items: P9.3a/P9.3c alignment with the P9.2b1 signer and P9.2b6 `InterServiceHttpClient`, plus the Spring AMQP listener (`GroupFactConsumer`, `GroupFactConsumerConfiguration`, `GroupFactListenerContainer`, `GroupFactPropertiesConverter`) and `BrokerTlsTests`. Both H1 Low notes are now resolved (note 2 by P9.2b6/`GroupFactConsumer.onMessage`; note 1 in `GroupFactCliSimulator.copyValue` on `task/p9.6b-p9.3c-integration`). Remaining for P9.6b: offline Maven handoff refresh (maintainer workflow) and Phase E / H2.

## Phase E - Documentation and final review (H2)

- [x] After aggregate acceptance, reconcile steady-state documentation (`docs/architecture.md`, `docs/architecture/messaging.md`, `deploy/README.md`) following the [documentation skill](../../../../.agents/skills/documentation/SKILL.md). *(Reconciled 2027-01-02: `docs/architecture.md` already matches implemented composition; `docs/architecture/messaging.md` now includes `FinanceMessagingGatewayRoutingE2E` in its verification suites; `deploy/README.md` distinguishes the locally deployed `finance-messaging-gateway` from the not-yet-wired `finance-routing-gateway`, staging/production and the paired CI release descriptor.)*
- [ ] **H2:** Independent review, local smoke once the broker-backed topology is deployed, manual acceptance and merge authorization. Mark P9.6b in the backlog only after acceptance.

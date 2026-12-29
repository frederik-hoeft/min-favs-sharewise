# P9.3a/b - Implementation plan

**Status:** Proposed for human review (H0). **Contract:** [Specification](specification.md). **Workflow:** [AI development workflow](../../../development/ai-development-workflow.md), human-gated.

Implement on `task/p9.3ab-broker-integration`, branched from `main` after the specification merge. Each phase produces one focused commit, reviewed by the maintainer before the next phase starts. Autonomous execution is not authorized.

## How to execute a phase

Before editing, read [AGENTS.md](../../../../AGENTS.md), the [engineering quality](../../../../.agents/skills/engineering-quality/SKILL.md) and [autonomous review](../../../../.agents/skills/autonomous-review/SKILL.md) skills, and the [documentation](../../../../.agents/skills/documentation/SKILL.md) skill for any documentation change. The specification is the authoritative contract; a change to a decision returns to the specification before dependent work continues.

Select tests by the boundary a change can break, following the [backend test guide](../../../development/tests.md). Unit tests run in their owning artifact; E2E suites with PostgreSQL and RabbitMQ run from the reactor root with `-Dit.test`. Each phase report lists the covered decisions and test cases, the exact commands and outcomes, a self-review record and any unavailable checks.

## H0 - Specification and plan approval

- [x] Specification proposed and approved by the maintainer (MR !82).
- [ ] Maintainer approves this plan.
- [ ] Share the D2 wire contract and D3 queue names with P9.6b (Daniel) and P9.3c (Dennis); both may build against them before Phase C lands.

## Phase A - Wire contract and codecs

**Covers:** D2; P93A-T14. **Prerequisites:** H0. No broker needed.

- [x] Add one explicit codec per logical type next to the records in `iam-client` and `groups-client`: encode to the D2 body and properties, decode strictly (closed field set, canonical UUIDs, lossless 64-bit `membershipRevision` in `[1, 2^63-1]`, ISO-8601 `occurredAt`, 4 KiB limit, `message_id` equals `eventId`, no `__TypeId__`). Reuse the existing strict JSON support rather than a second mechanism.
- [x] Add the shared golden test vectors (valid and invalid messages as JSON files) under a test resource location that P9.6b can reuse.
- [x] Unit tests: round trip for all four types, every invalid vector rejected, `2^63-1` preserved.

**Gate:** Focused Unit tests in `iam-client` and `groups-client`; `ApplicationModuleStructureTests`. Maintainer review.

Suggested commit: `P9.3a-A: Add versioned wire codecs and golden vectors for integration facts`

## Phase B - Broker topology, identities and readiness check

**Covers:** D3, D4, D5; P93A-T07, T09, T11, T12, T13. **Prerequisites:** Phase A.

- [x] Add `deploy/rabbitmq/topology.json` with vhost, exchanges, quorum queues, bindings (including `sharewise.redeliver` → `S`), identities, permissions and topic permissions exactly as in D3/D4.
- [x] Add `deploy/rabbitmq/broker.py` with `apply` (passwords from secret files), `check` (fails on any missing binding, even if another queue matches) and `replay` (one-off operator shovel with `ack-mode=on-confirm`), and its source-level tests.
- [x] Add RabbitMQ 4 with the shovel plugins to the dev container and as a CI service of the PostgreSQL test jobs.
- [x] Add the `RabbitTestBroker` fixture to `test-support`: one disposable vhost per test with the production topology file.
- [x] E2E tests for T07, T11, T12, T13 (`BrokerTopologyE2E`); T09 as `broker.py check` tests.
- Moved to Phase C, where the backend first connects to the broker: RabbitMQ in the k3d base and Compose rehearsal stack with the check as a deployment step (D5, D7; in k3d replaced by the declarative rework in C2), and the broker restart check T06 as part of the k3d smoke.

**Gate (passed):** `BrokerTopologyE2E`; `python3 -m unittest tests.test_rabbitmq_broker`; `ApplicationModuleStructureTests`; `git diff --check`. Maintainer review.

Suggested commit: `P9.3a-B: Provision RabbitMQ topology, broker identities and readiness check`

## Phase C - Confirm-aware externalization and publication gate

**Covers:** D1; P93A-T01 to T05, T10; resolves OQ-1 and OQ-4. **Prerequisites:** Phase B.

- [x] Verify in the Spring Modulith 2.2 sources that a failed future leaves the publication failed and resubmittable, and on which thread the externalizer runs (OQ-1, OQ-4).
- [x] Add the host module `brokerpublication`: the registry-backed `BrokerFactExternalizer` with the non-blocking `ConfirmingFactTransport` (per-producer `CachingConnectionFactory`, correlated confirms, returns, mandatory routing, D2 properties via the Phase A codecs), selection and routing of the four facts, and the `PublicationGate`. Active only with `sharewise.messaging.broker.enabled=true`; composed through `BrokerPublicationCompositionConfiguration`.
- [x] Give externalized publications their own resubmission budget in the shared recovery configuration; the local resubmitter skips them.
- [x] Unit tests for the transport and the budgets; E2E tests for T01 to T05 and T10 (`BrokerPublicationE2E`, `UserRegisteredBrokerPublicationE2E`). T03 revokes the publisher's write permission instead of stopping the shared broker.
- [ ] Phase C2: RabbitMQ for every environment as the infrastructure component `cluster/components/broker`. Done: component, local and disposable k3d support (`deploy/k3d/brokerstate.py`), digest pins, deployed smoke green (28.12., before the declarative rework). Declarative rework (D5/D7): the RabbitMQ pod renders the definitions (`broker.py render`) and imports them on boot; the backend has no init container.
  - Runtime checks in k3d (not executable in the authoring environment, so open until run):
    - [x] Fresh namespace: `rabbitmq-0` Ready, `rabbitmqctl list_users` shows exactly the administrator and the six identities (no `guest`), `list_queues -p sharewise` the six queues, `list_bindings -p sharewise` the ten bindings.
    - [ ] A broken definitions file stops the broker's boot (the pod never becomes Ready).
    - [x] Registration and group creation: `groups.iam-user-projection` drains to 0, `finance.group-projection` grows by 2 per new group.
    - [x] T06: restarting `rabbitmq-0` keeps the messages and the backend publishes again afterwards.
    - [x] Identity regeneration: deleting `sharewise-broker-identities` and running `k3d.sh up` restarts broker and backend, and publication continues.
    - [ ] `test-k3d.sh` green.
  - [ ] The encrypted broker Secrets in staging (infrastructure MR, before merge).
- [x] T08 (two concurrent relays) with two application contexts on one database: `BrokerPublicationE2E.concurrentRelaysDeliverEveryOutstandingFactWithoutLosingAny` (`IntegrationTestContext.startPeer`); both instances relay confirmed facts, nothing is lost or left outstanding.

**Gate:** `BrokerPublicationE2E`, `UserRegisteredBrokerPublicationE2E`, `BrokerTopologyE2E`; `ConfirmingFactTransportTests`, `ExternalizedPublicationResubmitterTests`, `FailedPublicationResubmitterTests`, `ApplicationModuleStructureTests`; existing delivery suites unchanged. Maintainer review. **After this phase, P9.6b and P9.3c can verify against real broker publication.**

Suggested commit: `P9.3a-C: Externalize integration facts with confirmed routing and a publication gate`

## Phase D - Groups broker consumer (overlap)

**Covers:** D6 steps 1 and 2; P93B-T01 to T07. **Prerequisites:** Phase C. Implemented on `task/p9.3b-groups-broker-consumer` after !86.

- [x] Add `IamUserBrokerConsumer` in `groups.internal.events` with its own `ConnectionFactory`, manual ack, prefetch 10 and one consumer, and the configuration switch `sharewise.groups.iam-user-projection.local-listener.enabled` for `IamUserEventListener` (enabled by default).
- [x] Map outcomes as in D6: ack after `project` returns, confirmed dead-letter transfer on a separate channel (dropping `user_id`, adding `x-original-user-id`), `nack(requeue=false)` otherwise.
- [x] Unit tests for every outcome (`IamUserBrokerConsumerTests`: failing projection for T04, unconfirmed, returned and timed-out transfers, Java type header, unexpected errors); E2E tests for T01, T02, T05 and T06 (`IamUserBrokerConsumerE2E`) with exact queue depths after the consumer stopped. The switch `sharewise.groups.iam-user-projection.broker-consumer.enabled` (default `true`) lets a host publish without consuming. T03 (lost ack) is a redelivery of a committed fact, covered by the duplicate case T02; T07 runs the existing `GroupReconciliationE2E` with the broker path inactive by default.
- [ ] Deployed smoke on k3d with the local listener disabled (after Phase C2).

**Gate:** `IamUserBrokerConsumerE2E`, `IamUserProjectionE2E`, `GroupReconciliationE2E`, `BrokerPublicationE2E`; `IamUserBrokerConsumerTests`, `ApplicationModuleStructureTests`. Maintainer review.

Suggested commit: `P9.3b-D: Consume IAM registration facts from RabbitMQ in Group Management`

## Phase E - Local listener retirement and documentation

**Covers:** D6 steps 3 to 5; P93B-T08; INV-8. **Prerequisites:** Phase D verified on k3d.

- [ ] Release with `IamUserEventListener` disabled by configuration; run the drain check from the runbook until no incomplete `groups.iam-user-projection.v1` row remains.
- [ ] Delete `IamUserEventListener` and the tests that are now obsolete; keep the broker path.
- [x] Reconcile documentation: messaging architecture (broker path and operations table with drain check and replay), stack messaging status, test guide (broker setup).
- [ ] Mark P9.3a and P9.3b complete in the backlog.

**Gate:** Full backend suite; Compose rehearsal and k3d smoke; `git grep` for the retired listener ID; maintainer acceptance.

Suggested commit: `P9.3b-E: Retire the local IAM user listener and document the broker path`

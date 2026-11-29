# P3.2b - Durable Group → Finance membership delivery: implementation plan

**Status:** Approved; implementation in progress. Follows the approved [specification](specification.md). Checkboxes denote verified and human-approved work, not merely written code. Follow the [AI development workflow](../../../development/ai-development-workflow.md) in its default human-gated form; no autonomous execution is authorized.

## Baseline and prerequisites

- [x] Maintainer approves the specification.
- [x] Maintainer approves this plan.
- [x] P2.4a is merged into `main` (`3a0a1bc`). Before that, the maintainer merged `origin/task/p2.4a-iam-user-events` into this branch (`620e97b`) so implementation could proceed. Its registry migration, recovery configuration, `ContributingOperationDispatcher` usage and `FailedEventPublications` test patterns are prerequisites for Phases C–E.
- [x] Create `task/p3.2b-membership-delivery` from `main` at `6296c31` (P3.2a merged) and commit the approved specification and the draft plan for review.
- [x] After plan approval and the P2.4a merge, update the branch from `main`, commit the approved plan and push before implementation begins. `main` was merged at `3a0a1bc` (P2.4a, P2.2f, P2.5) in `223a82c`, followed by the migration renumbering (see findings), both reviewed by the maintainer (2026-11-28) and pushed. `main` was merged again at `5321c57` (P2.2e, 2026-11-29); it is pushed and reviewed by the maintainer (2026-11-29). `main` was merged a third time at `902e6fe` (P4.4a/b, 2026-11-29); maintainer review is pending.
- [x] Run the unchanged Unit, Integration and E2E suites on the branch baseline and record the results, so later failures are not confused with pre-existing ones. Not run; closed as not needed by maintainer decision (2026-11-29), because the full suites on the branch are green and leave no failures to compare.

The agent works in the connected devcontainer, where Maven and the `postgres` service are available. It runs the Unit, Integration and E2E suites and the jOOQ generation profile itself. No POM change or new framework is needed, so the offline dependency handoff is unaffected. New Flyway versions are timestamped after the latest migration on `main` (after P2.4a's `V202611281010`, as renumbered when P2.4a merged). Each phase ends with one focused change set staged for human review before it is committed. The human runs the Compose deployment smoke and the manual acceptance.

```mermaid
flowchart LR
    A["A: Group revision"] --> B["B: Event contracts + Group publication"]
    B --> C["C: Finance listeners + end-to-end delivery"]
    C --> D["D: Delivery-guarantee E2Es"]
    C --> E["E: Backfill migration"]
    D --> F["F: Aggregate acceptance"]
    E --> F
    F --> G["G: Documentation"]
    G --> H["H: Independent review + merge"]
```

## Phase A - Group membership revision

Adds the source revision and its single write path, without events. Covers DLV-R01–R03.

- [x] Add a Group migration `groups/V<timestamp>__groups_membership_revision.sql`: create the domain `groups.bignatural1` (`bigint`, `CHECK (VALUE > 0)`) with the same `REVOKE`/`GRANT USAGE` pattern as `groups.natural1`, and add `groups.groups.membership_revision groups.bignatural1 NOT NULL DEFAULT 1`. Existing rows receive 1.
- [x] Regenerate the Group jOOQ metadata with `generate@groups` against the migrated devcontainer database, following the [development guide](../../../development.md#database). Commit only the generated diff for `groups`; never edit generated sources by hand.
- [x] Change `GroupMembershipPort.addMember` and `removeMember` to advance the revision and return the new value: after the existing row-count-checked insert or delete, `UPDATE groups.groups SET membership_revision = membership_revision + 1 WHERE id = :group RETURNING membership_revision`, requiring exactly one row. Document on the port that the revision is advanced only here and that the caller holds the group row lock.
- [x] Return the creation revision from `GroupCreationPort.createWithAdministrator` via `RETURNING membership_revision` (not a hard-coded 1), carried in an internal creation result so services can publish it in Phase B. `GroupDetails` and HTTP responses stay unchanged.
- [x] Integration tests in `GroupPersistenceIT` (or a focused new IT): creation returns 1; add and remove each return the previous value plus one; set role leaves it unchanged; the domain rejects 0.
- [x] E2E DLV-T05 in `GroupMembershipE2E`: the committed sequence create → join → leave → set role → `ALREADY_MEMBER` → rejected removal yields 1, 2, 3, 3, 3, 3. Add a concurrent-join case to the existing Group concurrency fixtures: two redemptions for one group commit distinct revisions 2 and 3. The implemented sequence promotes before leaving and yields 1, 2, 2, 3, 3, 3 (see findings).
- [x] Run the Unit, Integration and E2E suites and `git diff --check`; stage for review. Focused runs passed and `git diff --check` is clean; the full suites were completed later. The full suites passed in CI on `b5ae856` (16 workers).

**Suggested commit:** `P3.2b-A: Advance a Group membership source revision with each membership change`

**Gate A:** Human reviews the migration, generated diff, port contract and revision SQL; all three suites pass.

## Phase B - Event contracts and Group publication

Publishes the facts inside the Group segments. With no listener registered yet, publication creates no registry rows; the state is buildable and inert. Covers DLV-R04–R07 at Unit level.

- [x] Create package `de.hsh.favs.sharewise.groups.events` with `@NamedInterface("events")` and the records `GroupCreatedV1`, `GroupMemberAddedV1` and `GroupMemberRemovedV1` as specified: compact constructors reject nulls and nonpositive revisions; Javadoc states that class names are persisted in the registry and that the type is the resulting state.
- [x] Add a Group-internal port `GroupEventPublisher` (`groupCreated(groupId)`, `memberAdded(groupId, userId, revision)`, `memberRemoved(groupId, userId, revision)`) and its adapter `SpringGroupEventPublisher` in `groups.internal.events` over `ApplicationEventPublisher`. The adapter generates `eventId` once per fact and sets `occurredAt` from the application clock.
- [x] Publish from the services, inside their existing segment and after the last write of the successful path: `GroupCreationService` publishes the created fact and the creator's added fact with the returned revision; `GroupInvitationService.redeemLocked` publishes an added fact only for `JOINED`, after consuming the invitation; `GroupMembershipService.remove` publishes a removed fact with `member.userId()` and the returned revision. `setRole` and every failure path publish nothing.
- [x] Unit tests DLV-T01 (record validation) and DLV-T02 (services with fake ports and a recording publisher: exactly the facts of the specification's operation table, none on other paths). Update existing service unit tests and test wiring for the new constructor dependency.
- [x] Run the Unit and Integration suites and the Group E2E tests and `git diff --check`; stage for review. Focused Unit tests and the Group service E2Es passed and `git diff --check` is clean; the full suites were completed later. The full suites passed in CI on `b5ae856` (16 workers).

**Suggested commit:** `P3.2b-B: Publish Group creation and membership facts`

**Gate B:** Human reviews the event contracts, which become a persisted format, and the publication points in each service.

## Phase C - Finance listeners and end-to-end delivery

Registers the real consumer and proves the main producer-to-consumer paths. Covers DLV-R08–R10, R13, R14, R16.

- [x] Add `groups::events` and `shared::di` to Finance's `allowedDependencies`.
- [x] Add `finance.internal.events.GroupEventListener` with three `@Async @TransactionalEventListener` handlers and the listener IDs `finance.group-activation.v1`, `finance.membership-added.v1` and `finance.membership-removed.v1`, each dispatching one `FinanceProjectionService` operation through an event-side `ContributingOperationDispatcher` without contributors, exactly as P2.4a's Group listener does. Map each event to its command, log the outcome at debug level with event ID, type and group ID, and let exceptions propagate. Javadoc records the persisted listener IDs and the drain-before-rename rule.
- [x] Unit tests DLV-T03 (mapping, single dispatch, outcome and exception propagation with a recording dispatcher) and DLV-T04 (existing Modulith verification passes with the new named interface and dependencies; add a fixture assertion if the existing structure tests do not already cover the new edge).
- [x] Add shared Finance delivery E2E support: bounded polling for Finance rows and for the publication count per listener ID, and inspection of stored listener IDs and serialized payloads. Extend existing Finance or messaging test support rather than copying P2.4a's private helpers.
- [x] E2E DLV-T09 and DLV-T10 in a new `GroupFinanceDeliveryE2E`: create, join, leave and rejoin through the Group services; assert Finance state and completed publications.
- [x] E2E DLV-T06 and DLV-T08: hold delivery by revoking the Finance privileges needed by the listener in the test's database, so committed publications remain observable as `FAILED` rows; assert the two creation publications, their listener IDs and payload fields. For the rollback half, inject a failure after publication and before the physical commit, reusing the technique of P2.4a's `UserRegisteredPublicationE2E`; assert no group, owner or publication.
- [x] E2E DLV-T07: extend the Phase A concurrent-join case to wait for delivery and assert both joiners' actors at the revisions committed with their membership rows.
- [x] Make existing E2E tests robust to asynchronous Finance writes. Every committed group creation or membership change now triggers listeners after the test's transaction. Run the full E2E suite, including at the CI worker count, and fix any cleanup or assertion race in shared test support, not with sleeps or by disabling listeners. Every Group-mutating E2E and all Finance E2Es pass at 16 workers without changes; the shutdown race found there is follow-up P2.4d. The full E2E suite passed in CI on `b5ae856` (16 workers).
- [x] Run the Unit, Integration and E2E suites, the E2E suite with `-DtestParallelism=16` and `git diff --check`; stage for review. Focused runs passed and `git diff --check` is clean; the full suites were completed later. The full suites passed in CI on `b5ae856` (16 workers).

**Suggested commit:** `P3.2b-C: Deliver Group membership facts to the Finance projection`

**Gate C:** Human reviews the listener, module dependency change, test support and end-to-end evidence.

## Phase D - Delivery-guarantee E2Es

Test-only phase proving ordering, idempotency and failure semantics through the real registry. Covers DLV-R10–R12.

- [x] Add a test-only fixture publisher that publishes Group event records inside a `Transactions` segment of the E2E context, without a production entry point. `TestEventPublisher` in shared test support accepts any event record (maintainer decision).
- [x] DLV-T11: the three delivery orders, each fact in its own committed producer segment with completion awaited before the next.
- [x] DLV-T12 and DLV-T13: identical redelivery (same event ID), stale revision, repeated creation and an unknown-member removal. Assert the outcomes through Finance state, unchanged `updated_at`, and deleted publications.
- [x] DLV-T14: consumer failure through a revoked `INSERT` on `finance.actors`, a Group join that still succeeds, a retained `FAILED` publication, then restored privilege, `FailedEventPublications.resubmit(...)` and completion.
- [x] DLV-T15: same-revision contradiction. The second publication remains incomplete across at least two resubmissions, and the actor is unchanged.
- [x] DLV-T16: completion failure through a revoked `DELETE` on `messaging.event_publication` after the Finance commit, then restored privilege and resubmission. Finance state is applied once and the publication is deleted.
- [x] Run each new test five consecutive times and the full E2E suite at the CI worker count; `git diff --check`; stage for review. The eight new tests passed five consecutive runs at 16 workers and `git diff --check` is clean; at the maintainer's request, the full suites run once at the end of the task.

**Suggested commit:** `P3.2b-D: Verify ordering, redelivery and recovery of membership delivery`

**Gate D:** Human reviews fault-injection techniques and evidence; no test is skipped, weakened or timing-dependent.

## Phase E - Backfill migration

Can be reviewed independently of Phase D. Covers DLV-R15.

- [x] Add `platform/V<timestamp>__platform_bootstrap_finance_from_groups.sql` with the specification's two `INSERT … SELECT … ON CONFLICT DO NOTHING` statements, ordered after the Group revision migration. A header comment states the stop → migrate → start precondition and that it is a one-time deployment initialization.
- [x] E2E DLV-T17, following the pattern of P2.4a's bootstrap test in `GroupMigrationE2E`: migrate to the version before the backfill, seed groups with several members, apply the remaining migrations, execute the statements again as the migrator, then join a new member through Group and await delivery. Split into a staged migration test and a delivery test (see findings).
- [x] Check `BaselineMigrationE2E` and other migration-sequence tests for expectations that the new migrations change.
- [x] Run the Unit, Integration and E2E suites and `git diff --check`; stage for review. The migration-upgrade and backfill tests passed (18 tests) and `git diff --check` is clean; at the maintainer's request, the full suites run once at the end of the task.

**Suggested commit:** `P3.2b-E: Initialize the Finance projection for pre-existing Groups`

**Gate E:** Human reviews the migration SQL and its ordering.

## Phase F - Aggregate implementation acceptance

- [x] Agent self-review of the complete branch against the specification and the [review checklist](../../../../.agents/skills/engineering-quality/references/review-checklist.md); record findings and resolutions below.
- [x] Human runs `cd deploy && ./scripts/test-compose.sh` on the integrated revision and records the result.
- [x] Human performs manual acceptance DLV-T18 on the local Compose stack, including the stop → migrate → start upgrade of a database with pre-existing groups, and records the tested revision and observations below.
- [x] CI pipeline green for the pushed revision, including `verify-backend-jooq-codegen`.
- [x] Accepted findings are fixed in focused follow-up commits with affected checks rerun. Smoke, DLV-T18 and CI produced no findings.

**Gate F:** Human accepts the implementation behavior before documentation is reconciled. The maintainer authorized Phase G to start before the human Gate F items complete (2026-11-26); behavior changes from those items require Phase G to be revisited.

## Phase G - Steady-state documentation

- [x] Reconcile the documents listed in the specification's [documentation reconciliation](specification.md#documentation-reconciliation): messaging implemented configuration (Group events, Finance listener IDs, contradiction resolution procedure), persistence architecture (Group revision, Finance consumer wiring, backfill), architecture overview module dependencies, Phase 2 foundation Group schema reference, Phase 3 foundation status, development guide (stop → migrate → start, inspecting the Finance projection), the recovery delay of a lost completion (Phase D finding) and backlog (P2.4b, P2.4c, P3.2b).
- [x] Resolve the specification's open question on the yEd ERD: update the diagram, or record that the maintainer updates it separately. The diagram already shows the column since P3.0; only the Phase 3 foundation's statement was corrected (see findings).
- [x] Search the documentation for statements that Group publishes no events, that Finance has no listener, or that the membership revision is a future requirement. Verify relative links and `git diff --check`; stage for review.

**Suggested commit:** `P3.2b-G: Document Group → Finance membership delivery`

**Gate G:** Human approves the documentation change.

## Phase H - Independent review and merge

- [ ] Independent agent review of the complete MR against the specification; findings and resolutions are recorded below, with affected scenarios re-verified.
- [ ] Final commit marking P2.4b, P2.4c and P3.2b complete in the backlog.
- [ ] Human merge authorization.

## Self-review and review findings

| Phase | Finding | Resolution |
| --- | --- | --- |
| A | In the order create → join → leave → set role, only the creator remains when the role change runs, so it cannot write. | DLV-T05 promotes the joiner before they leave: create → join → set role → leave → `ALREADY_MEMBER` → rejected removal yields 1, 2, 2, 3, 3, 3. Accepted by the maintainer. |
| A | The concurrent-join E2E cannot attribute revisions 2 and 3 to individual joiners before events exist. | Phase A asserts both joins and final revision 3; DLV-T07 in Phase C asserts the per-joiner revisions through delivery. Accepted by the maintainer. |
| C | `ConflictingMembershipFactException` has a package-private constructor, so the listener unit test cannot construct it. | DLV-T03 proves unchanged propagation with ordinary exceptions for all three handlers; the real contradiction path through the registry is DLV-T15 (Phase D). |
| C | Four E2E classes carried identical private polling loops, and two read the registry by hand. | Added `Eventually`, `EventPublications` and `CommitFailures` to shared test support and moved the P2.4a tests onto them; `GroupDeliveryFixture` observes Finance delivery for producer-side tests. |
| C | With live listeners, an E2E that ends right after a Group mutation can close its context while a Finance delivery is in flight; the delivery then fails with `EntityManagerFactory is closed` or `Socket closed`. Tests stay green because the fixture drops its database `WITH (FORCE)`, but the same ordering contradicts the `application.properties` note that shutdown waits for in-flight deliveries (inherited from P2.4a). | Maintainer decision: the production fix is follow-up P2.4d in the backlog; Phase C corrects the `application.properties` comment and the messaging configuration reference to state the actual shutdown behavior. Delivery stays at-least-once: an interrupted publication is republished on restart. |
| C | The full E2E suite was not run during Phase C, at the maintainer's request to limit test runs. | Ran every E2E class that mutates Groups, plus all Finance E2Es, at `-DtestParallelism=16`, and the messaging and IAM delivery E2Es serially. The full suites remain a Gate C prerequisite. |
| D | Spring Modulith completes a publication outside the listener's failure handling. A completion `DELETE` that fails after the Finance commit therefore leaves the publication `PROCESSING`, not `FAILED`, until the staleness monitor moves it after `staleness.processing` (10 minutes in production); only then can resubmission redeliver it. | Behavior as documented in the messaging configuration; no production change. DLV-T16 shortens only the processing staleness and its check interval in its own context, and recovers through the production staleness → resubmission path. Maintainer decision: accepted as configured; Phase G states the delay explicitly in the messaging documentation. |
| D | Self-review: DLV-T16 could pass without exercising a lost completion if the test restored `DELETE` before the listener thread attempted completion. | The test waits until the listener executor is idle (shared `AsyncDeliveries`), then asserts that the publication is still retained before restoring the privilege. |
| D | Self-review: expected actor lists were sorted with `UUID.compareTo`, which orders signed longs, unlike PostgreSQL's `uuid` order. | Expected actors are listed in the database's order, with fixed user IDs chosen accordingly, as in Phase C. |
| E | `IntegrationTestContext` migrates to the latest version before a test can seed data, so one test cannot both stop Flyway before the backfill and join a member through a live context. | DLV-T17 is split. `GroupMigrationE2E` migrates in stages over seeded groups and re-executes the script. `GroupFinanceDeliveryE2E` seeds a group by SQL, which publishes nothing, executes the script as the migrator and joins a member through the Group services, as P2.4a's IAM bootstrap test does. Script execution is shared in `MigrationScripts`, which the IAM test also uses. |
| E | Migration-sequence tests checked: `GroupMigrationE2E` pins only the historical baseline, `GroupInvitationSchemaE2E` and `FinanceSchemaE2E` target historical versions, and `BaselineMigrationE2E` checks schema ownership and cross-schema foreign keys, which the backfill does not add. Upgrade tests that seed groups now also receive Finance rows, which none of them asserts against. | No expectation changes; all of them pass with the backfill. |
| F | Branch self-review against the specification and the review checklist: every DLV requirement maps to a passing test (R01 T05 and the column migration test; R02/R05 T02, T05, T10; R03 T07; R04/R06/R13 T06; R07 T01, T08; R08 T14; R09 T03; R10 T09–T15; R11 T12, T16; R12 T07, T11; R14 T04; R15 T17; R16 T09). The only writes of `group_members` are creation, add, remove and role change; add and remove advance the revision, and no JPA entity maps Group or Finance tables. Removal publishes the user ID read from the locked target; joins publish only for `JOINED`, after the invitation is consumed. | No substantive defect found. |
| F | `SpringGroupEventPublisher` sets `occurredAt` from `Clock.systemUTC()`, not an injected application clock as Phase B describes. ShareWise has no shared clock bean; IAM's clock is module-private, and the messaging resubmitter uses the same system-clock pattern with a test constructor. | No change: `occurredAt` is metadata only and is never used for ordering. |
| F | A same-revision contradiction is logged at `ERROR` with a stack trace by the async exception handler on every attempt, at most every 30 minutes after backoff. | Intended fail-closed visibility (specification risk "Contradiction loops"); Phase G documents the operator procedure. |
| F | Prerequisites still open: P2.4a is not on the local `origin/main` ref, the branch has not been updated from `main`, and the baseline suites are not recorded. | P2.4a merged and the branch was updated from `main` (see the merge findings). The baseline suites are human gate items, alongside the deployment smoke, DLV-T18, CI and the full suites. |
| G | Specification open question on the yEd ERD: the authoritative diagram (`docs/assets/src/er-data-model.graphml` and its SVG) has shown `groups.groups.membership_revision: bignatural1 = 1`, with a note that it is incremented on every member insert and delete, since P3.0 (`c869744`). Only the Phase 3 foundation's sentence that the asset does not yet show it was stale. | No diagram change needed; the foundation sentence is corrected. |
| G | The specification requires an operator procedure for same-revision contradictions, which no document defined. | Added to the [messaging architecture](../../../architecture/messaging.md#group-to-finance-membership-projection): correct the producer defect, compare the retained actor with Group's current membership, then either delete the publication or correct `finance.actors.deleted` at the same revision and delete the publication in one transaction, as the migration role, recording the decision. Approved by the maintainer as an operating policy (2026-11-28). The read-then-update procedure is replaced by the Phase H P2 resolution below. |
| Merge | When P2.4a merged into `main`, its migrations were renumbered to `V202611281000` and `V202611281010`, after P2.2f's `V202611271640`. This branch's `V202611261000` and `V202611261930` would then sort before them, and Flyway rejects them on any database already migrated to `main`. | Renumbered to `groups/V202611281100__groups_membership_revision.sql` and `platform/V202611281110__platform_bootstrap_finance_from_groups.sql`, with the test targets and documentation updated. A development database migrated with this branch's or P2.4a's earlier version numbers no longer validates and must be recreated. |
| Merge | The merge also brought in P2.5 and P2.2f. P2.5 publishes `GroupRole` and Group authorization contracts from the top-level `groups` package. P2.2f returns stored names in `GroupDetails` and moves the implemented messaging configuration to `docs/architecture/messaging.md`. | `JooqGroupCreation` returns stored metadata together with the revision. The events structure test inspects only `groups.events`, and `main`'s test covers the top-level contracts. The Group → Finance section, the contradiction procedure, the shutdown limitation and the lost-completion delay moved to the messaging architecture, and links were updated. The architecture overview's Group API sentence and dependency list were corrected; they were stale on `main` too. Both merge findings reviewed and accepted by the maintainer (2026-11-28). |
| Second merge | `main` at `5321c57` added P2.2e: membership inserts are conditional and report a missing caller projection as `GroupWriteFailure`, and creation and redemption may run their write segment twice through `UserProjectionReconciler`. | `createWithAdministrator` returns `Result<CreatedGroup, GroupWriteFailure>` and `addMember` returns `Result<Long, GroupWriteFailure>` with the new revision. The revision advances and facts are published only on the success branch, so a missed attempt leaves neither (P2.2e R5 permits publication that rolls back with the attempt). P2.2e's `MembershipInsertion` marker no longer appears in an application contract and is private to the Group persistence adapter. Added unit, Integration and E2E assertions for reconciled creation and join. |
| Second merge | P2.2e's `GroupStatementBudgetE2E` and the persistence architecture fixed a successful join at five SQL statements; this task's revision update is a sixth. | Maintainer decision (2026-11-29): raise the budget to six. The test asserts the revision update explicitly; the persistence architecture states six. A data-modifying CTE was not pursued, as P2.2e excludes it. |
| Second merge | `main` added no migration, so no renumbering is needed and the jOOQ metadata is unchanged. The open branch `task/p4.1a-finance-schema` contains `V202611281610`, which sorts after this task's migrations. | No change. Maintainer decision (2026-11-29): this task merges before P4.1a. If P4.1a merges first, this task's migrations must be renumbered again. |
| Third merge | `main` at `902e6fe` added the fixture-backed Finance frontend (P4.4a/b) and the binding EUR accounting contract of P3.3. It changes only the frontend and documentation; this task changes only the backend and documentation. The only textual conflict was in the backlog, between the adjacent P3.2b and P3.3 entries. | The backlog keeps this task's P3.2b entry and `main`'s P3.3 entry. The P4 REST contract (readiness of absent or provisioning roots, retained former actors, admission independent of the actor projection) agrees with the delivered projection. `main` added no migration, and `task/p4.1a-finance-schema` is still unmerged, so no renumbering is needed. |
| G | The stale-statement search also found the domain model's status line ("delivering real Group events … remains future work") and the architecture overview's Group dependency list, which omitted `identity::events` since P2.4a. | Both corrected with the planned documents. |
| H (P2, independent review of PR #43) | The documented contradiction recovery read the actor and Group membership and then updated the actor without locks or a revision predicate. A membership event processed in between could therefore have its newer, correct state overwritten. The documentation also claimed that a contradictory publication stays `FAILED` until an operator acts. | Both confirmed against the code: `MembershipTransitionPolicy.decide()` returns `Stale` for a lower revision, so redelivery after a newer fact completes the publication. The recovery is now one non-interactive transaction that locks the Group row and then the Finance root, as the application does, and corrects the actor and deletes publications only while the actor has the contradicted revision. No maintenance window is needed. It deletes every outstanding membership publication of the actor at that revision, because redelivery of the first fact after a lost completion would contradict a corrected actor; the former procedure deleted only one. The [messaging architecture](../../../architecture/messaging.md#group-to-finance-membership-projection) owns the contract, the [development guide](../../../development.md#resolve-a-contradicting-membership-fact) the script, and the specification (DLV-R10, failure table, DLV-T15, risk) is reconciled. The projection policy and all production code are unchanged. DLV-T15 additionally proves completion as stale after a newer fact. The revised operating policy and specification wording are approved by the maintainer (2026-11-29). |
| H (P3, independent review of PR #43) | DLV-T06 injected a commit failure only for group creation, so DLV-R06 was not proven for joins and removals. | Confirmed. `GroupFinanceDeliveryE2E` adds one test each with `CommitFailures.failNextCommit()`. With delivery held, the failed commit leaves membership rows, revision, invitation use count, registry and all Finance rows unchanged. The retry, with the same single-use invitation for the join, commits and delivers the next consecutive revision (2 and 3). The removal is an administrator's; leaving uses the same path. Awaits maintainer review. |
| H (P2, second review of PR #43) | The recovery script locked both roots with plain `SELECT … FOR UPDATE` statements. A missing root returned no row and raised no error, so the script could change the actor and delete publications without both locks. With a missing Group root, it would also have read the absent members as a removal. The instruction that both statements must return one row came too late, because the script runs as a whole. | Confirmed. A server-side `DO` block takes the same locks in the same order and raises an exception if either root is missing, before any mutation. PostgreSQL then aborts the transaction, independently of the operator and of psql's `ON_ERROR_STOP`. Isolation level, lock timeout, revision guards and the `UPDATE` and `DELETE` are unchanged. The [development guide](../../../development.md#resolve-a-contradicting-membership-fact) and the [messaging architecture](../../../architecture/messaging.md#group-to-finance-membership-projection) require manual investigation of a missing root. The specification is unchanged, because it delegates the procedure to the messaging architecture. No production Java code changed. Awaits maintainer review. |
| H (P3, second review of PR #43) | The recovery SQL was covered only by a temporary E2E that was removed. | Adopted. The SQL is the version-controlled script `db/recovery/resolve_membership_contradiction.sql` in the backend resources, outside Flyway's `db/migration` location, with the group, user and revision as psql variables. `MembershipContradictionRecoveryE2E` executes that file as the migrator and only substitutes the variables and the `\set` line: both resolutions, newer revision, newer fact committed while the script waits, Group write and delivery queued behind the script, unrelated publications (other user, revision and group), and each missing root. Awaits maintainer review. |
| H (P2, third review of PR #43) | The recovery script checked the contradicted revision only against the Finance actor. For a pair at a revision that Group has not reached, such as 100 with Group at 2, it deleted the publications and kept the actor at 100, so Group's facts 3 to 99 would be discarded as stale without any visible failure. | Confirmed: `JooqGroupMemberships` assigns `membership_revision + 1`, and `MembershipTransitionPolicy.decide()` returns `Stale` for a lower revision. The statement that locks the Group row also reads `membership_revision`, and the `DO` block raises an exception requiring manual investigation if the requested revision is higher, before any mutation. The actor's revision is never lowered. Lock order, isolation level, lock timeout, revision guards, and the `UPDATE` and `DELETE` are unchanged, as are the projection policy and all production Java code. `MembershipContradictionRecoveryE2E` reproduces the scenario with a Group that also disagrees with the actor. The [messaging architecture](../../../architecture/messaging.md#group-to-finance-membership-projection) owns the precondition, the [development guide](../../../development.md#resolve-a-contradicting-membership-fact) the operator's response, and the specification's failure table names it. Awaits maintainer review. |

## Verification commands and evidence

From `src/backend/sharewise` in the devcontainer:

```bash
./mvnw -B -ntp -Punit-tests clean verify
./mvnw -B -ntp -Pintegration-tests clean verify
./mvnw -B -ntp -Pe2e-tests clean verify
./mvnw -B -ntp -Pe2e-tests -DtestParallelism=16 verify
git diff --check
```

Focused `-Dtest` and `-Dit.test` runs are fine during development; the full suites run before each gate. Regenerating Group metadata:

```bash
./mvnw -Pjooq-codegen \
  -Djooq.codegen.jdbc.url=jdbc:postgresql://postgres:5432/sharewise \
  -Djooq.codegen.jdbc.user=sharewise_migrator \
  org.flywaydb:flyway-maven-plugin:migrate org.jooq:jooq-codegen-maven:generate@groups
```

The human runs the deployment smoke from the repository root with `cd deploy && ./scripts/test-compose.sh`.

| Evidence | Result |
| --- | --- |
| Specification approval | Approved by maintainer (2026-11-26) |
| Plan approval | Approved by maintainer (2026-11-26) |
| Baseline suites | Not run; not needed, as the full suites are green on `b5ae856` (maintainer decision, 2026-11-29) |
| Merge of `main` (`223a82c`) and migration renumbering | Unit tests for module structure, Modulith verification, Group services, event publication and the Finance listener green (137); `GroupPersistenceIT` green (36); `GroupMigrationE2E`, `GroupFinanceDeliveryE2E`, `GroupEventListenerE2E`, `GroupMembershipE2E`, `GroupInvitationE2E`, `IamUserProjectionE2E`, `UserRegisteredPublicationE2E` and `BaselineMigrationE2E` green (40), after `clean`; the generated jOOQ diff against `main` is only the revision column; full suites pending |
| Second merge of `main` (`5321c57`, P2.2e) | Focused runs only: Unit tests for the Group module, reconciler, transactions, Finance listener, module structure and Modulith verification green; `GroupPersistenceIT` green (39); 14 affected E2E classes green (99 tests), including `GroupReconciliationE2E`, `GroupStatementBudgetE2E`, `IamUserProjectionE2E`, `GroupFinanceDeliveryE2E` and `GroupEventListenerE2E`; `main` changes no generated jOOQ source; the agent ran no frontend checks or full suites, which CI covers on `b5ae856` |
| Third merge of `main` (`902e6fe`, P4.4a/b) | No tests run: after the merge `src/backend` is identical to this branch at `12852f1` and `src/frontend` to `main` at `902e6fe`. Relative documentation links and `git diff --check` verified; CI on the merge commit is pending |
| Unit suite (including Modulith verification) | Focused runs green through Phase C, including Modulith verification and module-structure tests; full suite green in CI on `b5ae856` at 16 workers, reported by the maintainer (2026-11-29) |
| PostgreSQL Integration suite | `GroupPersistenceIT` green (Phase A); full suite green in CI on `b5ae856` at 16 workers, reported by the maintainer (2026-11-29) |
| PostgreSQL E2E suite, including at 16 workers | Group-mutating, Finance, messaging and IAM delivery E2Es green; Group and Finance classes also at 16 workers (Phase C, 64 tests); the eight Phase D tests (DLV-T11–T16) green in five consecutive runs at 16 workers, with the injected completion failure observed in each run; the migration-upgrade and backfill tests green (Phase E, 18 tests); full suite green in CI on `b5ae856` at 16 workers, reported by the maintainer (2026-11-29), who accepts the CI run as the full run |
| jOOQ freshness (CI `verify-backend-jooq-codegen`) | Regenerated against a fresh and a recreated dev database with identical output (Phase A); CI green on `b5ae856`, reported by the maintainer (2026-11-29) |
| Disposable deployment smoke | Passed on `b5ae856`, run by the maintainer (2026-11-29); a repeated run on this branch passed too |
| Manual acceptance DLV-T18 | Passed, performed by the maintainer on the local Compose stack (2026-11-29), starting from `main` at `5321c57` and upgraded to `b5ae856` with stop → migrate → start. Every step had the expected result. The resulting database, inspected afterwards by the agent, shows: both task migrations applied after the group of `main` existed; that group backfilled with an `open` root and, after a later leave, one actor active at 1 and one removed at 2; a group created on the branch at membership revision 5 after join, role change, leave, rejoin and removal, with its owner at 1 and the member's single row removed at 5; `current_revision` 0 for both roots; no outstanding publications |
| Independent MR review and resolutions | The P2 and P3 findings on PR #43 are resolved; the maintainer approved the revised recovery policy and specification wording (2026-11-29). Re-review of the resolutions is pending. `GroupFinanceDeliveryE2E` (8) and `GroupEventListenerE2E` (7) green in a focused run (2026-11-29); no production code changed, so no other suite was run. The recovery SQL, extracted from the development guide with the `psql` variables substituted, was run by a temporary E2E (4 cases green, then removed) against the real listeners: agreeing actor; wrong actor with both publications, where another user's and another revision's publications survive; newer fact already applied, which stays untouched and completes as stale; and an in-flight redelivery and a Group leave that wait for the transaction and then apply correctly. The `psql` meta-commands themselves were not executed, as `psql` is not available in the devcontainer. Second review (2026-11-29): `MembershipContradictionRecoveryE2E` (7) and `GroupEventListenerE2E` (7) green in a focused run at 4 workers; no full suite was run. Each protection was removed temporarily to show that a test fails: the missing-root abort (the reviewed defect), the revision guards, either root lock, the lock order and the revision filter of the publications. The unmodified script was also run with `psql` in the devcontainer's PostgreSQL container, in a scratch database with a schema-only copy, since dropped: a missing Group or Finance root ends with exit code 3 and no change, also as a `ROLLBACK` without `ON_ERROR_STOP` for the Group root; a resolvable pair is corrected and settled; repeating the script changes nothing. Third review (2026-11-29): the added test `revisionAheadOfGroupAbortsWithoutChanges` failed against the previous script, which raised no exception; `MembershipContradictionRecoveryE2E` (8) is green with the precondition in a focused run. No other suite was run, and the changed script was not run with `psql` |
| Human final diff review and merge authorization | Pending |

## Risks and notes

- **Persisted contracts.** The three event class names and listener IDs are stored in the registry from the first deployment. Review them at Gates B and C as persisted formats.
- **Asynchronous effects in existing E2E tests.** Phase C must make the whole E2E suite reliable with live listeners, at the CI worker count, without disabling delivery.
- **P2.4a drift.** If P2.4a changes before merging, recheck the listener pattern, test helpers and migration ordering before Phase C.
- **Single instance.** Restart republication assumes one backend instance, inherited from P2.4a.

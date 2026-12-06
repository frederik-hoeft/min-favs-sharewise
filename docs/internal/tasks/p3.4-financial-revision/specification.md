# P3.4 - Transactional financial revision allocation

**Status:** Approved by the task owner on 2026-11-30; Phase A implemented and accepted by the task owner, who reported green CI on 2026-11-30; Phase B reconciles the implemented contract. Final review, merge compatibility and deployment smoke evidence remain open (see the [implementation plan](plan.md)). Read with the [Phase 3 foundation](../../integration/phase-3-foundation.md#finance-provisioning-ordering-and-concurrency), [financial history model](../../../data-model-design.md#financial-revisions-and-history), [Finance persistence architecture](../../../architecture/persistence.md#group-root-provisioning-and-locking) and [Phase 4 foundation](../../integration/phase-4-foundation.md). P3.4 supplies the revision primitive, not the complete business-write protocol.

## Architecture and scope

`finance.groups.current_revision` is the authoritative group-local financial coordinate. P3.1 already supplies the nonnegative int8 column, default zero, and `FinancialGroupStore.lockExisting()`; P3.2a uses the same root lock for membership projection and activation. P3.3 supplies the immutable `FinancialRevision` and its hexadecimal API codec. Extend these existing Finance-internal capabilities rather than add a separate allocator service, transaction manager, database sequence or schema.

The implemented port extension is:

```java
FinancialGroup advanceRevision(FinancialGroup locked);
```

The method takes the current immutable root snapshot and returns the updated snapshot. Use `FinancialRevision` as the type of `FinancialGroup.currentRevision`, with exact `long` mapping at the persistence boundary; adapt existing Finance snapshot consumers, fixtures and tests together. Add a checked successor operation `FinancialRevision.next()` using `Math.incrementExact`. Keep the separate membership source revision and existing API codec unchanged. The typed snapshot makes the newly allocated value directly usable by later financial persistence without repeated wrapping and validation.

The caller owns one physical `Transactions` segment. After scoped authorization it locks the existing root, checks readiness, lifecycle, eligibility, expected **entity** revision and business invariants as applicable, and then advances the group revision once. It uses the returned revision for the business version and ChangeRecord and commits all effects together. The allocator neither starts nor completes a segment; `JooqAccess` supplies the segment-bound jOOQ facade. A successful store call returns a pending revision, not a committed mutation acknowledgement.

Use a single guarded update after the existing root-lock read. Conceptually:

```sql
UPDATE finance.groups
SET current_revision = :next_revision
WHERE id = :group_id
  AND state = :locked_state
  AND current_revision = :previous_revision
RETURNING id, state, current_revision;
```

The state/revision predicate detects a stale snapshot rather than overwriting a newer coordinate or operating against a different lifecycle state. Calculate the successor in Java before issuing the update; no wrapping, SQL-side overflow recovery or second lookup is needed. The update changes only the revision and must return exactly one row. The adapter retains the existing exception translation and operation scope conventions.

As with `activate` and actor writes, holding the root lock and using the current snapshot from the same active segment is a **caller-enforced precondition**. The update predicate does not prove lock ownership, provenance, or exactly-once use across segments; a matching stale snapshot after rollback may be indistinguishable by value. Do not introduce lock handles, cached allocation state or a second lock protocol to solve a problem the existing caller contract already owns. The caller must allocate exactly once for each business mutation, not reserve or batch unused coordinates. Later lifecycle operations allocate against the locked pre-transition snapshot and use the returned coordinate for their transition and journal entry in that same segment.

## Requirements and failure semantics

| ID | Requirement |
| --- | --- |
| REV-01 | A coordinate is nonnegative signed int64. Zero is the initial financial head; allocated revisions are positive. The successor of `Long.MAX_VALUE` fails with checked arithmetic before any UPDATE. No revision encoding or storage change. |
| REV-02 | Advance only a locked, initialized Finance root in a caller-owned active segment. Never provision a missing root. Reject a provisioning snapshot. Operation-specific lifecycle eligibility remains with the caller; in particular a closed group must support valid settlement or reopening operations. Archived groups remain read-only by business policy. The primitive does not authorize business mutations. |
| REV-03 | Advance exactly one coordinate for each accepted call. Compare the locked identity, state and revision with the stored root; an absent or mismatched row is an observable implementation/integration error. Preserve root identity, state, creation timestamp and actor rows. No silent retries or repair. |
| REV-04 | The pending increment participates in the caller's physical transaction. Successful completion commits it together with any caller effects; confirmed rollback, abstention or failure before commit leaves it unchanged. No independently committed increment, nested transaction or external side effect. A commit failure can be uncertain; do not infer rollback or retry automatically. |
| REV-05 | Concurrent writers using the shared root lock for one group obtain consecutive committed coordinates, with the next successful mutation reusing any rolled-back candidate. Distinct groups do not serialize through an application-wide lock. Actor projection and activation retain their existing shared lock and never advance the financial revision. |
| REV-06 | P4.1b/P4.2/P5 consume this same primitive inside their mutation segment, allocate once and commit the corresponding business changes and exactly one ChangeRecord. P3.4 alone cannot enforce the journal invariant or validate entity-level concurrency. |

A missing or provisioning group encountered at admission remains the existing typed `NOT_READY` outcome through `FinancialGroupLookup.requireReady()`. Permission, actor eligibility, lifecycle and entity-version conflict are operation-specific expected failures. Passing a missing, provisioning or mismatched snapshot to the allocator after admission, using it without an active segment, or overflowing the coordinate is a contract/capacity failure: throw with diagnostics, preserve the original cause through normal repository translation, and let the transaction owner roll back. Do not convert these into user edit conflicts. If a caller handles an allocation failure, it must not commit an incomplete mutation. No new public error code or endpoint is part of P3.4.

## Acceptance and test design

Use the existing [test architecture](../../../architecture/tests.md) and [test guide](../../../development/tests.md). `JooqFinancialGroupStoreIT` can establish adapter behavior and pending state under the rollback-owned fixture; `JooqFinancialGroupStoreE2E` and `FinanceProjectionConcurrencyE2E` provide real physical transaction, independent connection and PostgreSQL lock-observation patterns. Mocks and the rollback-owned fixture cannot prove committed ordering.

| ID | Setup and action | Expected evidence | Level |
| --- | --- | --- | --- |
| REV-T01 | Construct zero, ordinary and maximum-minus-one revisions; call `next()`. Attempt successor at maximum. | Exact 1, n+1 and maximum; overflow throws, original immutable values unchanged. Existing negative/zero entity and codec tests pass. | Unit |
| REV-T02 | Lock an initialized root at zero or another valid revision; advance and inspect returned snapshot and pending SQL state. Repeat for a closed root. | Exactly +1; returned/stored revision equal; same identity, state, creation timestamp and actors. Use typed value at domain boundary. | PostgreSQL Integration |
| REV-T03 | Try without active segment, with null, a provisioning snapshot, an absent root snapshot, an already-used snapshot or one with a mismatched lifecycle. | Fail observably; no insert, overwrite or extra UPDATE; normal repository translation verified. Matching snapshots are not proof of lock ownership. | Integration |
| REV-T04 | Seed maximum-minus-one; allocate maximum and commit. Attempt another allocation in a new segment. | Maximum stays committed; overflow propagates, no wrap or state change. | E2E |
| REV-T05 | Allocate then commit, explicitly roll back/abstain, or throw a deliberate exception after allocation; read from a separate committed segment. | Only committed candidate is durable; failed candidates leave the prior head intact and are available to the next successful allocation. | E2E |
| REV-T06 | Two independent operations on one initialized root. Hold the first lock, start the second before the first completes; prove the second waits on that root. Commit both. Repeat with first rolling back. | Distinct consecutive committed revisions (1, 2); with rollback, waiter reads previous head and commits 1, no gap. Verify final head after both segments finish. | E2E |
| REV-T07 | While group A's allocation segment holds its lock, independently allocate and commit group B before releasing A. | B's commit visible while A is locked; independent connections and independent heads. | E2E |
| REV-T08 | Hold a financial allocation segment and queue a real membership projection for the same root; observe lock waiting, then commit/roll back. Exercise initial activation and membership regressions. | Projection shares the lock, changes only its own state/actors, and never advances the financial head. Verify actor state and committed revision; no Group event registry prerequisite. | E2E |

Use bounded waits, explicit transaction/worker cleanup, and the existing PostgreSQL lock observation helpers rather than sleeps. Seed roots directly for these infrastructure tests; standalone allocator commits are test-only, not a production business operation. Require the normal backend Unit/module verification, Integration and E2E suites on real PostgreSQL, including existing projection regressions, before final acceptance. The human runs the relevant real integration scenario and local deployment smoke (or documents a justified exception under the [workflow](../../../development/ai-development-workflow.md#6-perform-local-deployment-smoke-and-manual-acceptance)). There is no user-facing path to exercise yet; live journal/business atomicity remains an explicit P4/P5 test obligation.

## Coordination and exclusions

P3.1, P3.2a and P3.3 are present in the verified `main` baseline. The pending P4.1a branch at `01fb808` adds schema and generated metadata, not a competing allocator. The pending P3.2b branch at `fb715ef` wires Group-originated events; it does not introduce another financial revision mechanism. Recheck integration against the actual merged revisions, particularly snapshot fixture compatibility, before merging. Do not change their backlog lines, generated sources or migrations in this task.

No Finance endpoint, expense/settlement/lifecycle mutation, ChangeRecord persistence, historical query, frontend change, dependency, generated source, or database migration is required. P4.2a retains ownership of the constituent range migration. P4.1b owns the shared business persistence/journal capability; P4.2/P5 own business admission and atomic mutation orchestration. The [Phase 4 acceptance scenarios](../../integration/phase-4-foundation.md#shared-integration-scenarios) remain provider obligations.

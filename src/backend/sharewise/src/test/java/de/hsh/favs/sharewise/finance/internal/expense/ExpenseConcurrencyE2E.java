package de.hsh.favs.sharewise.finance.internal.expense;

import static de.hsh.favs.sharewise.finance.internal.expense.ExpenseTestValues.equal;
import static de.hsh.favs.sharewise.finance.internal.expense.ExpenseTestValues.share;
import static de.hsh.favs.sharewise.finance.internal.expense.ExpenseTestValues.success;
import static de.hsh.favs.sharewise.finance.internal.expense.ExpenseTestValues.version;
import static de.hsh.favs.sharewise.testsupport.postgres.PostgresLockWaits.WAIT;
import static de.hsh.favs.sharewise.testsupport.postgres.PostgresLockWaits.await;
import static de.hsh.favs.sharewise.testsupport.postgres.PostgresLockWaits.awaitLockWaiters;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

import de.hsh.favs.sharewise.finance.internal.actor.FinancialActor;
import de.hsh.favs.sharewise.finance.internal.actor.MembershipState;
import de.hsh.favs.sharewise.finance.internal.group.FinancialGroupState;
import de.hsh.favs.sharewise.finance.internal.group.FinancialRevision;
import de.hsh.favs.sharewise.finance.internal.history.ChangeKind;
import de.hsh.favs.sharewise.finance.internal.history.ExpenseVersion;
import de.hsh.favs.sharewise.finance.internal.history.SplitStrategy;
import de.hsh.favs.sharewise.finance.internal.mutation.CommittedMutation;
import de.hsh.favs.sharewise.finance.internal.mutation.MonetaryFailure;
import de.hsh.favs.sharewise.finance.internal.persistence.FinanceTestFixture.CommittedState;
import de.hsh.favs.sharewise.finance.internal.persistence.FinanceTestFixture;
import de.hsh.favs.sharewise.finance.internal.persistence.generated.tables.records.ChangeRecordsRecord;
import de.hsh.favs.sharewise.finance.internal.projection.MembershipOutcome;
import de.hsh.favs.sharewise.finance.internal.projection.ProjectionDispatch;
import de.hsh.favs.sharewise.shared.result.Result;
import de.hsh.favs.sharewise.testsupport.e2e.E2ETestBase;
import de.hsh.favs.sharewise.testsupport.execution.TestCallbacks;
import de.hsh.favs.sharewise.testsupport.groups.GroupEvidenceTestConfiguration;
import de.hsh.favs.sharewise.testsupport.identity.IdentityTestConfiguration;
import de.hsh.favs.sharewise.testsupport.integration.IntegrationTestContext;
import de.hsh.favs.sharewise.testsupport.postgres.BoundedStatementsConfiguration;
import de.hsh.favs.sharewise.testsupport.postgres.ProductionEntityScanConfiguration;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Concurrent expense mutations serialize on their group's root lock and decide on the state
 * committed before they acquired it (EXM-T15 to T17). Each operation is an independent production
 * dispatch on its own connection. A fixture transaction on a further connection holds the root
 * lock; operations are queued behind it one at a time, each only after PostgreSQL reports it
 * waiting. The first two waiters are served in queue order; from the third waiter on, waiters may
 * overtake one another once an earlier waiter has updated the root, so such tests do not assert
 * which waiter received which revision. Holders are declared after their
 * executors, so they are released before workers are joined, including on assertion failure.
 */
@Tag("e2e")
class ExpenseConcurrencyE2E extends E2ETestBase {

    /** Revision of the seeded expense and the group head. */
    private static final long SEEDED = 1;

    @Test
    void correctionsWithTheSameExpectedRevisionYieldOneSuccessAndOneConflict() {
        runConcurrencyTest(fixture -> {
            Group group = Group.open(fixture);
            UUID key = group.expense(SEEDED).key();
            Result<CommittedMutation, MonetaryFailure> first;
            Result<CommittedMutation, MonetaryFailure> second;
            try (ExecutorService workers = Executors.newVirtualThreadPerTaskExecutor();
                 Connection holder = FinanceTestFixture.lockRoot(fixture, group.id)) {
                Future<Result<CommittedMutation, MonetaryFailure>> queuedFirst = queue(fixture, workers, holder, 1,
                        () -> correct(fixture, group, key, SEEDED, equal("First", null, 10, List.of(group.payer))));
                Future<Result<CommittedMutation, MonetaryFailure>> queuedSecond = queue(fixture, workers, holder, 2,
                        () -> correct(fixture, group, key, SEEDED, equal("Second", null, 10, List.of(group.payer))));
                holder.commit();
                first = await(queuedFirst);
                second = await(queuedSecond);
            }

            assertEquals(Result.ok(new CommittedMutation(group.id, key, new FinancialRevision(SEEDED + 1))), first);
            assertEquals(Result.err(new MonetaryFailure.ExpenseVersionConflict()), second);
            assertEquals(List.of("Lunch", "First"),
                    FinanceTestFixture.expenseVersions(fixture, group.id).stream().map(ExpenseVersion::name).toList());
            assertEquals(List.of(SEEDED, SEEDED + 1), group.journalRevisions());
            assertEquals(SEEDED + 1, group.head());
        });
    }

    @Test
    void aCorrectionAndARemovalOfOneExpenseYieldOneSuccessInEitherOrder() {
        runConcurrencyTest(fixture -> {
            Group correctedFirst = Group.open(fixture);
            UUID corrected = correctedFirst.expense(SEEDED).key();
            List<Result<CommittedMutation, MonetaryFailure>> results = queueBehindRootLock(fixture, correctedFirst.id,
                    List.of(() -> correct(fixture, correctedFirst, corrected, SEEDED,
                                    equal(10, List.of(correctedFirst.payer))),
                            () -> remove(fixture, correctedFirst, corrected, SEEDED)));
            assertEquals(List.of(Result.ok(new CommittedMutation(correctedFirst.id, corrected,
                    new FinancialRevision(SEEDED + 1))), Result.err(new MonetaryFailure.ExpenseVersionConflict())), results);
            assertEquals(List.of(false, false), correctedFirst.deletedFlags());

            Group removedFirst = Group.open(fixture);
            UUID removed = removedFirst.expense(SEEDED).key();
            results = queueBehindRootLock(fixture, removedFirst.id,
                    List.of(() -> remove(fixture, removedFirst, removed, SEEDED),
                            () -> correct(fixture, removedFirst, removed, SEEDED,
                                    equal(10, List.of(removedFirst.payer)))));
            assertEquals(List.of(Result.ok(new CommittedMutation(removedFirst.id, removed,
                    new FinancialRevision(SEEDED + 1))), Result.err(new MonetaryFailure.ExpenseNotFound())), results);
            assertEquals(List.of(false, true), removedFirst.deletedFlags());

            for (Group group : List.of(correctedFirst, removedFirst)) {
                assertEquals(List.of(SEEDED, SEEDED + 1), group.journalRevisions());
                assertEquals(SEEDED + 1, group.head());
            }
        });
    }

    @Test
    void changesToTwoExpensesOfOneGroupBothCommitWithConsecutiveRevisions() {
        runConcurrencyTest(fixture -> {
            Group group = Group.open(fixture, SEEDED + 1);
            UUID first = group.expense(SEEDED).key();
            UUID second = group.expense(SEEDED + 1).key();

            List<Result<CommittedMutation, MonetaryFailure>> results = queueBehindRootLock(fixture, group.id, List.of(
                    () -> correct(fixture, group, first, SEEDED, equal(10, List.of(group.payer))),
                    () -> remove(fixture, group, second, SEEDED + 1),
                    () -> create(fixture, group, equal(20, List.of(group.payer)))));

            // Independent changes do not conflict, so all three commit. PostgreSQL does not promise the
            // queued order for granting a released row lock, so which change receives which of the
            // three consecutive revisions is not asserted.
            CommittedMutation corrected = success(results.get(0));
            CommittedMutation removed = success(results.get(1));
            CommittedMutation created = success(results.get(2));
            assertEquals(List.of(group.id, group.id, group.id), List.of(corrected.groupId(), removed.groupId(),
                    created.groupId()));
            assertEquals(List.of(first, second), List.of(corrected.key(), removed.key()));
            assertEquals(Set.of(SEEDED + 2, SEEDED + 3, SEEDED + 4), Set.of(corrected.revision().value(),
                    removed.revision().value(), created.revision().value()));
            assertEquals(List.of(SEEDED, SEEDED + 1, SEEDED + 2, SEEDED + 3, SEEDED + 4), group.journalRevisions());
            assertEquals(SEEDED + 4, group.head());
        });
    }

    @Test
    void anotherGroupCommitsWhileTheFirstGroupsRootIsLocked() {
        runConcurrencyTest(fixture -> {
            Group locked = Group.open(fixture);
            UUID key = locked.expense(SEEDED).key();
            Group other = Group.open(fixture);
            Result<CommittedMutation, MonetaryFailure> waited;
            try (ExecutorService workers = Executors.newVirtualThreadPerTaskExecutor();
                 Connection holder = FinanceTestFixture.lockRoot(fixture, locked.id)) {
                Future<Result<CommittedMutation, MonetaryFailure>> waiting = queue(fixture, workers, holder, 1,
                        () -> correct(fixture, locked, key, SEEDED, equal(10, List.of(locked.payer))));

                // A bounded wait fails the test if the other group's creation were blocked by the held lock.
                CommittedMutation created = success(await(workers.submit(() ->
                        create(fixture, other, equal(20, List.of(other.payer))))));
                assertEquals(new FinancialRevision(SEEDED + 1), created.revision());
                assertEquals(SEEDED + 1, other.head());
                assertEquals(SEEDED, locked.head());
                assertFalse(waiting.isDone(), "the first group's correction must still wait");
                awaitLockWaiters(fixture, holder, 1, WAIT);

                holder.commit();
                waited = await(waiting);
            }
            assertEquals(Result.ok(new CommittedMutation(locked.id, key, new FinancialRevision(SEEDED + 1))), waited);
        });
    }

    /**
     * A membership removal queued behind a creation, and a creation queued behind the removal
     * (EXM-T17), through the real projection service: the later operation decides on the committed
     * state of the earlier one, and the membership change never advances the financial head.
     */
    @Test
    void creationAndMembershipRemovalDecideOnEachOthersCommittedStateInEitherOrder() {
        runConcurrencyTest(fixture -> {
            Group creationFirst = Group.open(fixture);
            UUID leaving = creationFirst.actor();
            Result<CommittedMutation, MonetaryFailure> created;
            MembershipOutcome removal;
            try (ExecutorService workers = Executors.newVirtualThreadPerTaskExecutor();
                 Connection holder = FinanceTestFixture.lockRoot(fixture, creationFirst.id)) {
                Future<Result<CommittedMutation, MonetaryFailure>> creation = queue(fixture, workers, holder, 1,
                        () -> create(fixture, creationFirst, equal(20, List.of(creationFirst.payer, leaving))));
                Future<MembershipOutcome> leave = queue(fixture, workers, holder, 2, () -> ProjectionDispatch.apply(
                        fixture, creationFirst.id, leaving, 2, MembershipState.REMOVED));
                holder.commit();
                created = await(creation);
                removal = await(leave);
            }
            assertEquals(new FinancialRevision(SEEDED + 1), success(created).revision());
            assertEquals(MembershipOutcome.SUPERSEDED, removal);
            assertEquals(new FinancialActor(creationFirst.id, leaving, MembershipState.REMOVED, 2),
                    creationFirst.actorState(leaving));
            assertEquals(SEEDED + 1, creationFirst.head());

            Group removalFirst = Group.open(fixture);
            UUID left = removalFirst.actor();
            CommittedState before = FinanceTestFixture.committedState(fixture);
            Result<CommittedMutation, MonetaryFailure> rejected;
            try (ExecutorService workers = Executors.newVirtualThreadPerTaskExecutor();
                 Connection holder = FinanceTestFixture.lockRoot(fixture, removalFirst.id)) {
                Future<MembershipOutcome> leave = queue(fixture, workers, holder, 1, () -> ProjectionDispatch.apply(
                        fixture, removalFirst.id, left, 2, MembershipState.REMOVED));
                Future<Result<CommittedMutation, MonetaryFailure>> creation = queue(fixture, workers, holder, 2,
                        () -> create(fixture, removalFirst, equal(20, List.of(removalFirst.payer, left))));
                holder.commit();
                removal = await(leave);
                rejected = await(creation);
            }
            assertEquals(MembershipOutcome.SUPERSEDED, removal);
            assertEquals(Result.err(new MonetaryFailure.ActorInactive()), rejected);
            CommittedState after = FinanceTestFixture.committedState(fixture);
            assertEquals(before.roots(), after.roots(), "the removal leaves the head unchanged");
            assertEquals(before.expenses(), after.expenses());
            assertEquals(before.changeRecords(), after.changeRecords());
            assertEquals(new FinancialActor(removalFirst.id, left, MembershipState.REMOVED, 2),
                    removalFirst.actorState(left));
        });
    }

    private void runConcurrencyTest(TestCallbacks.Action<IntegrationTestContext> test) {
        runTest(test, ProductionEntityScanConfiguration.class, BoundedStatementsConfiguration.class,
                IdentityTestConfiguration.class, GroupEvidenceTestConfiguration.class);
    }

    /** Submits the operation and returns once PostgreSQL reports it as the {@code position}-th lock waiter. */
    private static <T> Future<T> queue(IntegrationTestContext fixture, ExecutorService workers, Connection holder,
            int position, Callable<T> operation) throws Exception {
        Future<T> result = workers.submit(operation);
        awaitLockWaiters(fixture, holder, position, WAIT);
        return result;
    }

    /** Queues the operations behind a held root lock in order, releases it, and returns their results in order. */
    private static <T> List<T> queueBehindRootLock(IntegrationTestContext fixture, UUID group,
            List<Callable<T>> operations) throws Exception {
        List<Future<T>> queued = new ArrayList<>();
        try (ExecutorService workers = Executors.newVirtualThreadPerTaskExecutor();
             Connection holder = FinanceTestFixture.lockRoot(fixture, group)) {
            for (Callable<T> operation : operations) {
                queued.add(queue(fixture, workers, holder, queued.size() + 1, operation));
            }
            holder.commit();
            List<T> results = new ArrayList<>();
            for (Future<T> result : queued) {
                results.add(await(result));
            }
            return results;
        }
    }

    private static Result<CommittedMutation, MonetaryFailure> create(IntegrationTestContext fixture, Group group,
            ExpenseInput input) {
        return ExpenseDispatch.createAs(fixture, group.payer, group.id, input);
    }

    private static Result<CommittedMutation, MonetaryFailure> correct(IntegrationTestContext fixture, Group group,
            UUID key, long expected, ExpenseInput input) {
        return ExpenseDispatch.correctAs(fixture, group.payer, group.id, key, expected, input);
    }

    private static Result<CommittedMutation, MonetaryFailure> remove(IntegrationTestContext fixture, Group group,
            UUID key, long expected) {
        return ExpenseDispatch.removeAs(fixture, group.payer, group.id, key, expected);
    }

    /** An open root, by default at revision {@value #SEEDED}, with an active payer. */
    private static final class Group {

        final IntegrationTestContext fixture;
        final UUID id = UUID.randomUUID();
        final UUID payer = UUID.randomUUID();

        private Group(IntegrationTestContext fixture) {
            this.fixture = fixture;
        }

        static Group open(IntegrationTestContext fixture) throws SQLException {
            return open(fixture, SEEDED);
        }

        static Group open(IntegrationTestContext fixture, long head) throws SQLException {
            Group group = new Group(fixture);
            FinanceTestFixture.seedRoot(fixture, group.id, FinancialGroupState.OPEN, head);
            FinanceTestFixture.seedActor(fixture, new FinancialActor(group.id, group.payer, MembershipState.ACTIVE, 1));
            return group;
        }

        /** An active actor at membership revision 1. */
        UUID actor() throws SQLException {
            UUID user = UUID.randomUUID();
            FinanceTestFixture.seedActor(fixture, new FinancialActor(id, user, MembershipState.ACTIVE, 1));
            return user;
        }

        /** Seeds an expense paid and shared by the payer. */
        ExpenseVersion expense(long revision) throws SQLException {
            ExpenseVersion version = version(id, UUID.randomUUID(), revision, payer, SplitStrategy.FIXED,
                    List.of(share(payer, 10)));
            FinanceTestFixture.seedExpense(fixture, version, ChangeKind.CREATE);
            return version;
        }

        long head() throws SQLException {
            return FinanceTestFixture.root(fixture, id).orElseThrow().currentRevision().value();
        }

        FinancialActor actorState(UUID user) throws SQLException {
            return FinanceTestFixture.actors(fixture, id).stream().filter(actor -> actor.userId().equals(user))
                    .findFirst().orElseThrow();
        }

        List<Long> journalRevisions() throws SQLException {
            List<Long> revisions = new ArrayList<>();
            for (ChangeRecordsRecord entry : FinanceTestFixture.changeRecords(fixture, id)) {
                revisions.add(entry.getRevision());
            }
            return revisions;
        }

        /** The deleted flag of each committed version, ordered by key and revision. */
        List<Boolean> deletedFlags() throws SQLException {
            return FinanceTestFixture.expenseVersions(fixture, id).stream().map(ExpenseVersion::deleted).toList();
        }
    }
}

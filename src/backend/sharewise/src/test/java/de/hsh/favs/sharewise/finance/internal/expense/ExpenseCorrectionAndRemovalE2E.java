package de.hsh.favs.sharewise.finance.internal.expense;

import static de.hsh.favs.sharewise.finance.internal.expense.ExpenseTestValues.equal;
import static de.hsh.favs.sharewise.finance.internal.expense.ExpenseTestValues.fixed;
import static de.hsh.favs.sharewise.finance.internal.expense.ExpenseTestValues.share;
import static de.hsh.favs.sharewise.finance.internal.expense.ExpenseTestValues.success;
import static de.hsh.favs.sharewise.finance.internal.expense.ExpenseTestValues.version;
import static de.hsh.favs.sharewise.testsupport.groups.GroupEvidenceTestFixture.withMembership;
import static de.hsh.favs.sharewise.testsupport.identity.IdentityTestFixture.withUser;
import static org.junit.jupiter.api.Assertions.assertEquals;

import de.hsh.favs.sharewise.finance.internal.accounting.Allocation;
import de.hsh.favs.sharewise.finance.internal.accounting.ExpenseAmount;
import de.hsh.favs.sharewise.finance.internal.actor.FinancialActor;
import de.hsh.favs.sharewise.finance.internal.actor.MembershipState;
import de.hsh.favs.sharewise.finance.internal.group.FinancialGroupState;
import de.hsh.favs.sharewise.finance.internal.group.FinancialRevision;
import de.hsh.favs.sharewise.finance.internal.history.ChangeKind;
import de.hsh.favs.sharewise.finance.internal.history.ExpenseVersion;
import de.hsh.favs.sharewise.finance.internal.history.SplitStrategy;
import de.hsh.favs.sharewise.finance.internal.persistence.FinanceTestFixture;
import de.hsh.favs.sharewise.finance.internal.persistence.FinanceTestFixture.CommittedState;
import de.hsh.favs.sharewise.finance.internal.persistence.generated.tables.records.ChangeRecordsRecord;
import de.hsh.favs.sharewise.finance.internal.projection.MembershipOutcome;
import de.hsh.favs.sharewise.finance.internal.projection.ProjectionDispatch;
import de.hsh.favs.sharewise.shared.infra.di.OperationDispatcher;
import de.hsh.favs.sharewise.shared.result.Result;
import de.hsh.favs.sharewise.testsupport.e2e.E2ETestBase;
import de.hsh.favs.sharewise.testsupport.execution.TestCallbacks;
import de.hsh.favs.sharewise.testsupport.groups.GroupEvidenceTestConfiguration;
import de.hsh.favs.sharewise.testsupport.identity.IdentityTestConfiguration;
import de.hsh.favs.sharewise.testsupport.integration.IntegrationTestContext;
import de.hsh.favs.sharewise.testsupport.postgres.ProductionEntityScanConfiguration;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Sequences of corrections and removals dispatched as production operations with real commits,
 * observed from an independent application-role connection (EXM-T07, T09, T10 and T13 for both
 * operations). Every expense is seeded directly, so nothing depends on the creation operation.
 */
@Tag("e2e")
class ExpenseCorrectionAndRemovalE2E extends E2ETestBase {

    private static final long SEEDED = 7;

    @Test
    void correctionsReplaceTheWholeContentInNewVersionsWithTheSameKeyAndPayer() {
        runExpenseTest(fixture -> {
            Group group = Group.open(fixture);
            UUID a = group.actor(MembershipState.ACTIVE);
            UUID b = group.actor(MembershipState.ACTIVE);
            UUID c = group.actor(MembershipState.ACTIVE);
            ExpenseVersion seeded = group.expense(SplitStrategy.EQUAL, List.of(share(a, 450), share(b, 450)));

            // Every field, and the strategy from equal to fixed.
            CommittedExpense first = success(correct(fixture, group, seeded.key(), SEEDED, new ExpenseInput(
                    " Dinner ", "Friday\r\n", ExpenseTestValues.integer(1000), "fixed", null, List.of(
                            new ExpenseInput.Share(a.toString(), ExpenseTestValues.integer(600)),
                            new ExpenseInput.Share(c.toString(), ExpenseTestValues.integer(400))))));
            assertEquals(new CommittedExpense(group.id, seeded.key(), new FinancialRevision(SEEDED + 1)), first);
            // Back from fixed to equal.
            CommittedExpense second = success(correct(fixture, group, seeded.key(), SEEDED + 1,
                    equal(999, List.of(a, b, c))));
            assertEquals(new FinancialRevision(SEEDED + 2), second.revision());

            assertEquals(List.of(seeded,
                    new ExpenseVersion(group.id, seeded.key(), first.revision(), group.payer, "Dinner", "Friday",
                            new ExpenseAmount(1000), SplitStrategy.FIXED, false, List.of(share(a, 600), share(c, 400))),
                    new ExpenseVersion(group.id, seeded.key(), second.revision(), group.payer, "Lunch", null,
                            new ExpenseAmount(999), SplitStrategy.EQUAL, false,
                            List.of(share(a, 333), share(b, 333), share(c, 333)))),
                    FinanceTestFixture.expenseVersions(fixture, group.id));
            assertJournal(fixture, group, List.of("create", "update", "update"));
            assertEquals(second.revision(), FinanceTestFixture.root(fixture, group.id).orElseThrow().currentRevision());
        });
    }

    @Test
    void aFormerParticipantMayStayChangeTheirShareAndLeaveButNotReturn() {
        runExpenseTest(fixture -> {
            Group group = Group.open(fixture);
            UUID a = group.actor(MembershipState.ACTIVE);
            UUID former = group.actor(MembershipState.REMOVED);
            UUID inactive = group.actor(MembershipState.REMOVED);
            UUID key = group.expense(SplitStrategy.EQUAL, List.of(share(a, 500), share(former, 500))).key();

            success(correct(fixture, group, key, SEEDED, equal("Kept", null, 1000, List.of(a, former))));
            success(correct(fixture, group, key, SEEDED + 1, fixed(1000, List.of(share(a, 300), share(former, 700)))));
            success(correct(fixture, group, key, SEEDED + 2, fixed(1000, List.of(share(a, 1000)))));
            CommittedState dropped = FinanceTestFixture.committedState(fixture);

            assertEquals(Result.err(new ExpenseFailure.ActorInactive()),
                    correct(fixture, group, key, SEEDED + 3, equal(1000, List.of(a, former))),
                    "a participant dropped in the preceding version must be active to return");
            assertEquals(Result.err(new ExpenseFailure.ActorInactive()),
                    correct(fixture, group, key, SEEDED + 3, equal(1000, List.of(a, inactive))));
            assertEquals(dropped, FinanceTestFixture.committedState(fixture));
            assertEquals(Set.of(share(a, 300), share(former, 700)),
                    Set.copyOf(FinanceTestFixture.expenseVersions(fixture, group.id).get(2).shares()));
        });
    }

    @Test
    void removalCommitsACompleteDeletedCopyAndIsFinal() {
        runExpenseTest(fixture -> {
            Group group = Group.open(fixture);
            UUID a = group.actor(MembershipState.ACTIVE);
            UUID former = group.actor(MembershipState.REMOVED);
            ExpenseVersion seeded = group.expense(SplitStrategy.FIXED, List.of(share(a, 1), share(former, 899)));

            CommittedExpense removed = success(remove(fixture, group, seeded.key(), SEEDED));

            assertEquals(new FinancialRevision(SEEDED + 1), removed.revision());
            assertEquals(List.of(seeded, seeded.tombstoneAt(removed.revision())),
                    FinanceTestFixture.expenseVersions(fixture, group.id));
            assertJournal(fixture, group, List.of("create", "delete"));
            CommittedState afterRemoval = FinanceTestFixture.committedState(fixture);
            for (long expected : List.of(SEEDED, SEEDED + 1)) {
                assertEquals(Result.err(new ExpenseFailure.ExpenseNotFound()),
                        correct(fixture, group, seeded.key(), expected, equal(1000, List.of(a))));
                assertEquals(Result.err(new ExpenseFailure.ExpenseNotFound()),
                        remove(fixture, group, seeded.key(), expected));
            }
            assertEquals(afterRemoval, FinanceTestFixture.committedState(fixture));
        });
    }

    @Test
    void correctionAndRemovalRequireAnOpenRootAndNeverCreateOne() {
        runExpenseTest(fixture -> {
            Group missing = new Group(fixture, UUID.randomUUID());
            UUID key = UUID.randomUUID();
            assertEquals(Result.err(new ExpenseFailure.GroupNotReady()),
                    correct(fixture, missing, key, SEEDED, equal(1, List.of(missing.payer))));
            assertEquals(Result.err(new ExpenseFailure.GroupNotReady()), remove(fixture, missing, key, SEEDED));
            assertEquals(CommittedState.empty(), FinanceTestFixture.committedState(fixture));

            List<Group> groups = new ArrayList<>();
            List<UUID> keys = new ArrayList<>();
            for (FinancialGroupState state : List.of(FinancialGroupState.PROVISIONING, FinancialGroupState.CLOSED,
                    FinancialGroupState.ARCHIVED)) {
                Group group = Group.seeded(fixture, state);
                groups.add(group);
                keys.add(group.expense(SplitStrategy.FIXED, List.of(share(group.payer, 5))).key());
            }
            CommittedState before = FinanceTestFixture.committedState(fixture);
            List<ExpenseFailure> expected = List.of(new ExpenseFailure.GroupNotReady(),
                    new ExpenseFailure.GroupNotOpen(), new ExpenseFailure.GroupNotOpen());
            for (int index = 0; index < groups.size(); index++) {
                Group group = groups.get(index);
                assertEquals(Result.err(expected.get(index)), correct(fixture, group, keys.get(index), SEEDED,
                        equal(5, List.of(group.payer))));
                assertEquals(Result.err(expected.get(index)), remove(fixture, group, keys.get(index), SEEDED));
            }
            assertEquals(before, FinanceTestFixture.committedState(fixture));
        });
    }

    /**
     * The payer leaves and rejoins through the real projection service (decision F2): while
     * removed, their correction is rejected without effect; once the rejoin is committed, the same
     * correction succeeds against the unchanged expense.
     */
    @Test
    void aPayerWhoRejoinsThroughTheProjectionMayCorrectTheirExpenseAgain() {
        runExpenseTest(fixture -> {
            Group group = Group.open(fixture);
            UUID key = group.expense(SplitStrategy.FIXED, List.of(share(group.payer, 10))).key();
            ExpenseInput correction = equal("Corrected", null, 10, List.of(group.payer));

            assertEquals(MembershipOutcome.SUPERSEDED,
                    ProjectionDispatch.apply(fixture, group.id, group.payer, 2, MembershipState.REMOVED));
            CommittedState removed = FinanceTestFixture.committedState(fixture);
            assertEquals(Result.err(new ExpenseFailure.ActorInactive()),
                    correct(fixture, group, key, SEEDED, correction));
            assertEquals(removed, FinanceTestFixture.committedState(fixture));

            assertEquals(MembershipOutcome.SUPERSEDED,
                    ProjectionDispatch.apply(fixture, group.id, group.payer, 3, MembershipState.ACTIVE));
            assertEquals(new CommittedExpense(group.id, key, new FinancialRevision(SEEDED + 1)),
                    success(correct(fixture, group, key, SEEDED, correction)));
            assertJournal(fixture, group, List.of("create", "update"));
        });
    }

    private void runExpenseTest(TestCallbacks.Action<IntegrationTestContext> test) {
        runTest(test, ProductionEntityScanConfiguration.class, IdentityTestConfiguration.class,
                GroupEvidenceTestConfiguration.class);
    }

    private static Result<CommittedExpense, ExpenseFailure> correct(IntegrationTestContext fixture, Group group,
            UUID key, long expected, ExpenseInput input) {
        return withUser(group.payer, () -> withMembership(group.id, () -> dispatcher(fixture).dispatch(
                ExpenseCorrectionService.class, service -> service.correct(new CorrectExpenseCommand(group.id, key,
                        Result.ok(new FinancialRevision(expected)), input)))));
    }

    private static Result<CommittedExpense, ExpenseFailure> remove(IntegrationTestContext fixture, Group group,
            UUID key, long expected) {
        return withUser(group.payer, () -> withMembership(group.id, () -> dispatcher(fixture).dispatch(
                ExpenseRemovalService.class, service -> service.remove(new RemoveExpenseCommand(group.id, key,
                        Result.ok(new FinancialRevision(expected)))))));
    }

    private static OperationDispatcher dispatcher(IntegrationTestContext fixture) {
        return fixture.context().getBean(OperationDispatcher.class);
    }

    private static void assertJournal(IntegrationTestContext fixture, Group group, List<String> kinds)
            throws SQLException {
        List<ChangeRecordsRecord> journal = FinanceTestFixture.changeRecords(fixture, group.id);
        List<String> recorded = new ArrayList<>();
        for (ChangeRecordsRecord entry : journal) {
            recorded.add(entry.getKind().getLiteral());
            assertEquals(group.payer, entry.getActorId(), "the payer authors every entry");
        }
        assertEquals(kinds, recorded);
    }

    /** A seeded root at revision {@value #SEEDED} with an active payer. */
    private static final class Group {

        final IntegrationTestContext fixture;
        final UUID id;
        final UUID payer = UUID.randomUUID();

        Group(IntegrationTestContext fixture, UUID id) {
            this.fixture = fixture;
            this.id = id;
        }

        static Group open(IntegrationTestContext fixture) throws SQLException {
            return seeded(fixture, FinancialGroupState.OPEN);
        }

        static Group seeded(IntegrationTestContext fixture, FinancialGroupState state) throws SQLException {
            Group group = new Group(fixture, UUID.randomUUID());
            FinanceTestFixture.seedRoot(fixture, group.id, state, SEEDED);
            FinanceTestFixture.seedActor(fixture, new FinancialActor(group.id, group.payer, MembershipState.ACTIVE, 1));
            return group;
        }

        UUID actor(MembershipState state) throws SQLException {
            UUID user = UUID.randomUUID();
            FinanceTestFixture.seedActor(fixture, new FinancialActor(id, user, state, 1));
            return user;
        }

        /** Seeds an expense paid by the payer, created at revision {@value #SEEDED}. */
        ExpenseVersion expense(SplitStrategy strategy, List<Allocation> shares) throws SQLException {
            ExpenseVersion version = version(id, UUID.randomUUID(), SEEDED, payer, strategy, shares);
            FinanceTestFixture.seedExpense(fixture, version, ChangeKind.CREATE);
            return version;
        }
    }
}

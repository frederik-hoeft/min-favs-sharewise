package de.hsh.favs.sharewise.finance.internal.expense;

import static de.hsh.favs.sharewise.finance.internal.expense.ExpenseTestValues.equal;
import static de.hsh.favs.sharewise.finance.internal.expense.ExpenseTestValues.share;
import static de.hsh.favs.sharewise.finance.internal.expense.ExpenseTestValues.success;
import static de.hsh.favs.sharewise.finance.internal.expense.ExpenseTestValues.version;
import static de.hsh.favs.sharewise.testsupport.groups.GroupEvidenceTestFixture.withMembership;
import static de.hsh.favs.sharewise.testsupport.identity.IdentityTestFixture.withUser;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import de.hsh.favs.sharewise.finance.internal.actor.FinancialActor;
import de.hsh.favs.sharewise.finance.internal.actor.MembershipState;
import de.hsh.favs.sharewise.finance.internal.group.FinancialGroupState;
import de.hsh.favs.sharewise.finance.internal.group.FinancialRevision;
import de.hsh.favs.sharewise.finance.internal.history.ChangeKind;
import de.hsh.favs.sharewise.finance.internal.history.ExpenseVersion;
import de.hsh.favs.sharewise.finance.internal.history.SplitStrategy;
import de.hsh.favs.sharewise.finance.internal.persistence.FinanceFaultTriggers;
import de.hsh.favs.sharewise.finance.internal.persistence.FinanceTestFixture;
import de.hsh.favs.sharewise.finance.internal.persistence.FinanceTestFixture.CommittedState;
import de.hsh.favs.sharewise.shared.infra.di.OperationDispatcher;
import de.hsh.favs.sharewise.shared.result.Result;
import de.hsh.favs.sharewise.shared.validation.ValidationError;
import de.hsh.favs.sharewise.testsupport.e2e.E2ETestBase;
import de.hsh.favs.sharewise.testsupport.execution.TestCallbacks;
import de.hsh.favs.sharewise.testsupport.groups.GroupEvidenceTestConfiguration;
import de.hsh.favs.sharewise.testsupport.identity.IdentityTestConfiguration;
import de.hsh.favs.sharewise.testsupport.integration.IntegrationTestContext;
import de.hsh.favs.sharewise.testsupport.postgres.ProductionEntityScanConfiguration;
import de.hsh.favs.sharewise.testsupport.transactions.CommitFailures;
import java.util.List;
import java.util.UUID;
import java.util.stream.Stream;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

/**
 * Unexpected failures of creation, correction and removal, dispatched as production operations
 * against PostgreSQL (EXM-T18, and T19 at the service boundary). Test-only triggers fail the
 * operation's own statements once the root was advanced, the version, a share or the journal entry
 * was written; a transaction listener fails the physical commit. Each failure propagates, leaves the
 * complete committed Finance state unchanged, and the next success uses the revision the failed
 * attempt would have used.
 */
@Tag("e2e")
class ExpenseFailureE2E extends E2ETestBase {

    private static final long HEAD = 4;

    enum Operation {
        CREATE, CORRECT, REMOVE
    }

    static Stream<Arguments> faults() {
        return Stream.of(Operation.values()).flatMap(operation -> Stream.of(FinanceFaultTriggers.Point.ADVANCED_REVISION,
                FinanceFaultTriggers.Point.VERSION, FinanceFaultTriggers.Point.SHARES, FinanceFaultTriggers.Point.JOURNAL)
                .map(point -> Arguments.of(operation, point)));
    }

    @ParameterizedTest
    @MethodSource("faults")
    void aFailureAfterAnyWriteLeavesNoTraceAndTheNextSuccessUsesTheSameRevision(Operation operation,
            FinanceFaultTriggers.Point point) {
        runFailureTest(fixture -> {
            Group group = Group.open(fixture);
            CommittedState before = FinanceTestFixture.committedState(fixture);

            FinanceFaultTriggers.arm(fixture, point);
            RuntimeException failure = assertThrows(RuntimeException.class, () -> group.run(operation));
            assertTrue(causes(failure).contains("test fault"), () -> "unexpected failure: " + causes(failure));
            assertEquals(before, FinanceTestFixture.committedState(fixture));

            FinanceFaultTriggers.disarm(fixture, point);
            FinancialRevision next = new FinancialRevision(HEAD + 1);
            assertEquals(next, success(group.run(operation)).revision());
            ExpenseVersion written = FinanceTestFixture.expenseVersions(fixture, group.id).stream()
                    .filter(version -> version.revision().equals(next)).findFirst().orElseThrow();
            assertEquals(2, written.shares().size());
        });
    }

    @Test
    void aFailedCommitIsNeitherReportedAsSuccessNorRetried() {
        runFailureTest(fixture -> {
            Group group = Group.open(fixture);
            CommittedState before = FinanceTestFixture.committedState(fixture);
            long seeded = FinanceFaultTriggers.journalAttempts(fixture);

            IllegalStateException expected = CommitFailures.failNextCommit(fixture);
            assertSame(expected, assertThrows(IllegalStateException.class, () -> group.run(Operation.CREATE)));
            assertEquals(seeded + 1, FinanceFaultTriggers.journalAttempts(fixture), "exactly one attempt");
            assertEquals(before, FinanceTestFixture.committedState(fixture));

            assertEquals(new FinancialRevision(HEAD + 1), success(group.run(Operation.CREATE)).revision());
            assertEquals(seeded + 2, FinanceFaultTriggers.journalAttempts(fixture));
        });
    }

    private void runFailureTest(TestCallbacks.Action<IntegrationTestContext> test) {
        runTestWithSchema(FinanceFaultTriggers.DDL, test, ProductionEntityScanConfiguration.class,
                IdentityTestConfiguration.class, GroupEvidenceTestConfiguration.class);
    }

    /** The messages of the failure and all its causes. */
    private static String causes(Throwable failure) {
        StringBuilder messages = new StringBuilder();
        for (Throwable cause = failure; cause != null; cause = cause.getCause()) {
            messages.append(cause.getClass().getName()).append(": ").append(cause.getMessage()).append('\n');
        }
        return messages.toString();
    }

    /**
     * An open root at revision {@value #HEAD} with an active payer and an active participant, and an
     * expense of the payer, shared by both, whose latest version is the head.
     */
    private static final class Group {

        final IntegrationTestContext fixture;
        final UUID id = UUID.randomUUID();
        final UUID payer = UUID.randomUUID();
        final UUID participant = UUID.randomUUID();
        final UUID key = UUID.randomUUID();

        private Group(IntegrationTestContext fixture) {
            this.fixture = fixture;
        }

        static Group open(IntegrationTestContext fixture) throws Exception {
            Group group = new Group(fixture);
            FinanceTestFixture.seedRoot(fixture, group.id, FinancialGroupState.OPEN, HEAD);
            for (UUID actor : List.of(group.payer, group.participant)) {
                FinanceTestFixture.seedActor(fixture, new FinancialActor(group.id, actor, MembershipState.ACTIVE, 1));
            }
            FinanceTestFixture.seedExpense(fixture, version(group.id, group.key, HEAD, group.payer, SplitStrategy.EQUAL,
                    List.of(share(group.payer, 15), share(group.participant, 15))), ChangeKind.CREATE);
            return group;
        }

        /** Runs the operation as the payer; every operation writes two shares. */
        Result<CommittedExpense, ExpenseFailure> run(Operation operation) {
            ExpenseInput input = equal(40, List.of(payer, participant));
            Result<FinancialRevision, ValidationError> expected = Result.ok(new FinancialRevision(HEAD));
            OperationDispatcher dispatcher = fixture.context().getBean(OperationDispatcher.class);
            return withUser(payer, () -> withMembership(id, () -> switch (operation) {
                case CREATE -> dispatcher.dispatch(ExpenseCreationService.class,
                        service -> service.create(new CreateExpenseCommand(id, input)));
                case CORRECT -> dispatcher.dispatch(ExpenseCorrectionService.class,
                        service -> service.correct(new CorrectExpenseCommand(id, key, expected, input)));
                case REMOVE -> dispatcher.dispatch(ExpenseRemovalService.class,
                        service -> service.remove(new RemoveExpenseCommand(id, key, expected)));
            }));
        }
    }
}

package de.hsh.favs.sharewise.finance.internal.expense;

import static de.hsh.favs.sharewise.finance.internal.expense.ExpenseTestValues.equal;
import static de.hsh.favs.sharewise.finance.internal.expense.ExpenseTestValues.share;
import static de.hsh.favs.sharewise.finance.internal.expense.ExpenseTestValues.version;
import static de.hsh.favs.sharewise.testsupport.groups.GroupEvidenceTestFixture.withRole;
import static de.hsh.favs.sharewise.testsupport.identity.IdentityTestFixture.withUser;
import static org.junit.jupiter.api.Assertions.assertEquals;

import de.hsh.favs.sharewise.finance.internal.accounting.Allocation;
import de.hsh.favs.sharewise.finance.internal.actor.FinancialActor;
import de.hsh.favs.sharewise.finance.internal.actor.MembershipState;
import de.hsh.favs.sharewise.finance.internal.group.FinancialGroupState;
import de.hsh.favs.sharewise.finance.internal.group.FinancialRevision;
import de.hsh.favs.sharewise.finance.internal.history.ChangeKind;
import de.hsh.favs.sharewise.finance.internal.history.ExpenseVersion;
import de.hsh.favs.sharewise.finance.internal.history.SplitStrategy;
import de.hsh.favs.sharewise.finance.internal.mutation.CommittedMutation;
import de.hsh.favs.sharewise.finance.internal.mutation.MonetaryFailure;
import de.hsh.favs.sharewise.finance.internal.persistence.FinanceTestFixture;
import de.hsh.favs.sharewise.groups.GroupRole;
import de.hsh.favs.sharewise.shared.result.Result;
import de.hsh.favs.sharewise.shared.validation.ValidationError;
import de.hsh.favs.sharewise.testsupport.integration.IntegrationTestBase;
import de.hsh.favs.sharewise.testsupport.integration.IntegrationTestContext;
import de.hsh.favs.sharewise.testsupport.integration.IntegrationTestScope;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Stream;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.MethodSource;

/**
 * Correction and removal on PostgreSQL, each as the single segment of a rollback-only operation with
 * its state seeded beforehand (EXM-T08, T11 and T12): the copy of stored shares, the payer rule, and
 * the expected revision compared with the expense rather than with the group head. Every rejection is
 * observed to have written nothing.
 */
@Tag("integration")
class ExpenseCorrectionAndRemovalIT extends IntegrationTestBase {

    private static final UUID PAYER = UUID.fromString("20000000-0000-4000-8000-000000000001");
    private static final UUID OTHER = UUID.fromString("20000000-0000-4000-8000-000000000002");
    private static final UUID A = UUID.fromString("20000000-0000-4000-8000-00000000000a");
    private static final UUID B = UUID.fromString("20000000-0000-4000-8000-00000000000b");
    private static final UUID C = UUID.fromString("20000000-0000-4000-8000-00000000000c");
    private static final long LATEST = 3;
    private static final long HEAD = 5;
    private static final List<Allocation> DEFAULT_SHARES = List.of(share(A, 500), share(B, 500));

    enum Operation {
        CORRECT, REMOVE
    }

    @Test
    void anEquivalentSplitKeepsTheStoredRemainderDistribution() {
        Group group = new Group();
        // Today's algorithm gives the remainder to A, the lowest ID; this stored version gave it to C.
        List<Allocation> stored = List.of(share(A, 333), share(B, 333), share(C, 334));
        CommittedMutation committed = success(group, PAYER, GroupRole.MEMBER, Operation.CORRECT, LATEST,
                group.seeded(stored), equal("Lunch", "Only the description changes", 1000, List.of(C, B, A)),
                scope -> assertEquals(Set.copyOf(stored), group.sharesAt(scope, HEAD + 1)));
        assertEquals(new FinancialRevision(HEAD + 1), committed.revision());
    }

    @Test
    void aChangedTotalRecalculatesTheShares() {
        Group group = new Group();
        success(group, PAYER, GroupRole.MEMBER, Operation.CORRECT, LATEST,
                group.seeded(List.of(share(A, 333), share(B, 333), share(C, 334))), equal(1001, List.of(A, B, C)),
                scope -> assertEquals(Set.of(share(A, 334), share(B, 334), share(C, 333)), group.sharesAt(scope,
                        HEAD + 1)));
    }

    @ParameterizedTest
    @EnumSource(Operation.class)
    void onlyThePayerMayChangeAnExpenseWhileTheyAreActive(Operation operation) {
        Group byMember = new Group();
        rejected(byMember, OTHER, GroupRole.MEMBER, operation, LATEST, byMember.seeded(),
                new MonetaryFailure.PayerRequired());
        Group byAdministrator = new Group();
        rejected(byAdministrator, OTHER, GroupRole.ADMIN, operation, LATEST, byAdministrator.seeded(),
                new MonetaryFailure.PayerRequired());

        Group whileInactive = new Group();
        rejected(whileInactive, PAYER, GroupRole.MEMBER, operation, LATEST,
                whileInactive.seeded(DEFAULT_SHARES, new FinancialActor(whileInactive.id, PAYER,
                        MembershipState.REMOVED, 2)), new MonetaryFailure.ActorInactive());

        // The payer's latest membership fact is a rejoin after a removal.
        Group rejoined = new Group();
        success(rejoined, PAYER, GroupRole.MEMBER, operation, LATEST, rejoined.seeded(DEFAULT_SHARES,
                new FinancialActor(rejoined.id, PAYER, MembershipState.ACTIVE, 3)), equal(1000, List.of(A)),
                scope -> { });
    }

    static Stream<Arguments> expectedRevisions() {
        return Stream.of(Operation.values()).flatMap(operation -> Stream.of(
                Arguments.of(operation, LATEST - 1), Arguments.of(operation, LATEST + 1),
                Arguments.of(operation, HEAD), Arguments.of(operation, HEAD + 1)));
    }

    /** Another expense advanced the group head to {@value #HEAD} after this one's latest version. */
    @ParameterizedTest
    @MethodSource("expectedRevisions")
    void anyRevisionButTheExpensesLatestConflicts(Operation operation, long expected) {
        Group group = new Group();
        rejected(group, PAYER, GroupRole.MEMBER, operation, expected, group.seeded(),
                new MonetaryFailure.ExpenseVersionConflict());
    }

    @ParameterizedTest
    @EnumSource(Operation.class)
    void theLatestRevisionSucceedsAlthoughOtherExpensesAdvancedTheHead(Operation operation) {
        Group group = new Group();
        CommittedMutation committed = success(group, PAYER, GroupRole.MEMBER, operation, LATEST, group.seeded(),
                equal(1000, List.of(A)), scope -> { });
        assertEquals(new FinancialRevision(HEAD + 1), committed.revision());
    }

    private CommittedMutation success(Group group, UUID caller, GroupRole role, Operation operation, long expected,
            IntegrationTestContext.DatabaseSeed seed, ExpenseInput input, ScopeAssertion afterwards) {
        CommittedMutation[] committed = new CommittedMutation[1];
        run(group, caller, role, operation, expected, seed, input, (result, scope) -> {
            committed[0] = ExpenseTestValues.success(result);
            assertEquals(HEAD + 1, group.head(scope));
            assertEquals(group.seededVersions + 1, group.versionCount(scope));
            afterwards.accept(scope);
        });
        return committed[0];
    }

    private void rejected(Group group, UUID caller, GroupRole role, Operation operation, long expected,
            IntegrationTestContext.DatabaseSeed seed, MonetaryFailure failure) {
        run(group, caller, role, operation, expected, seed, equal(1000, List.of(A)), (result, scope) -> {
            assertEquals(Result.err(failure), result);
            assertEquals(HEAD, group.head(scope));
            assertEquals(group.seededVersions, group.versionCount(scope));
        });
    }

    private void run(Group group, UUID caller, GroupRole role, Operation operation, long expected,
            IntegrationTestContext.DatabaseSeed seed, ExpenseInput input, ResultAssertion assertion) {
        Result<FinancialRevision, ValidationError> revision =
                Result.ok(new FinancialRevision(expected));
        withUser(caller, () -> withRole(group.id, role, () -> {
            switch (operation) {
                case CORRECT -> runServiceTest(ExpenseCorrectionService.class, (service, scope) -> {
                    scope.seed(seed);
                    assertion.accept(service.correct(new CorrectExpenseCommand(group.id, group.key, revision, input)),
                            scope);
                });
                case REMOVE -> runServiceTest(ExpenseRemovalService.class, (service, scope) -> {
                    scope.seed(seed);
                    assertion.accept(service.remove(new RemoveExpenseCommand(group.id, group.key, revision)), scope);
                });
            }
            return null;
        }));
    }

    @FunctionalInterface
    private interface ResultAssertion {
        void accept(Result<CommittedMutation, MonetaryFailure> result, IntegrationTestScope scope) throws Exception;
    }

    @FunctionalInterface
    private interface ScopeAssertion {
        void accept(IntegrationTestScope scope) throws Exception;
    }

    /**
     * A group whose expense has its latest version at {@value #LATEST}, followed by another expense
     * at revision 4 and its correction at the head {@value #HEAD}.
     */
    private static final class Group {

        final UUID id = UUID.randomUUID();
        final UUID key = UUID.randomUUID();
        final int seededVersions = 4;

        IntegrationTestContext.DatabaseSeed seeded() {
            return seeded(DEFAULT_SHARES);
        }

        IntegrationTestContext.DatabaseSeed seeded(List<Allocation> latestShares) {
            return seeded(latestShares, new FinancialActor(id, PAYER, MembershipState.ACTIVE, 1));
        }

        IntegrationTestContext.DatabaseSeed seeded(List<Allocation> latestShares, FinancialActor payer) {
            return connection -> {
                FinanceTestFixture.seedRoot(connection, id, FinancialGroupState.OPEN, HEAD);
                FinanceTestFixture.seedActor(connection, payer);
                for (UUID actor : List.of(OTHER, A, B, C)) {
                    FinanceTestFixture.seedActor(connection, new FinancialActor(id, actor, MembershipState.ACTIVE, 1));
                }
                FinanceTestFixture.seedExpense(connection, version(id, key, 1, PAYER, SplitStrategy.FIXED,
                        List.of(share(A, 1000))), ChangeKind.CREATE);
                FinanceTestFixture.seedExpense(connection, version(id, key, LATEST, PAYER, SplitStrategy.EQUAL,
                        latestShares), ChangeKind.UPDATE);
                UUID other = UUID.randomUUID();
                ExpenseVersion created = version(id, other, 4, OTHER, SplitStrategy.FIXED, List.of(share(B, 5)));
                FinanceTestFixture.seedExpense(connection, created, ChangeKind.CREATE);
                FinanceTestFixture.seedExpense(connection, version(id, other, HEAD, OTHER, SplitStrategy.FIXED,
                        List.of(share(C, 5))), ChangeKind.UPDATE);
            };
        }

        long head(IntegrationTestScope scope) {
            return scope.inspect(db -> db.queryForObject(
                    "select current_revision from finance.groups where id = ?", Long.class, id));
        }

        long versionCount(IntegrationTestScope scope) {
            return scope.inspect(db -> db.queryForObject(
                    "select count(*) from finance.expenses e join finance.change_records r"
                    + " on r.group_id = e.group_id and r.revision = e.revision where e.group_id = ?", Long.class, id));
        }

        Set<Allocation> sharesAt(IntegrationTestScope scope, long revision) {
            return Set.copyOf(scope.inspect(db -> db.query(
                    "select participant_id, amount_minor from finance.allocations"
                    + " where group_id = ? and expense_key = ? and expense_revision = ?",
                    (row, index) -> share(row.getObject(1, UUID.class), row.getInt(2)), id, key, revision)));
        }
    }
}

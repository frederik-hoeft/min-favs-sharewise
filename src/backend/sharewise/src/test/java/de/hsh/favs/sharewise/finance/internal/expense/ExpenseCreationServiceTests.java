package de.hsh.favs.sharewise.finance.internal.expense;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;

import de.hsh.favs.sharewise.finance.internal.accounting.Allocation;
import de.hsh.favs.sharewise.finance.internal.accounting.ExpenseAmount;
import de.hsh.favs.sharewise.finance.internal.actor.FinancialActor;
import de.hsh.favs.sharewise.finance.internal.actor.MembershipState;
import de.hsh.favs.sharewise.finance.internal.group.FinancialGroup;
import de.hsh.favs.sharewise.finance.internal.group.FinancialGroupState;
import de.hsh.favs.sharewise.finance.internal.group.FinancialRevision;
import de.hsh.favs.sharewise.finance.internal.history.ChangeKind;
import de.hsh.favs.sharewise.finance.internal.history.ExpenseVersion;
import de.hsh.favs.sharewise.finance.internal.history.SplitStrategy;
import de.hsh.favs.sharewise.finance.internal.testing.RecordingFinanceStores;
import de.hsh.favs.sharewise.groups.GroupAuthorizationFailure;
import de.hsh.favs.sharewise.groups.GroupRole;
import de.hsh.favs.sharewise.identity.UnauthenticatedCallerException;
import de.hsh.favs.sharewise.shared.result.Result;
import java.math.BigInteger;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/**
 * Creation protocol over recording fakes (EXM-T14 for creation): admission and validation before
 * any segment, the failure table's order under the root lock, no write before every check passed,
 * exactly one revision advancement, and no effect on any rejection.
 */
class ExpenseCreationServiceTests {

    private static final UUID GROUP = UUID.fromString("10000000-0000-4000-8000-000000000001");
    private static final UUID OTHER_GROUP = UUID.fromString("10000000-0000-4000-8000-000000000002");
    private static final UUID CALLER = UUID.fromString("20000000-0000-4000-8000-000000000001");
    private static final UUID ALICE = UUID.fromString("20000000-0000-4000-8000-000000000002");
    private static final UUID BOB = UUID.fromString("20000000-0000-4000-8000-000000000003");
    private static final UUID LEFT = UUID.fromString("20000000-0000-4000-8000-000000000004");
    private static final UUID ELSEWHERE = UUID.fromString("20000000-0000-4000-8000-000000000005");
    private static final UUID UNKNOWN = UUID.fromString("20000000-0000-4000-8000-000000000006");
    private static final FinancialRevision HEAD = new FinancialRevision(4);
    private static final List<String> CALLER_CHECKED =
            List.of("begin", "groups.lockExisting", "actors.find");
    private static final List<String> PARTICIPANTS_CHECKED =
            List.of("begin", "groups.lockExisting", "actors.find", "actors.findStates");

    private final RecordingFinanceStores stores = new RecordingFinanceStores();

    @BeforeEach
    void seedGroup() {
        seedRoot(FinancialGroupState.OPEN);
        stores.seedRoot(new FinancialGroup(OTHER_GROUP, FinancialGroupState.OPEN, new FinancialRevision(0)));
        for (UUID active : List.of(CALLER, ALICE, BOB)) {
            stores.seedActor(new FinancialActor(GROUP, active, MembershipState.ACTIVE, 1));
        }
        stores.seedActor(new FinancialActor(GROUP, LEFT, MembershipState.REMOVED, 2));
        stores.seedActor(new FinancialActor(OTHER_GROUP, ELSEWHERE, MembershipState.ACTIVE, 1));
    }

    @Test
    void createsAnEqualExpensePaidByTheCallerInOneSegmentAtTheNextRevision() {
        ExpenseInput input = new ExpenseInput("  Groceries ", " \n", integer(1001), "equal",
                List.of(BOB.toString(), ALICE.toString()), null);

        CommittedExpense committed = success(create(TestCaller.member(CALLER, GROUP), input));

        UUID key = UUID.fromString("00000000-0000-7000-8000-000000000001");
        assertEquals(new CommittedExpense(GROUP, key, HEAD.next()), committed);
        assertEquals(List.of("begin", "groups.lockExisting", "actors.find", "actors.findStates",
                "history.newExpenseKey", "groups.advanceRevision", "history.append", "COMMIT"), stores.journal());
        // The caller pays without participating; the calculator gives the remainder to the lowest ID, not the first.
        assertEquals(List.of(new ExpenseVersion(GROUP, key, HEAD.next(), CALLER, "Groceries", null,
                new ExpenseAmount(1001), SplitStrategy.EQUAL, false,
                List.of(share(ALICE, 501), share(BOB, 500)))), stores.versions());
        assertEquals(List.of(new RecordingFinanceStores.ChangeRecord(GROUP, HEAD.next(), ChangeKind.CREATE, CALLER,
                key)), stores.changeRecords());
        assertEquals(HEAD.next(), stores.root(GROUP).orElseThrow().currentRevision());
    }

    @Test
    void createsAFixedExpenseWithTheCallerAsAParticipantForAnyGroupRole() {
        ExpenseInput input = new ExpenseInput("Rent", " Flat, December\r\n", integer(900), "fixed", null,
                List.of(new ExpenseInput.Share(CALLER.toString(), integer(0)),
                        new ExpenseInput.Share(ALICE.toString(), integer(900))));
        TestCaller administrator = new TestCaller(Optional.of(CALLER), Map.of(GROUP, GroupRole.ADMIN));

        CommittedExpense committed = success(create(administrator, input));

        assertEquals(List.of(new ExpenseVersion(GROUP, committed.key(), HEAD.next(), CALLER, "Rent",
                "Flat, December", new ExpenseAmount(900), SplitStrategy.FIXED, false,
                List.of(share(CALLER, 0), share(ALICE, 900)))), stores.versions());
    }

    @Test
    void consecutiveCreationsReceiveDistinctKeysAndConsecutiveRevisions() {
        CommittedExpense first = success(create(TestCaller.member(CALLER, GROUP), equal(ALICE)));
        CommittedExpense second = success(create(TestCaller.member(CALLER, GROUP), equal(ALICE)));

        assertEquals(HEAD.next(), first.revision());
        assertEquals(HEAD.next().next(), second.revision());
        assertEquals(2, stores.versions().stream().map(ExpenseVersion::key).distinct().count());
    }

    @Test
    void missingEvidenceIsReportedBeforeInvalidInputAndWithoutASegment() {
        ExpenseInput invalid = new ExpenseInput(null, null, null, null, null, null);
        stores.seedRoot(new FinancialGroup(GROUP, FinancialGroupState.PROVISIONING, HEAD));

        assertEquals(Result.err(new ExpenseFailure.NotAdmitted(new GroupAuthorizationFailure.AttestationRequired(
                TestCaller.requirement(GROUP)))), create(TestCaller.member(CALLER, OTHER_GROUP), invalid));
        assertEquals(Result.err(new ExpenseFailure.NotAdmitted(new GroupAuthorizationFailure.Unauthenticated())),
                create(TestCaller.anonymous(), invalid));
        assertEquals(List.of(), stores.journal());
    }

    @Test
    void invalidInputIsReportedBeforeAnyStateAndWithoutASegment() {
        stores.seedRoot(new FinancialGroup(GROUP, FinancialGroupState.PROVISIONING, HEAD));

        Result<CommittedExpense, ExpenseFailure> result = create(TestCaller.member(CALLER, GROUP),
                new ExpenseInput("Lunch", null, integer(0), "equal", List.of(UNKNOWN.toString()), null));

        ExpenseFailure.InvalidInput invalid = assertInstanceOf(ExpenseFailure.InvalidInput.class, failure(result));
        assertEquals(List.of("totalAmountMinor:out_of_range"), invalid.errors().errors().stream()
                .map(error -> error.field() + ":" + error.code()).toList());
        assertEquals(List.of(), stores.journal());
    }

    @Test
    void aMissingOrProvisioningRootIsNotReadyBeforeEveryOtherStateCheck() {
        UUID missing = UUID.fromString("10000000-0000-4000-8000-000000000009");
        assertRejected(new ExpenseFailure.GroupNotReady(), List.of("begin", "groups.lockExisting"),
                createIn(missing, TestCaller.member(UNKNOWN, missing), equal(UNKNOWN)));
        assertEquals(Optional.empty(), stores.root(missing), "Operations never create a root");

        seedRoot(FinancialGroupState.PROVISIONING);
        assertRejected(new ExpenseFailure.GroupNotReady(), List.of("begin", "groups.lockExisting"),
                create(TestCaller.member(LEFT, GROUP), equal(UNKNOWN)));
    }

    @ParameterizedTest
    @EnumSource(value = FinancialGroupState.class, names = {"CLOSED", "ARCHIVED"})
    void aGroupThatIsNotOpenRejectsCreationBeforeActorChecks(FinancialGroupState state) {
        seedRoot(state);

        assertRejected(new ExpenseFailure.GroupNotOpen(), List.of("begin", "groups.lockExisting"),
                create(TestCaller.member(LEFT, GROUP), equal(UNKNOWN)));
    }

    @Test
    void theCallerMustBeAnActiveActorBeforeParticipantsAreChecked() {
        assertRejected(new ExpenseFailure.ActorNotReady(), CALLER_CHECKED,
                create(TestCaller.member(UNKNOWN, GROUP), equal(LEFT)));
        assertRejected(new ExpenseFailure.ActorInactive(), CALLER_CHECKED,
                create(TestCaller.member(LEFT, GROUP), equal(UNKNOWN)));
        // An active actor of another group is not an actor of this one.
        assertRejected(new ExpenseFailure.ActorNotReady(), CALLER_CHECKED,
                create(TestCaller.member(ELSEWHERE, GROUP), equal(ALICE)));
    }

    @Test
    void everyParticipantMustBeAnActiveActorOfTheGroupAndUnknownTakesPrecedence() {
        assertRejected(new ExpenseFailure.ActorNotReady(), PARTICIPANTS_CHECKED,
                create(TestCaller.member(CALLER, GROUP), equal(ALICE, UNKNOWN)));
        assertRejected(new ExpenseFailure.ActorNotReady(), PARTICIPANTS_CHECKED,
                create(TestCaller.member(CALLER, GROUP), equal(ELSEWHERE)));
        assertRejected(new ExpenseFailure.ActorInactive(), PARTICIPANTS_CHECKED,
                create(TestCaller.member(CALLER, GROUP), equal(ALICE, LEFT)));
        assertRejected(new ExpenseFailure.ActorNotReady(), PARTICIPANTS_CHECKED,
                create(TestCaller.member(CALLER, GROUP), equal(LEFT, UNKNOWN)));
        assertRejected(new ExpenseFailure.ActorNotReady(), PARTICIPANTS_CHECKED,
                create(TestCaller.member(CALLER, GROUP), equal(UNKNOWN, LEFT)));
    }

    @Test
    void aFailedAppendPropagatesAndRollsBackTheAdvancedRevision() {
        IllegalStateException failure = new IllegalStateException("append failed");
        stores.failOn("history.append", failure);

        assertSame(failure, assertThrows(IllegalStateException.class,
                () -> create(TestCaller.member(CALLER, GROUP), equal(ALICE))));

        assertEquals(List.of("begin", "groups.lockExisting", "actors.find", "actors.findStates",
                "history.newExpenseKey", "groups.advanceRevision", "history.append", "failed"), stores.journal());
        assertUnchanged();
    }

    @Test
    void admittedEvidenceWithoutAnIdentityIsAContractViolation() {
        TestCaller inconsistent = new TestCaller(Optional.empty(), Map.of(GROUP, GroupRole.MEMBER));
        ExpenseMutationProtocol protocol = new ExpenseMutationProtocol(inconsistent.identity(),
                new TestCaller(Optional.of(CALLER), Map.of(GROUP, GroupRole.MEMBER)).authorization(),
                stores.transactions(), stores.groups(), stores.actors(), stores.history());

        assertThrows(UnauthenticatedCallerException.class, () ->
                new ExpenseCreationService(protocol, stores.history()).create(new CreateExpenseCommand(GROUP,
                        equal(ALICE))));
        assertEquals(List.of(), stores.journal());
    }

    private Result<CommittedExpense, ExpenseFailure> create(TestCaller caller, ExpenseInput input) {
        return createIn(GROUP, caller, input);
    }

    private Result<CommittedExpense, ExpenseFailure> createIn(UUID group, TestCaller caller, ExpenseInput input) {
        ExpenseMutationProtocol protocol = new ExpenseMutationProtocol(caller.identity(), caller.authorization(),
                stores.transactions(), stores.groups(), stores.actors(), stores.history());
        return new ExpenseCreationService(protocol, stores.history()).create(new CreateExpenseCommand(group, input));
    }

    private void assertRejected(ExpenseFailure expected, List<String> checks, Result<CommittedExpense,
            ExpenseFailure> result) {
        assertEquals(Result.err(expected), result);
        List<String> journal = new ArrayList<>(checks);
        journal.add("ROLLBACK");
        assertEquals(journal, stores.journal());
        assertUnchanged();
        stores.resetJournal();
    }

    private void assertUnchanged() {
        assertEquals(List.of(), stores.versions());
        assertEquals(List.of(), stores.changeRecords());
        assertEquals(HEAD, stores.root(GROUP).orElseThrow().currentRevision());
    }

    private void seedRoot(FinancialGroupState state) {
        stores.seedRoot(new FinancialGroup(GROUP, state, HEAD));
    }

    private static CommittedExpense success(Result<CommittedExpense, ExpenseFailure> result) {
        return result.fold(committed -> committed, failure -> {
            throw new AssertionError("Unexpected failure: " + failure);
        });
    }

    private static ExpenseFailure failure(Result<CommittedExpense, ExpenseFailure> result) {
        return result.fold(committed -> {
            throw new AssertionError("Unexpected success: " + committed);
        }, failure -> failure);
    }

    private static ExpenseInput equal(UUID... participants) {
        List<String> ids = new ArrayList<>();
        for (UUID participant : participants) {
            ids.add(participant.toString());
        }
        return new ExpenseInput("Lunch", null, integer(1200), "equal", ids, null);
    }

    private static Allocation share(UUID participant, int amount) {
        return new Allocation(participant, new ExpenseAmount(amount));
    }

    private static BigInteger integer(long value) {
        return BigInteger.valueOf(value);
    }
}

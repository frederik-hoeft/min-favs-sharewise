package de.hsh.favs.sharewise.finance.internal.expense;

import static de.hsh.favs.sharewise.finance.internal.expense.ExpenseTestValues.equal;
import static de.hsh.favs.sharewise.finance.internal.expense.ExpenseTestValues.fieldErrors;
import static de.hsh.favs.sharewise.finance.internal.expense.ExpenseTestValues.fixed;
import static de.hsh.favs.sharewise.finance.internal.expense.ExpenseTestValues.share;
import static de.hsh.favs.sharewise.finance.internal.expense.ExpenseTestValues.success;
import static de.hsh.favs.sharewise.finance.internal.expense.ExpenseTestValues.version;
import static org.junit.jupiter.api.Assertions.assertEquals;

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
import de.hsh.favs.sharewise.finance.internal.mutation.CommittedMutation;
import de.hsh.favs.sharewise.finance.internal.mutation.MonetaryFailure;
import de.hsh.favs.sharewise.finance.internal.mutation.MonetaryMutationProtocol;
import de.hsh.favs.sharewise.finance.internal.testing.RecordingFinanceStores;
import de.hsh.favs.sharewise.finance.internal.testing.TestCaller;
import de.hsh.favs.sharewise.groups.GroupAuthorizationFailure;
import de.hsh.favs.sharewise.groups.GroupRole;
import de.hsh.favs.sharewise.shared.result.Result;
import de.hsh.favs.sharewise.shared.validation.ValidationError;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * Correction and removal over recording fakes (EXM-T14 for both, and the rules behind EXM-T08 to
 * T12): the failure table's order under the root lock, including a removed expense with a stale
 * revision and a non-payer with a stale revision, the participant rule for former participants,
 * the copy of stored shares, terminal removal, and no effect on any rejection.
 */
class ExpenseCorrectionAndRemovalServiceTests {

    private static final UUID GROUP = UUID.fromString("10000000-0000-4000-8000-000000000001");
    private static final UUID PAYER = UUID.fromString("20000000-0000-4000-8000-000000000001");
    private static final UUID OTHER = UUID.fromString("20000000-0000-4000-8000-000000000002");
    private static final UUID A = UUID.fromString("20000000-0000-4000-8000-00000000000a");
    private static final UUID B = UUID.fromString("20000000-0000-4000-8000-00000000000b");
    /** A participant of the latest version who has left the group since. */
    private static final UUID C = UUID.fromString("20000000-0000-4000-8000-00000000000c");
    /** An active member who has never participated. */
    private static final UUID D = UUID.fromString("20000000-0000-4000-8000-00000000000d");
    /** A participant of an earlier version only, who has left the group since. */
    private static final UUID E = UUID.fromString("20000000-0000-4000-8000-00000000000e");
    private static final UUID UNKNOWN = UUID.fromString("20000000-0000-4000-8000-0000000000ff");
    private static final UUID KEY = UUID.fromString("30000000-0000-7000-8000-000000000001");
    private static final UUID REMOVED_KEY = UUID.fromString("30000000-0000-7000-8000-000000000002");
    private static final FinancialRevision HEAD = new FinancialRevision(6);
    private static final FinancialRevision LATEST = new FinancialRevision(3);
    /** An equal split whose remainder an earlier algorithm gave to C; today's gives it to A. */
    private static final ExpenseVersion CURRENT = version(GROUP, KEY, LATEST.value(), PAYER, SplitStrategy.EQUAL,
            List.of(share(C, 334), share(A, 333), share(B, 333)));
    private static final int SEEDED_VERSIONS = 4;
    private static final List<String> EXPENSE_READ =
            List.of("begin", "groups.lockExisting", "actors.findStates", "history.latestExpenseVersion");
    private static final List<String> PARTICIPANTS_CHECKED = List.of("begin", "groups.lockExisting", "actors.findStates",
            "history.latestExpenseVersion", "actors.findStates");

    private final RecordingFinanceStores stores = new RecordingFinanceStores();

    @BeforeEach
    void seedHistory() {
        stores.seedRoot(new FinancialGroup(GROUP, FinancialGroupState.OPEN, HEAD));
        for (UUID active : List.of(PAYER, OTHER, A, B, D)) {
            stores.seedActor(new FinancialActor(GROUP, active, MembershipState.ACTIVE, 1));
        }
        for (UUID left : List.of(C, E)) {
            stores.seedActor(new FinancialActor(GROUP, left, MembershipState.REMOVED, 2));
        }
        stores.seedVersion(version(GROUP, KEY, 2, PAYER, SplitStrategy.FIXED, List.of(share(A, 500), share(E, 500))),
                ChangeKind.CREATE);
        stores.seedVersion(CURRENT, ChangeKind.UPDATE);
        ExpenseVersion removed = version(GROUP, REMOVED_KEY, 4, PAYER, SplitStrategy.FIXED, List.of(share(A, 7)));
        stores.seedVersion(removed, ChangeKind.CREATE);
        stores.seedVersion(removed.tombstoneAt(new FinancialRevision(5)), ChangeKind.DELETE);
    }

    @Test
    void anEquivalentCorrectionKeepsTheStoredSharesAndAnInactiveFormerParticipant() {
        CommittedMutation committed = success(correct(PAYER, KEY, LATEST,
                equal("Dinner", "Friday", 1000, List.of(C, B, A))));

        assertEquals(new CommittedMutation(GROUP, KEY, HEAD.next()), committed);
        // Every participant stays, so only the caller is read.
        assertEquals(List.of("begin", "groups.lockExisting", "actors.findStates", "history.latestExpenseVersion",
                "groups.advanceRevision", "history.append", "COMMIT"), stores.journal());
        assertEquals(new ExpenseVersion(GROUP, KEY, HEAD.next(), PAYER, "Dinner", "Friday", new ExpenseAmount(1000),
                SplitStrategy.EQUAL, false, CURRENT.shares()), stores.versions().getLast());
        assertEquals(new RecordingFinanceStores.ChangeRecord(GROUP, HEAD.next(), ChangeKind.UPDATE, PAYER, KEY),
                stores.changeRecords().getLast());
        assertEquals(HEAD.next(), stores.root(GROUP).orElseThrow().currentRevision());
    }

    @Test
    void addingTheAlreadyActivePayerDoesNotReadTheirStateAgain() {
        success(correct(PAYER, KEY, LATEST, equal(1000, List.of(A, B, PAYER))));
        assertEquals(List.of("begin", "groups.lockExisting", "actors.findStates", "history.latestExpenseVersion",
                "groups.advanceRevision", "history.append", "COMMIT"), stores.journal());
        assertEquals(Set.of(A, B, PAYER), Set.copyOf(stores.versions().getLast().shares().stream()
                .map(Allocation::participantId).toList()));
    }

    @Test
    void aChangedSplitIsCalculatedFromTheRequest() {
        success(correct(PAYER, KEY, LATEST, equal(1001, List.of(A, B, C))));

        assertEquals(List.of(share(A, 334), share(B, 334), share(C, 333)), stores.versions().getLast().shares());
    }

    @Test
    void formerParticipantsOfTheLatestVersionMayStayButEveryOtherParticipantMustBeActive() {
        assertRejected(new MonetaryFailure.ActorInactive(), PARTICIPANTS_CHECKED,
                correct(PAYER, KEY, LATEST, equal(1000, List.of(A, E))));
        assertRejected(new MonetaryFailure.ActorNotReady(), PARTICIPANTS_CHECKED,
                correct(PAYER, KEY, LATEST, equal(1000, List.of(A, UNKNOWN))));
        assertRejected(new MonetaryFailure.ActorNotReady(), PARTICIPANTS_CHECKED,
                correct(PAYER, KEY, LATEST, equal(1000, List.of(E, UNKNOWN))));

        // C stays with a changed share, the active D is introduced, A and B are dropped.
        success(correct(PAYER, KEY, LATEST, fixed(1000, List.of(share(C, 0), share(D, 1000)))));
        assertEquals(List.of(share(C, 0), share(D, 1000)), stores.versions().getLast().shares());
    }

    @Test
    void aRemovedOrUnknownExpenseIsNotFoundWhateverTheExpectedRevision() {
        for (FinancialRevision expected : List.of(new FinancialRevision(4), new FinancialRevision(5))) {
            assertRejected(new MonetaryFailure.ExpenseNotFound(), EXPENSE_READ,
                    correct(PAYER, REMOVED_KEY, expected, equal(7, List.of(A))));
            assertRejected(new MonetaryFailure.ExpenseNotFound(), EXPENSE_READ, remove(PAYER, REMOVED_KEY, expected));
        }
        UUID unknown = UUID.fromString("30000000-0000-7000-8000-0000000000ff");
        assertRejected(new MonetaryFailure.ExpenseNotFound(), EXPENSE_READ,
                correct(PAYER, unknown, LATEST, equal(7, List.of(A))));
        assertRejected(new MonetaryFailure.ExpenseNotFound(), EXPENSE_READ, remove(PAYER, unknown, LATEST));
    }

    @Test
    void aCallerWhoDidNotPayIsRejectedBeforeTheRevisionIsCompared() {
        FinancialRevision stale = new FinancialRevision(2);
        assertRejected(new MonetaryFailure.PayerRequired(), EXPENSE_READ,
                correct(OTHER, KEY, stale, equal(1000, List.of(A))));
        assertRejected(new MonetaryFailure.PayerRequired(), EXPENSE_READ, remove(OTHER, KEY, stale));
        TestCaller administrator = new TestCaller(Optional.of(OTHER), Map.of(GROUP, GroupRole.ADMIN));
        assertRejected(new MonetaryFailure.PayerRequired(), EXPENSE_READ,
                remove(administrator, KEY, LATEST));
    }

    @Test
    void onlyTheLatestRevisionOfTheExpenseIsExpectedNotTheGroupHead() {
        for (long expected : List.of(2L, 4L, HEAD.value(), HEAD.value() + 1)) {
            FinancialRevision revision = new FinancialRevision(expected);
            assertRejected(new MonetaryFailure.ExpenseVersionConflict(), EXPENSE_READ,
                    correct(PAYER, KEY, revision, equal(1000, List.of(A))));
            assertRejected(new MonetaryFailure.ExpenseVersionConflict(), EXPENSE_READ, remove(PAYER, KEY, revision));
        }
    }

    @Test
    void groupAndCallerStateArePrecedingTheExpenseChecks() {
        stores.seedActor(new FinancialActor(GROUP, PAYER, MembershipState.REMOVED, 3));
        List<String> callerChecked = List.of("begin", "groups.lockExisting", "actors.findStates");
        assertRejected(new MonetaryFailure.ActorInactive(), callerChecked,
                correct(PAYER, REMOVED_KEY, new FinancialRevision(1), equal(1000, List.of(UNKNOWN))));
        assertRejected(new MonetaryFailure.ActorInactive(), callerChecked,
                remove(PAYER, REMOVED_KEY, new FinancialRevision(1)));

        stores.seedRoot(new FinancialGroup(GROUP, FinancialGroupState.CLOSED, HEAD));
        assertRejected(new MonetaryFailure.GroupNotOpen(), List.of("begin", "groups.lockExisting"),
                correct(PAYER, KEY, LATEST, equal(1000, List.of(A))));
        assertRejected(new MonetaryFailure.GroupNotOpen(), List.of("begin", "groups.lockExisting"),
                remove(PAYER, KEY, LATEST));
    }

    @Test
    void anInvalidExpectedRevisionIsReportedFirstWithTheInputErrorsAndWithoutASegment() {
        Result<FinancialRevision, ValidationError> invalid = Result.err(
                new ValidationError("expectedRevision", "invalid", "Expected a single positive revision token."));
        ExpenseInput input = new ExpenseInput("", null, ExpenseTestValues.integer(1), "equal",
                List.of("not-a-uuid"), null);

        assertEquals(List.of("expectedRevision:invalid", "name:required", "participantIds[0]:invalid"),
                fieldErrors(correction(TestCaller.member(PAYER, GROUP), KEY, invalid, input)));
        assertEquals(List.of("expectedRevision:invalid"),
                fieldErrors(removal(TestCaller.member(PAYER, GROUP), KEY, invalid)));
        assertEquals(Result.err(new MonetaryFailure.NotAdmitted(new GroupAuthorizationFailure.AttestationRequired(
                TestCaller.requirement(GROUP)))), removal(TestCaller.withoutEvidence(PAYER), KEY, invalid));
        assertEquals(List.of(), stores.journal());
    }

    @Test
    void removalAppendsACompleteDeletedCopyWithoutCheckingParticipantsAndIsFinal() {
        CommittedMutation committed = success(remove(PAYER, KEY, LATEST));

        assertEquals(new CommittedMutation(GROUP, KEY, HEAD.next()), committed);
        assertEquals(List.of("begin", "groups.lockExisting", "actors.findStates", "history.latestExpenseVersion",
                "groups.advanceRevision", "history.append", "COMMIT"), stores.journal());
        assertEquals(CURRENT.tombstoneAt(HEAD.next()), stores.versions().getLast());
        assertEquals(new RecordingFinanceStores.ChangeRecord(GROUP, HEAD.next(), ChangeKind.DELETE, PAYER, KEY),
                stores.changeRecords().getLast());

        stores.resetJournal();
        FinancialRevision head = stores.root(GROUP).orElseThrow().currentRevision();
        for (FinancialRevision expected : List.of(LATEST, head)) {
            assertEquals(Result.err(new MonetaryFailure.ExpenseNotFound()), remove(PAYER, KEY, expected));
            assertEquals(Result.err(new MonetaryFailure.ExpenseNotFound()),
                    correct(PAYER, KEY, expected, equal(1000, List.of(A))));
        }
        assertEquals(head, stores.root(GROUP).orElseThrow().currentRevision());
    }

    private Result<CommittedMutation, MonetaryFailure> correct(UUID caller, UUID key, FinancialRevision expected,
            ExpenseInput input) {
        return correction(TestCaller.member(caller, GROUP), key, Result.ok(expected), input);
    }

    private Result<CommittedMutation, MonetaryFailure> remove(UUID caller, UUID key, FinancialRevision expected) {
        return remove(TestCaller.member(caller, GROUP), key, expected);
    }

    private Result<CommittedMutation, MonetaryFailure> remove(TestCaller caller, UUID key, FinancialRevision expected) {
        return removal(caller, key, Result.ok(expected));
    }

    private Result<CommittedMutation, MonetaryFailure> correction(TestCaller caller, UUID key,
            Result<FinancialRevision, ValidationError> expected, ExpenseInput input) {
        return new ExpenseCorrectionService(protocol(caller), new ExpenseMutationRules(stores.actors(), stores.history()))
                .correct(new CorrectExpenseCommand(GROUP, key, expected, input));
    }

    private Result<CommittedMutation, MonetaryFailure> removal(TestCaller caller, UUID key,
            Result<FinancialRevision, ValidationError> expected) {
        return new ExpenseRemovalService(protocol(caller), new ExpenseMutationRules(stores.actors(), stores.history())).remove(new RemoveExpenseCommand(GROUP, key, expected));
    }

    private MonetaryMutationProtocol protocol(TestCaller caller) {
        return new MonetaryMutationProtocol(caller.identity(), caller.authorization(), stores.transactions(),
                stores.groups(), stores.history());
    }

    private void assertRejected(MonetaryFailure expected, List<String> checks,
            Result<CommittedMutation, MonetaryFailure> result) {
        assertEquals(Result.err(expected), result);
        List<String> journal = new ArrayList<>(checks);
        journal.add("ROLLBACK");
        assertEquals(journal, stores.journal());
        assertEquals(SEEDED_VERSIONS, stores.versions().size());
        assertEquals(SEEDED_VERSIONS, stores.changeRecords().size());
        assertEquals(HEAD, stores.root(GROUP).orElseThrow().currentRevision());
        stores.resetJournal();
    }
}

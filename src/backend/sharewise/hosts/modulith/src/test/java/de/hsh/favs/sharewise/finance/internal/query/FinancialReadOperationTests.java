package de.hsh.favs.sharewise.finance.internal.query;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;

import de.hsh.favs.sharewise.finance.internal.accounting.Allocation;
import de.hsh.favs.sharewise.finance.internal.accounting.ExpenseAmount;
import de.hsh.favs.sharewise.finance.internal.accounting.Money;
import de.hsh.favs.sharewise.finance.internal.actor.FinancialActor;
import de.hsh.favs.sharewise.finance.internal.actor.MembershipState;
import de.hsh.favs.sharewise.finance.internal.group.FinancialGroup;
import de.hsh.favs.sharewise.finance.internal.group.FinancialGroupState;
import de.hsh.favs.sharewise.finance.internal.group.FinancialRevision;
import de.hsh.favs.sharewise.finance.internal.history.ChangeKind;
import de.hsh.favs.sharewise.finance.internal.history.ExpenseVersion;
import de.hsh.favs.sharewise.finance.internal.history.SettlementVersion;
import de.hsh.favs.sharewise.finance.internal.history.SplitStrategy;
import de.hsh.favs.sharewise.finance.internal.testing.RecordingFinanceStores;
import de.hsh.favs.sharewise.finance.internal.testing.TestCaller;
import de.hsh.favs.sharewise.groups.GroupAuthorizationFailure;
import de.hsh.favs.sharewise.identity.UnauthenticatedCallerException;
import de.hsh.favs.sharewise.shared.result.Result;
import java.util.List;
import java.util.UUID;
import java.util.function.Function;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/**
 * The read protocol over recording fakes, for all read operations: no port call before admission,
 * exactly one port call in one abstaining segment after it, and the failure table's precedence of not
 * ready over a bound above the head over not found, each decided from that one call's result.
 */
class FinancialReadOperationTests {

    private static final UUID GROUP = UUID.fromString("10000000-0000-4000-8000-000000000001");
    private static final UUID PROVISIONING = UUID.fromString("10000000-0000-4000-8000-000000000002");
    private static final UUID MISSING = UUID.fromString("10000000-0000-4000-8000-000000000003");
    private static final UUID CALLER = UUID.fromString("20000000-0000-4000-8000-000000000001");
    private static final UUID PAYER = UUID.fromString("20000000-0000-4000-8000-000000000002");
    private static final UUID KEY = UUID.fromString("30000000-0000-4000-8000-000000000001");
    private static final UUID UNKNOWN_KEY = UUID.fromString("30000000-0000-4000-8000-000000000002");
    private static final FinancialRevision HEAD = new FinancialRevision(2);

    private final RecordingFinanceStores stores = new RecordingFinanceStores();

    /** The read operations, each with its port call as recorded by the fake. */
    enum Operation {
        LIST("reads.expenses", (services, target) -> services.expenses.list(
                new GroupReadQuery(target.group, target.bound))),
        DETAIL("reads.expense", (services, target) -> services.expenses.detail(
                new ExpenseReadQuery(target.group, target.key, target.bound))),
        EXPENSE_HISTORY("reads.expenseHistory", (services, target) -> services.expenses.history(
                new ExpenseReadQuery(target.group, target.key, target.bound))),
        SETTLEMENT_LIST("reads.settlements", (services, target) -> services.settlements.list(
                new GroupReadQuery(target.group, target.bound))),
        SETTLEMENT_DETAIL("reads.settlement", (services, target) -> services.settlements.detail(
                new SettlementReadQuery(target.group, target.key, target.bound))),
        SETTLEMENT_HISTORY("reads.settlementHistory", (services, target) -> services.settlements.history(
                new SettlementReadQuery(target.group, target.key, target.bound))),
        BALANCES("reads.balances", (services, target) -> services.group.balances(
                new GroupReadQuery(target.group, target.bound))),
        JOURNAL("reads.journal", (services, target) -> services.group.journal(
                new GroupReadQuery(target.group, target.bound))),
        ACTORS("reads.currentActors", (services, target) -> services.group.actors(target.group));

        final String call;
        final Invocation invocation;

        Operation(String call, Invocation invocation) {
            this.call = call;
            this.invocation = invocation;
        }

        boolean bounded() {
            return this != ACTORS;
        }

        boolean keyed() {
            return this == DETAIL || this == EXPENSE_HISTORY || this == SETTLEMENT_DETAIL || this == SETTLEMENT_HISTORY;
        }
    }

    @FunctionalInterface
    interface Invocation {
        Result<? extends FinancialView<?>, FinancialReadFailure> invoke(Services services, Target target);
    }

    record Target(UUID group, UUID key, RevisionBound bound) {
    }

    record Services(ExpenseReadService expenses, GroupFinanceReadService group, SettlementReadService settlements) {
    }

    @BeforeEach
    void seedGroup() {
        stores.seedRoot(new FinancialGroup(GROUP, FinancialGroupState.CLOSED, HEAD));
        stores.seedRoot(new FinancialGroup(PROVISIONING, FinancialGroupState.PROVISIONING, new FinancialRevision(0)));
        stores.seedActor(new FinancialActor(GROUP, PAYER, MembershipState.ACTIVE, 1));
        ExpenseVersion created = new ExpenseVersion(GROUP, KEY, new FinancialRevision(1), PAYER, "Lunch", null,
                new ExpenseAmount(10), SplitStrategy.EQUAL, false,
                List.of(new Allocation(PAYER, new ExpenseAmount(10))));
        stores.seedVersion(created, ChangeKind.CREATE);
        stores.seedVersion(created.tombstoneAt(HEAD), ChangeKind.DELETE);
        stores.seedBalances(GROUP, new FinancialRevision(1), CALLER, new Balances(Money.ofMinor(10), Money.ZERO,
            List.of(new BalancePosition(new ActorReference(PAYER, MembershipState.ACTIVE), Money.ZERO))));
    }

    @ParameterizedTest
    @EnumSource(Operation.class)
    void readsNothingBeforeAdmission(Operation operation) {
        for (UUID group : List.of(GROUP, PROVISIONING, MISSING)) {
            Target target = new Target(group, UNKNOWN_KEY, at(HEAD.value() + 1));
            assertEquals(Result.err(new FinancialReadFailure.NotAdmitted(
                    new GroupAuthorizationFailure.Unauthenticated())), run(operation, TestCaller.anonymous(), target));
            assertEquals(Result.err(new FinancialReadFailure.NotAdmitted(
                    new GroupAuthorizationFailure.AttestationRequired(TestCaller.requirement(group)))),
                    run(operation, TestCaller.withoutEvidence(CALLER), target));
            // Evidence for another group admits nothing here.
            assertEquals(FinancialReadFailure.NotAdmitted.class,
                    failure(run(operation, TestCaller.member(CALLER, UUID.randomUUID()), target)).getClass());
        }
        assertEquals(List.of(), stores.journal());
    }

    @Test
    void anAuthenticatedCallerIsRequiredOnceEvidenceAdmitsThem() {
        // Evidence that admits a member, paired with an identity context that has no caller.
        ExpenseReadService service = new ExpenseReadService(new FinancialReadProtocol(
                TestCaller.anonymous().identity(), TestCaller.member(CALLER, GROUP).authorization(),
                stores.transactions()), stores.expenseReader(), stores.journalReader());

        assertThrows(UnauthenticatedCallerException.class, () ->
                service.list(new GroupReadQuery(GROUP, RevisionBound.current())));
        assertEquals(List.of(), stores.journal());
    }

    @ParameterizedTest
    @EnumSource(Operation.class)
    void notReadyPrecedesABoundAboveTheHeadAndNotFound(Operation operation) {
        for (UUID group : List.of(PROVISIONING, MISSING)) {
            stores.resetJournal();
            assertEquals(Result.err(new FinancialReadFailure.GroupNotReady()), run(operation,
                    TestCaller.member(CALLER, group), new Target(group, UNKNOWN_KEY, at(5))));
            assertEquals(List.of("begin", operation.call, "ROLLBACK"), stores.journal());
        }
    }

    @ParameterizedTest
    @EnumSource(Operation.class)
    void aBoundAboveTheHeadPrecedesNotFound(Operation operation) {
        Result<? extends FinancialView<?>, FinancialReadFailure> result = run(operation,
                TestCaller.member(CALLER, GROUP), new Target(GROUP, UNKNOWN_KEY, at(HEAD.value() + 1)));

        if (operation.bounded()) {
            assertEquals(Result.err(new FinancialReadFailure.RevisionAboveHead()), result);
            assertEquals(List.of("begin", operation.call, "ROLLBACK"), stores.journal());
        } else {
            // The actor list takes no bound and reports the current head.
            assertEquals(HEAD, success(result).snapshot().revision());
        }
    }

    @ParameterizedTest
    @EnumSource(Operation.class)
    void aReaderWithoutAnActorIsAnsweredFromExactlyOnePortCallInOneAbstainingSegment(Operation operation) {
        boolean settlement = operation == Operation.SETTLEMENT_LIST || operation == Operation.SETTLEMENT_DETAIL
                || operation == Operation.SETTLEMENT_HISTORY;
        long bound = settlement ? 3 : 1;
        if (settlement) {
            stores.seedRoot(new FinancialGroup(GROUP, FinancialGroupState.CLOSED, new FinancialRevision(bound)));
            stores.seedActor(new FinancialActor(GROUP, CALLER, MembershipState.REMOVED, 2));
            stores.seedSettlement(new SettlementVersion(GROUP, KEY, new FinancialRevision(bound), PAYER,
                CALLER, new ExpenseAmount(5), false), ChangeKind.CREATE, PAYER);
        }
        UUID reader = settlement ? UNKNOWN_KEY : CALLER;
        Result<? extends FinancialView<?>, FinancialReadFailure> result = run(operation,
                TestCaller.member(reader, GROUP), new Target(GROUP, KEY, at(bound)));

        FinancialView<?> resolved = success(result);
        FinancialRevision expected = operation.bounded() ? new FinancialRevision(bound) : HEAD;
        assertEquals(new FinancialSnapshot(GROUP, expected, FinancialGroupState.CLOSED), resolved.snapshot());
        assertEquals(List.of("begin", operation.call, "ABSTAIN"), stores.journal());
    }

    @Test
    void expenseReadsReportAnUnknownKeyAndARemovalAsNotFound() {
        Services services = services(TestCaller.member(CALLER, GROUP));
        ExpenseReadQuery unknown = new ExpenseReadQuery(GROUP, UNKNOWN_KEY, RevisionBound.current());
        ExpenseReadQuery removed = new ExpenseReadQuery(GROUP, KEY, RevisionBound.current());
        ExpenseReadQuery beforeCreation = new ExpenseReadQuery(GROUP, KEY, at(0));

        assertEquals(Result.err(new FinancialReadFailure.ExpenseNotFound()), services.expenses.detail(unknown));
        assertEquals(Result.err(new FinancialReadFailure.ExpenseNotFound()), services.expenses.history(unknown));
        assertEquals(Result.err(new FinancialReadFailure.ExpenseNotFound()), services.expenses.detail(removed));
        assertEquals(Result.err(new FinancialReadFailure.ExpenseNotFound()), services.expenses.detail(beforeCreation));
        assertEquals(Result.err(new FinancialReadFailure.ExpenseNotFound()), services.expenses.history(beforeCreation));
        // The history of a removed expense remains, ending with its removal.
        Journal history = success(services.expenses.history(removed)).projection();
        assertEquals(List.of(ChangeKind.DELETE, ChangeKind.CREATE), history.entries().stream()
                .map(entry -> ((ExpenseJournalEntry) entry).kind()).toList());
        assertEquals(List.of("begin", "reads.expense", "ROLLBACK", "begin", "reads.expenseHistory", "ROLLBACK",
                "begin", "reads.expense", "ROLLBACK", "begin", "reads.expense", "ROLLBACK",
                "begin", "reads.expenseHistory", "ROLLBACK", "begin", "reads.expenseHistory", "ABSTAIN"),
                stores.journal());
    }

    @ParameterizedTest
    @EnumSource(Operation.class)
    void anUnexpectedPortFailurePropagatesAndRollsBack(Operation operation) {
        IllegalStateException broken = new IllegalStateException("broken journal");
        stores.failOn(operation.call, broken);

        assertSame(broken, assertThrows(IllegalStateException.class, () ->
                run(operation, TestCaller.member(CALLER, GROUP), new Target(GROUP, KEY, RevisionBound.current()))));
        assertEquals(List.of("begin", operation.call, "failed"), stores.journal());
    }

    private Result<? extends FinancialView<?>, FinancialReadFailure> run(Operation operation, TestCaller caller,
            Target target) {
        return operation.invocation.invoke(services(caller), target);
    }

    private Services services(TestCaller caller) {
        FinancialReadProtocol protocol = new FinancialReadProtocol(caller.identity(), caller.authorization(),
                stores.transactions());
        return new Services(new ExpenseReadService(protocol, stores.expenseReader(), stores.journalReader()),
                new GroupFinanceReadService(protocol, stores.actorReader(), stores.journalReader(), stores.balanceReader()), new SettlementReadService(protocol, stores.settlementReader(), stores.journalReader()));
    }

    private static <T> T success(Result<T, FinancialReadFailure> result) {
        return result.fold(Function.identity(), failure -> {
            throw new AssertionError("Unexpected failure: " + failure);
        });
    }

    private static FinancialReadFailure failure(Result<?, FinancialReadFailure> result) {
        return result.fold(value -> {
            throw new AssertionError("Unexpected success: " + value);
        }, Function.identity());
    }

    private static RevisionBound at(long revision) {
        return RevisionBound.at(new FinancialRevision(revision));
    }
}

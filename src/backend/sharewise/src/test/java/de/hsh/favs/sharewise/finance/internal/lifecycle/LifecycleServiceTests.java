package de.hsh.favs.sharewise.finance.internal.lifecycle;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;

import de.hsh.favs.sharewise.finance.internal.accounting.Money;
import de.hsh.favs.sharewise.finance.internal.actor.FinancialActor;
import de.hsh.favs.sharewise.finance.internal.actor.MembershipState;
import de.hsh.favs.sharewise.finance.internal.group.FinancialGroup;
import de.hsh.favs.sharewise.finance.internal.group.FinancialGroupState;
import de.hsh.favs.sharewise.finance.internal.group.FinancialRevision;
import de.hsh.favs.sharewise.finance.internal.history.ExpenseVersion;
import de.hsh.favs.sharewise.finance.internal.history.FinancialChange;
import de.hsh.favs.sharewise.finance.internal.history.FinancialLedgerStore;
import de.hsh.favs.sharewise.finance.internal.history.SettlementVersion;
import de.hsh.favs.sharewise.finance.internal.query.ActorReference;
import de.hsh.favs.sharewise.finance.internal.query.BalancePosition;
import de.hsh.favs.sharewise.finance.internal.query.BalanceReader;
import de.hsh.favs.sharewise.finance.internal.query.Balances;
import de.hsh.favs.sharewise.finance.internal.query.RevisionBound;
import de.hsh.favs.sharewise.finance.internal.testing.RecordingFinanceStores;
import de.hsh.favs.sharewise.finance.internal.testing.RecordingFinanceStores.LifecycleRecord;
import de.hsh.favs.sharewise.finance.internal.testing.TestCaller;
import de.hsh.favs.sharewise.groups.GroupAuthorizationFailure;
import de.hsh.favs.sharewise.groups.GroupAuthorizationPort;
import de.hsh.favs.sharewise.groups.GroupAuthorizationVerificationFailure;
import de.hsh.favs.sharewise.groups.GroupRole;
import de.hsh.favs.sharewise.groups.VerifiedGroupMembership;
import de.hsh.favs.sharewise.shared.result.Result;
import de.hsh.favs.sharewise.shared.validation.ValidationError;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** The lifecycle operation's order of checks, its single segment and its committed result (D1, D2, D7). */
class LifecycleServiceTests {

    private static final UUID GROUP = UUID.randomUUID();
    private static final UUID ADMIN = UUID.randomUUID();
    private static final UUID REMOVED = UUID.randomUUID();
    private static final UUID UNKNOWN = UUID.randomUUID();
    private static final FinancialRevision ZERO = new FinancialRevision(0);
    private static final FinancialRevision ONE = ZERO.next();

    private static final Balances SETTLED = new Balances(Money.ofMinor(30), Money.ZERO, List.of(
        new BalancePosition(new ActorReference(ADMIN, MembershipState.ACTIVE), Money.ZERO),
        new BalancePosition(new ActorReference(REMOVED, MembershipState.REMOVED), Money.ZERO)));
    private static final UUID FORMER = UUID.randomUUID();
    /**
     * Every active actor is settled; only two former members still owe each other. A check of active
     * positions alone would archive this group.
     */
    private static final Balances FORMER_MEMBERS_OWE = new Balances(Money.ofMinor(30), Money.ofMinor(5), List.of(
        new BalancePosition(new ActorReference(ADMIN, MembershipState.ACTIVE), Money.ZERO),
        new BalancePosition(new ActorReference(REMOVED, MembershipState.REMOVED), Money.ofMinor(5)),
        new BalancePosition(new ActorReference(FORMER, MembershipState.REMOVED), Money.ofMinor(-5))));

    private final RecordingFinanceStores stores = new RecordingFinanceStores();
    /** Every fresh authority check, in order, and the answer Group Management gives next. */
    private final List<UUID> verified = new ArrayList<>();
    private Result<VerifiedGroupMembership, GroupAuthorizationVerificationFailure> authority =
        Result.ok(new VerifiedGroupMembership(ADMIN, GROUP, GroupRole.ADMIN, Instant.EPOCH));

    @BeforeEach
    void seed() {
        stores.seedRoot(new FinancialGroup(GROUP, FinancialGroupState.OPEN, ZERO));
        stores.seedActor(new FinancialActor(GROUP, ADMIN, MembershipState.ACTIVE, 1));
        stores.seedActor(new FinancialActor(GROUP, REMOVED, MembershipState.REMOVED, 2));
    }

    @Test
    void closeAndReopenCommitStateRevisionAndJournalEntryTogether() {
        LifecycleSnapshot closed = success(service(ADMIN).transition(command("closed", ZERO)));
        assertEquals(new LifecycleSnapshot(GROUP, ONE, FinancialGroupState.CLOSED), closed);
        assertEquals(List.of("begin", "groups.lockExisting", "actors.findStates", "groups.advanceRevision",
            "groups.transition", "history.append", "COMMIT"), stores.journal());
        assertEquals(new FinancialGroup(GROUP, FinancialGroupState.CLOSED, ONE), stores.root(GROUP).orElseThrow());

        LifecycleSnapshot reopened = success(service(ADMIN).transition(command("open", ONE)));
        assertEquals(new LifecycleSnapshot(GROUP, ONE.next(), FinancialGroupState.OPEN), reopened);
        assertEquals(List.of(new LifecycleRecord(GROUP, ONE, FinancialGroupState.CLOSED, ADMIN),
            new LifecycleRecord(GROUP, ONE.next(), FinancialGroupState.OPEN, ADMIN)), stores.lifecycleRecords());
        assertEquals(List.of(), stores.changeRecords(), "No monetary entry");
    }

    @Test
    void missingOrInsufficientEvidenceIsRejectedBeforeInputOrState() {
        LifecycleFailure challenged = failure(service(TestCaller.withoutEvidence(ADMIN)).transition(command(null, null)));
        assertEquals(new LifecycleFailure.NotAdmitted(new GroupAuthorizationFailure.AttestationRequired(
            TestCaller.requirement(GROUP))), challenged);
        LifecycleFailure member = failure(service(TestCaller.member(ADMIN, GROUP)).transition(command("closed", ZERO)));
        assertEquals(new LifecycleFailure.NotAdmitted(new GroupAuthorizationFailure.InsufficientPermissions(GROUP)),
            member);
        assertEquals(new LifecycleFailure.NotAdmitted(new GroupAuthorizationFailure.Unauthenticated()),
            failure(service(TestCaller.anonymous()).transition(command("closed", ZERO))));
        assertEquals(List.of(), stores.journal(), "No segment before admission");
    }

    @Test
    void invalidInputIsReportedWithEveryFieldWithoutASegment() {
        LifecycleFailure invalid = failure(service(ADMIN).transition(new LifecycleCommand(GROUP, "frozen",
            Result.err(new ValidationError("expectedRevision", "invalid", "Expected a single revision token.")))));
        LifecycleFailure.InvalidInput input = assertInstanceOf(LifecycleFailure.InvalidInput.class, invalid);
        assertEquals(List.of("newState", "expectedRevision"),
            input.errors().errors().stream().map(ValidationError::field).toList());
        assertEquals("required", assertInstanceOf(LifecycleFailure.InvalidInput.class,
            failure(service(ADMIN).transition(command(null, ZERO)))).errors().errors().getFirst().code());
        assertEquals(List.of(), stores.journal());
    }

    @Test
    void lockedChecksRejectInOrderAndRollBackWithoutEffect() {
        assertRejected(ADMIN, command("closed", ONE), new LifecycleFailure.GroupRevisionConflict());
        assertRejected(ADMIN, command("open", ZERO), new LifecycleFailure.InvalidTransition());
        // A stale head is reported before an invalid transition, as in the P5.4b fixture.
        assertRejected(ADMIN, command("open", ONE), new LifecycleFailure.GroupRevisionConflict());
        assertRejected(REMOVED, command("closed", ZERO), new LifecycleFailure.ActorInactive());
        assertRejected(UNKNOWN, command("closed", ZERO), new LifecycleFailure.ActorNotReady());

        stores.seedRoot(new FinancialGroup(GROUP, FinancialGroupState.ARCHIVED, ONE));
        assertRejected(ADMIN, command("open", ZERO), new LifecycleFailure.GroupArchived());
        stores.seedRoot(new FinancialGroup(GROUP, FinancialGroupState.PROVISIONING, ZERO));
        assertRejected(ADMIN, command("closed", ZERO), new LifecycleFailure.GroupNotReady());
        UUID absent = UUID.randomUUID();
        assertEquals(Result.err(new LifecycleFailure.GroupNotReady()), service(TestCaller.administrator(ADMIN, absent))
            .transition(new LifecycleCommand(absent, "closed", Result.ok(ZERO))));
    }

    @Test
    void aFailureAfterTheJournalEntryRollsTheWholeTransitionBack() {
        IllegalStateException injected = new IllegalStateException("injected");
        List<LifecycleRecord> appended = new ArrayList<>();
        // Appends for real, then fails: state, head and journal entry are all written when the failure arrives.
        FinancialLedgerStore failingAfterAppend = new FinancialLedgerStore() {
            @Override
            public Optional<ExpenseVersion> latestExpenseVersion(UUID groupId, UUID key) {
                return stores.history().latestExpenseVersion(groupId, key);
            }

            @Override
            public Optional<SettlementVersion> latestSettlementVersion(UUID groupId, UUID key) {
                return stores.history().latestSettlementVersion(groupId, key);
            }

            @Override
            public void append(FinancialGroup advanced, UUID actorId, FinancialChange change) {
                stores.history().append(advanced, actorId, change);
                appended.addAll(stores.lifecycleRecords());
                throw injected;
            }
        };
        assertSame(injected, assertThrows(IllegalStateException.class,
            () -> service(TestCaller.administrator(ADMIN, GROUP), failingAfterAppend, stores.balanceReader())
                .transition(command("closed", ZERO))));
        assertEquals(List.of(new LifecycleRecord(GROUP, ONE, FinancialGroupState.CLOSED, ADMIN)), appended,
            "The entry was written before the failure");
        assertEquals(List.of("begin", "groups.lockExisting", "actors.findStates", "groups.advanceRevision",
            "groups.transition", "history.append", "failed"), stores.journal());
        assertEquals(new FinancialGroup(GROUP, FinancialGroupState.OPEN, ZERO), stores.root(GROUP).orElseThrow());
        assertEquals(List.of(), stores.lifecycleRecords());
    }

    @Test
    void archivalOfASettledGroupChecksCurrentAuthorityFirstAndBalancesUnderTheLock() {
        stores.seedRoot(new FinancialGroup(GROUP, FinancialGroupState.CLOSED, ONE));
        stores.seedBalances(GROUP, ONE, ADMIN, SETTLED);
        LifecycleSnapshot archived = success(service(ADMIN).transition(command("archived", ONE)));
        assertEquals(new LifecycleSnapshot(GROUP, ONE.next(), FinancialGroupState.ARCHIVED), archived);
        assertEquals(List.of(GROUP), verified, "One fresh check, before the segment");
        assertEquals(List.of("begin", "groups.lockExisting", "actors.findStates", "reads.balances",
            "groups.advanceRevision", "groups.transition", "history.append", "COMMIT"), stores.journal());
        assertEquals(List.of(new LifecycleRecord(GROUP, ONE.next(), FinancialGroupState.ARCHIVED, ADMIN)),
            stores.lifecycleRecords());

        assertRejected(ADMIN, command("closed", ONE.next()), new LifecycleFailure.GroupArchived());
        assertRejected(ADMIN, command("archived", ONE.next()), new LifecycleFailure.GroupArchived());
    }

    @Test
    void anOpenGroupCanBeArchivedDirectly() {
        stores.seedBalances(GROUP, ZERO, ADMIN, SETTLED);
        assertEquals(new LifecycleSnapshot(GROUP, ONE, FinancialGroupState.ARCHIVED),
            success(service(ADMIN).transition(command("archived", ZERO))));
    }

    @Test
    void anyNonZeroPositionKeepsTheGroupUnarchived() {
        stores.seedBalances(GROUP, ZERO, ADMIN, FORMER_MEMBERS_OWE);
        assertRejected(ADMIN, command("archived", ZERO), new LifecycleFailure.GroupUnsettled());
        assertEquals(List.of("begin", "groups.lockExisting", "actors.findStates", "reads.balances", "ROLLBACK"),
            stores.journal(), "Nothing is written after the balance check");
    }

    @Test
    void stalePreconditionsAreReportedBeforeTheBalancesAreRead() {
        assertRejected(ADMIN, command("archived", ONE), new LifecycleFailure.GroupRevisionConflict());
        assertEquals(List.of("begin", "groups.lockExisting", "actors.findStates", "ROLLBACK"), stores.journal());
        // A Group administrator whose Finance actor was already removed by the projection.
        authority = Result.ok(new VerifiedGroupMembership(REMOVED, GROUP, GroupRole.ADMIN, Instant.EPOCH));
        assertRejected(REMOVED, command("archived", ZERO), new LifecycleFailure.ActorInactive());
        assertEquals(List.of("begin", "groups.lockExisting", "actors.findStates", "ROLLBACK"), stores.journal());
    }

    @Test
    void archivalNeedsGroupManagementToConfirmTheAdministratorNow() {
        authority = Result.ok(new VerifiedGroupMembership(ADMIN, GROUP, GroupRole.MEMBER, Instant.EPOCH));
        assertNoSegment(command("archived", ZERO), new LifecycleFailure.AdministratorRevoked());
        authority = Result.err(GroupAuthorizationVerificationFailure.INELIGIBLE);
        assertNoSegment(command("archived", ZERO), new LifecycleFailure.AdministratorRevoked());
        authority = Result.err(GroupAuthorizationVerificationFailure.UNAVAILABLE);
        assertNoSegment(command("archived", ZERO), new LifecycleFailure.AuthorityUnavailable());
        // An answer about someone or something else is not consent.
        authority = Result.ok(new VerifiedGroupMembership(REMOVED, GROUP, GroupRole.ADMIN, Instant.EPOCH));
        assertNoSegment(command("archived", ZERO), new LifecycleFailure.AuthorityUnavailable());
        authority = Result.ok(new VerifiedGroupMembership(ADMIN, UUID.randomUUID(), GroupRole.ADMIN, Instant.EPOCH));
        assertNoSegment(command("archived", ZERO), new LifecycleFailure.AuthorityUnavailable());
    }

    @Test
    void onlyArchivalAsksGroupManagementAndOnlyForValidInput() {
        authority = Result.err(GroupAuthorizationVerificationFailure.UNAVAILABLE);
        success(service(ADMIN).transition(command("closed", ZERO)));
        assertInstanceOf(LifecycleFailure.InvalidInput.class,
            failure(service(ADMIN).transition(command("archived", null))));
        assertInstanceOf(LifecycleFailure.NotAdmitted.class,
            failure(service(TestCaller.member(ADMIN, GROUP)).transition(command("archived", ONE))));
        assertEquals(List.of(), verified, "Close, invalid input and member evidence need no fresh check");
    }

    @Test
    void aBalanceReadForAnotherCoordinateFailsTheArchivalInsteadOfDecidingIt() {
        stores.seedRoot(new FinancialGroup(GROUP, FinancialGroupState.OPEN, ONE));
        stores.seedBalances(GROUP, ZERO, ADMIN, SETTLED);
        // A settled projection, but of an older revision than the locked head.
        BalanceReader stale = (groupId, bound, callerId) ->
            stores.balanceReader().balances(groupId, RevisionBound.at(ZERO), callerId);
        LifecycleService service = service(TestCaller.administrator(ADMIN, GROUP), stores.history(), stale);
        assertThrows(IllegalStateException.class, () -> service.transition(command("archived", ONE)));
        assertEquals("failed", stores.journal().getLast());
        assertEquals(new FinancialGroup(GROUP, FinancialGroupState.OPEN, ONE), stores.root(GROUP).orElseThrow());
        assertEquals(List.of(), stores.lifecycleRecords());
    }

    private void assertNoSegment(LifecycleCommand command, LifecycleFailure expected) {
        stores.resetJournal();
        verified.clear();
        assertEquals(Result.err(expected), service(ADMIN).transition(command));
        assertEquals(List.of(GROUP), verified);
        assertEquals(List.of(), stores.journal(), "No Finance segment after a failed authority check");
        assertEquals(List.of(), stores.lifecycleRecords());
    }

    private void assertRejected(UUID caller, LifecycleCommand command, LifecycleFailure expected) {
        FinancialGroup before = stores.root(command.groupId()).orElseThrow();
        List<LifecycleRecord> recordsBefore = stores.lifecycleRecords();
        stores.resetJournal();
        assertEquals(Result.err(expected), service(caller).transition(command));
        assertEquals("ROLLBACK", stores.journal().getLast());
        assertEquals(before, stores.root(command.groupId()).orElseThrow());
        assertEquals(recordsBefore, stores.lifecycleRecords());
    }

    private LifecycleService service(UUID caller) {
        return service(TestCaller.administrator(caller, GROUP));
    }

    private LifecycleService service(TestCaller caller) {
        return service(caller, stores.history(), stores.balanceReader());
    }

    private LifecycleService service(TestCaller caller, FinancialLedgerStore ledger, BalanceReader reader) {
        GroupAuthorizationPort port = groupId -> {
            verified.add(groupId);
            return authority;
        };
        return new LifecycleService(caller.identity(), caller.authorization(), stores.transactions(), stores.groups(),
            stores.actors(), ledger, port, reader);
    }

    private static LifecycleCommand command(String newState, FinancialRevision expected) {
        return new LifecycleCommand(GROUP, newState, expected == null
            ? Result.err(new ValidationError("expectedRevision", "required", "required"))
            : Result.ok(expected));
    }

    private static <T> T success(Result<T, LifecycleFailure> result) {
        return switch (result) {
            case Result.Ok<T, LifecycleFailure>(T value) -> value;
            case Result.Err<T, LifecycleFailure>(LifecycleFailure failure) ->
                throw new AssertionError("Expected success but got " + failure);
        };
    }

    private static LifecycleFailure failure(Result<LifecycleSnapshot, LifecycleFailure> result) {
        return switch (result) {
            case Result.Err<LifecycleSnapshot, LifecycleFailure>(LifecycleFailure failure) -> failure;
            case Result.Ok<LifecycleSnapshot, LifecycleFailure>(LifecycleSnapshot value) ->
                throw new AssertionError("Expected failure but got " + value);
        };
    }
}

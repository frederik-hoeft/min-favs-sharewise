package de.hsh.favs.sharewise.finance.internal.lifecycle;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;

import de.hsh.favs.sharewise.finance.internal.actor.FinancialActor;
import de.hsh.favs.sharewise.finance.internal.actor.MembershipState;
import de.hsh.favs.sharewise.finance.internal.group.FinancialGroup;
import de.hsh.favs.sharewise.finance.internal.group.FinancialGroupState;
import de.hsh.favs.sharewise.finance.internal.group.FinancialRevision;
import de.hsh.favs.sharewise.finance.internal.testing.RecordingFinanceStores;
import de.hsh.favs.sharewise.finance.internal.testing.RecordingFinanceStores.LifecycleRecord;
import de.hsh.favs.sharewise.finance.internal.testing.TestCaller;
import de.hsh.favs.sharewise.groups.GroupAuthorizationFailure;
import de.hsh.favs.sharewise.shared.result.Result;
import de.hsh.favs.sharewise.shared.validation.ValidationError;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** The lifecycle operation's order of checks, its single segment and its committed result (D1, D2). */
class LifecycleServiceTests {

    private static final UUID GROUP = UUID.randomUUID();
    private static final UUID ADMIN = UUID.randomUUID();
    private static final UUID REMOVED = UUID.randomUUID();
    private static final UUID UNKNOWN = UUID.randomUUID();
    private static final FinancialRevision ZERO = new FinancialRevision(0);
    private static final FinancialRevision ONE = ZERO.next();

    private final RecordingFinanceStores stores = new RecordingFinanceStores();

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
        assertRejected(ADMIN, command("archived", ZERO), new LifecycleFailure.InvalidTransition());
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
        stores.failOn("history.append", injected);
        assertSame(injected, assertThrows(IllegalStateException.class,
            () -> service(ADMIN).transition(command("closed", ZERO))));
        assertEquals(new FinancialGroup(GROUP, FinancialGroupState.OPEN, ZERO), stores.root(GROUP).orElseThrow());
        assertEquals(List.of(), stores.lifecycleRecords());
    }

    private void assertRejected(UUID caller, LifecycleCommand command, LifecycleFailure expected) {
        FinancialGroup before = stores.root(command.groupId()).orElseThrow();
        stores.resetJournal();
        assertEquals(Result.err(expected), service(caller).transition(command));
        assertEquals("ROLLBACK", stores.journal().getLast());
        assertEquals(before, stores.root(command.groupId()).orElseThrow());
        assertEquals(List.of(), stores.lifecycleRecords());
    }

    private LifecycleService service(UUID caller) {
        return service(TestCaller.administrator(caller, GROUP));
    }

    private LifecycleService service(TestCaller caller) {
        return new LifecycleService(caller.identity(), caller.authorization(), stores.transactions(), stores.groups(),
            stores.actors(), stores.history());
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

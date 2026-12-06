package de.hsh.favs.sharewise.finance.internal.settlement;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import de.hsh.favs.sharewise.finance.internal.actor.FinancialActor;
import de.hsh.favs.sharewise.finance.internal.actor.MembershipState;
import de.hsh.favs.sharewise.finance.internal.group.FinancialGroup;
import de.hsh.favs.sharewise.finance.internal.group.FinancialGroupState;
import de.hsh.favs.sharewise.finance.internal.group.FinancialRevision;
import de.hsh.favs.sharewise.finance.internal.history.SettlementVersion;
import de.hsh.favs.sharewise.finance.internal.mutation.CommittedMutation;
import de.hsh.favs.sharewise.finance.internal.mutation.MonetaryFailure;
import de.hsh.favs.sharewise.finance.internal.mutation.MonetaryMutationProtocol;
import de.hsh.favs.sharewise.finance.internal.testing.RecordingFinanceStores;
import de.hsh.favs.sharewise.finance.internal.testing.TestCaller;
import de.hsh.favs.sharewise.groups.GroupAuthorizationFailure;
import de.hsh.favs.sharewise.groups.GroupRole;
import de.hsh.favs.sharewise.shared.infra.identifiers.UuidV7Generator;
import de.hsh.favs.sharewise.shared.result.Result;
import de.hsh.favs.sharewise.shared.validation.ValidationError;
import java.math.BigInteger;
import java.time.Clock;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

class SettlementMutationServiceTests {
    private static final UUID GROUP = UUID.randomUUID();
    private static final UUID OTHER = UUID.randomUUID();
    private static final UUID SENDER = UUID.randomUUID();
    private static final UUID RECIPIENT = UUID.randomUUID();
    private static final UUID OUTSIDER = UUID.randomUUID();
    private static final UUID RETAINED = UUID.randomUUID();
    private static final UUID UNKNOWN = UUID.randomUUID();
    private static final UUID ABSENT = UUID.randomUUID();
    private static final FinancialRevision ZERO = new FinancialRevision(0);
    private static final FinancialRevision ONE = ZERO.next();
    private final RecordingFinanceStores stores = new RecordingFinanceStores();
    private final UuidV7Generator keys = new UuidV7Generator(Clock.systemUTC());

    @BeforeEach
    void seed() {
        state(FinancialGroupState.OPEN);
        stores.seedRoot(new FinancialGroup(OTHER, FinancialGroupState.OPEN, ZERO));
        for (UUID active : List.of(SENDER, RECIPIENT, OUTSIDER)) {
            stores.seedActor(new FinancialActor(GROUP, active, MembershipState.ACTIVE, 1));
        }
        stores.seedActor(new FinancialActor(GROUP, RETAINED, MembershipState.REMOVED, 2));
        stores.seedActor(new FinancialActor(OTHER, UNKNOWN, MembershipState.ACTIVE, 1));
    }

    @ParameterizedTest
    @EnumSource(value = FinancialGroupState.class, names = {"OPEN", "CLOSED"})
    void eitherPartyReportsCorrectsAndRemovesInOneSegment(FinancialGroupState lifecycle) {
        state(lifecycle);
        CommittedMutation created = success(service(RECIPIENT).create(create(SENDER, RECIPIENT, Integer.MAX_VALUE)));
        assertEquals(ONE, created.revision());
        assertEquals(7, created.key().version());
        assertEquals(List.of("begin", "groups.lockExisting", "actors.findStates", "groups.advanceRevision",
            "history.append", "COMMIT"), stores.journal());
        stores.resetJournal();
        CommittedMutation corrected = success(service(SENDER).correct(correct(created.key(), ONE, 42)));
        assertEquals(List.of("begin", "groups.lockExisting", "actors.findStates", "history.latestSettlementVersion",
            "groups.advanceRevision", "history.append", "COMMIT"), stores.journal());
        CommittedMutation removed = success(service(RECIPIENT).remove(remove(created.key(), corrected.revision())));
        assertEquals(ONE.next().next(), removed.revision());
        assertEquals(created.key(), removed.key());
        List<SettlementVersion> versions = stores.settlements();
        assertEquals(List.of(Integer.MAX_VALUE, 42, 42), versions.stream().map(v -> v.amount().value()).toList());
        assertTrue(versions.stream().allMatch(v -> v.senderId().equals(SENDER) && v.recipientId().equals(RECIPIENT)));
        assertTrue(versions.getLast().deleted());
        assertEquals(List.of(RECIPIENT, SENDER, RECIPIENT), stores.changeRecords().stream()
            .map(RecordingFinanceStores.ChangeRecord::actorId).toList());
        assertEquals(Result.err(new MonetaryFailure.SettlementNotFound()), service(SENDER).correct(correct(created.key(), ONE, 1)));
        assertEquals(removed.revision(), stores.root(GROUP).orElseThrow().currentRevision());
    }

    @Test
    void retainedCounterpartyIsAllowedButCannotMutate() {
        CommittedMutation created = success(service(SENDER).create(create(RETAINED, SENDER, 500)));
        assertEquals(Result.err(new MonetaryFailure.ActorInactive()), service(RETAINED).remove(remove(created.key(), ONE)));
        success(service(SENDER).correct(correct(created.key(), ONE, 200)));
        assertEquals(2, stores.settlements().size());
    }

    @Test
    void admissionPrecedesValidationAndEveryProtectedAccess() {
        SettlementMutationService denied = service(TestCaller.withoutEvidence(SENDER));
        MonetaryFailure expected = new MonetaryFailure.NotAdmitted(new GroupAuthorizationFailure.AttestationRequired(
            TestCaller.requirement(GROUP)));
        assertEquals(Result.err(expected), denied.create(new SettlementCommands.Create(GROUP, null, null, null)));
        assertEquals(Result.err(expected), denied.correct(correct(ABSENT, ONE, 0)));
        assertEquals(Result.err(expected), denied.remove(remove(ABSENT, ONE)));
        assertEquals(List.of(), stores.journal());
    }

    @Test
    void validationReportsEveryIndependentFieldWithoutOpeningASegment() {
        SettlementCommands.Create invalid = new SettlementCommands.Create(GROUP, null, "not-a-uuid", BigInteger.valueOf(-1));
        MonetaryFailure.InvalidInput error = assertInstanceOf(MonetaryFailure.InvalidInput.class,
            failure(service(SENDER).create(invalid)));
        assertEquals(List.of("senderId", "recipientId", "amountMinor"), error.errors().errors().stream()
            .map(ValidationError::field).toList());
        for (BigInteger amount : List.of(BigInteger.ZERO, BigInteger.valueOf(-1), BigInteger.valueOf(Integer.MAX_VALUE).add(BigInteger.ONE))) {
            assertInstanceOf(MonetaryFailure.InvalidInput.class, failure(service(SENDER).create(
                new SettlementCommands.Create(GROUP, SENDER.toString(), RECIPIENT.toString(), amount))));
        }
        assertInstanceOf(MonetaryFailure.InvalidInput.class, failure(service(SENDER).create(create(SENDER, SENDER, 1))));
        assertInstanceOf(MonetaryFailure.InvalidInput.class, failure(service(SENDER).correct(correct(ABSENT, ZERO, 1))));
        assertInstanceOf(MonetaryFailure.InvalidInput.class, failure(service(SENDER).remove(remove(ABSENT, ZERO))));
        assertEquals(List.of(), stores.journal());
    }

    @Test
    void lifecycleAndCallerChecksPrecedeEntityOrCounterpartyChecks() {
        state(FinancialGroupState.PROVISIONING);
        assertEquals(Result.err(new MonetaryFailure.GroupNotReady()), service(UNKNOWN).create(create(SENDER, RECIPIENT, 1)));
        state(FinancialGroupState.ARCHIVED);
        assertEquals(Result.err(new MonetaryFailure.GroupArchived()), service(UNKNOWN).create(create(SENDER, RECIPIENT, 1)));
        assertEquals(Result.err(new MonetaryFailure.GroupArchived()), service(RETAINED).correct(correct(ABSENT, ONE, 1)));
        assertEquals(Result.err(new MonetaryFailure.GroupArchived()), service(RETAINED).remove(remove(ABSENT, ONE)));
        state(FinancialGroupState.OPEN);
        assertEquals(Result.err(new MonetaryFailure.ActorNotReady()), service(UNKNOWN).remove(remove(ABSENT, ONE)));
        assertEquals(Result.err(new MonetaryFailure.ActorInactive()), service(RETAINED).correct(correct(ABSENT, ONE, 1)));
        assertEquals(Result.err(new MonetaryFailure.SettlementPartyRequired()), service(OUTSIDER).create(create(SENDER, UNKNOWN, 1)));
        assertEquals(Result.err(new MonetaryFailure.ActorNotReady()), service(SENDER).create(create(SENDER, UNKNOWN, 1)));
        assertEquals(ZERO, stores.root(GROUP).orElseThrow().currentRevision());
        assertTrue(stores.settlements().isEmpty());
    }

    @Test
    void unrelatedAdministratorCannotLearnVersionAndUnrelatedWritesDoNotConflict() {
        CommittedMutation created = success(service(SENDER).create(create(SENDER, RECIPIENT, 5)));
        success(service(SENDER).create(create(SENDER, OUTSIDER, 5)));
        SettlementMutationService admin = service(new TestCaller(Optional.of(OUTSIDER), Map.of(GROUP, GroupRole.ADMIN)));
        assertEquals(Result.err(new MonetaryFailure.SettlementPartyRequired()), admin.correct(correct(created.key(), ONE.next(), 10)));
        CommittedMutation corrected = success(service(RECIPIENT).correct(correct(created.key(), ONE, 9)));
        assertEquals(new FinancialRevision(3), corrected.revision());
        assertEquals(Result.err(new MonetaryFailure.SettlementVersionConflict()), service(SENDER).remove(remove(created.key(), ONE)));
        assertEquals(3, stores.settlements().size());
    }

    @Test
    void failureDuringAppendRollsBackAllocation() {
        RuntimeException failure = new IllegalStateException("injected append failure");
        stores.failOn("history.append", failure);
        assertSame(failure, assertThrows(IllegalStateException.class, () -> service(SENDER).create(create(SENDER, RECIPIENT, 1))));
        assertEquals(ZERO, stores.root(GROUP).orElseThrow().currentRevision());
        assertTrue(stores.settlements().isEmpty());
        assertTrue(stores.changeRecords().isEmpty());
    }

    private void state(FinancialGroupState state) {
        stores.seedRoot(new FinancialGroup(GROUP, state, ZERO));
    }
    private SettlementMutationService service(UUID caller) { return service(TestCaller.member(caller, GROUP)); }
    private SettlementMutationService service(TestCaller caller) {
        return new SettlementMutationService(new MonetaryMutationProtocol(caller.identity(), caller.authorization(),
            stores.transactions(), stores.groups(), stores.history()), stores.actors(), stores.history(), keys);
    }
    private static SettlementCommands.Create create(UUID sender, UUID recipient, int amount) {
        return new SettlementCommands.Create(GROUP, sender.toString(), recipient.toString(), BigInteger.valueOf(amount));
    }
    private static SettlementCommands.Correct correct(UUID key, FinancialRevision revision, int amount) {
        return new SettlementCommands.Correct(GROUP, key, Result.ok(revision), BigInteger.valueOf(amount));
    }
    private static SettlementCommands.Remove remove(UUID key, FinancialRevision revision) {
        return new SettlementCommands.Remove(GROUP, key, Result.ok(revision));
    }
    private static CommittedMutation success(Result<CommittedMutation, MonetaryFailure> result) {
        return result.fold(value -> value, error -> { throw new AssertionError(error); });
    }
    private static MonetaryFailure failure(Result<CommittedMutation, MonetaryFailure> result) {
        return result.fold(value -> { throw new AssertionError(value); }, error -> error);
    }
}

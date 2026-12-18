package de.hsh.favs.sharewise.finance.internal.expense;

import static de.hsh.favs.sharewise.finance.internal.expense.ExpenseTestValues.failure;
import static de.hsh.favs.sharewise.finance.internal.expense.ExpenseTestValues.integer;
import static de.hsh.favs.sharewise.finance.internal.expense.ExpenseTestValues.share;
import static de.hsh.favs.sharewise.finance.internal.expense.ExpenseTestValues.success;
import static de.hsh.favs.sharewise.testsupport.groups.GroupEvidenceTestFixture.withEvidence;
import static de.hsh.favs.sharewise.testsupport.identity.IdentityTestFixture.withUser;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import de.hsh.favs.sharewise.finance.internal.accounting.Allocation;
import de.hsh.favs.sharewise.finance.internal.accounting.ExpenseAmount;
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
import de.hsh.favs.sharewise.finance.internal.persistence.generated.enums.ChangeSubject;
import de.hsh.favs.sharewise.finance.internal.persistence.generated.tables.records.ChangeRecordsRecord;
import de.hsh.favs.sharewise.groups.GroupAuthorizationFailure;
import de.hsh.favs.sharewise.shared.result.Result;
import de.hsh.favs.sharewise.testsupport.e2e.E2ETestBase;
import de.hsh.favs.sharewise.testsupport.execution.TestCallbacks;
import de.hsh.favs.sharewise.testsupport.groups.GroupEvidenceTestConfiguration;
import de.hsh.favs.sharewise.testsupport.groups.GroupEvidenceTestFixture;
import de.hsh.favs.sharewise.testsupport.identity.IdentityTestConfiguration;
import de.hsh.favs.sharewise.testsupport.integration.IntegrationTestContext;
import de.hsh.favs.sharewise.testsupport.postgres.JooqStatementCapture.Captured;
import de.hsh.favs.sharewise.testsupport.postgres.JooqStatementCapture;
import de.hsh.favs.sharewise.testsupport.postgres.ProductionEntityScanConfiguration;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Creation dispatched as a production operation with real commits, observed from an independent
 * application-role connection (EXM-T05, T06, T13 and T22 for creation). Callers are admitted through
 * test evidence; the attestation protocol itself is tested over HTTP.
 */
@Tag("e2e")
class ExpenseCreationE2E extends E2ETestBase {

    private static final long SEEDED_HEAD = 7;

    @Test
    void committedCreationsWriteVersionSharesJournalEntryAndHeadAtOneRevision() {
        runCreationTest(fixture -> {
            UUID group = openGroup(fixture);
            UUID payer = actor(fixture, group, MembershipState.ACTIVE);
            UUID alice = actor(fixture, group, MembershipState.ACTIVE);
            UUID bob = actor(fixture, group, MembershipState.ACTIVE);
            ExpenseVersion seeded = new ExpenseVersion(group, UUID.randomUUID(), new FinancialRevision(SEEDED_HEAD),
                    alice, "Earlier", null, new ExpenseAmount(5), SplitStrategy.FIXED, false,
                    List.of(new Allocation(payer, new ExpenseAmount(5))));
            FinanceTestFixture.seedExpense(fixture, seeded, ChangeKind.CREATE);

            // Equal split; the payer does not participate.
            CommittedMutation equal = success(create(fixture, payer, group, new ExpenseInput(" Groceries ", null,
                    integer(1001), "equal", List.of(alice.toString(), bob.toString()), null)));
            assertEquals(group, equal.groupId());
            assertEquals(new FinancialRevision(SEEDED_HEAD + 1), equal.revision());
            assertEquals(7, equal.key().version(), "keys are UUIDv7");
            List<Allocation> equalShares = alice.toString().compareTo(bob.toString()) < 0
                    ? List.of(share(alice, 501), share(bob, 500)) : List.of(share(alice, 500), share(bob, 501));
            ExpenseVersion first = new ExpenseVersion(group, equal.key(), equal.revision(), payer, "Groceries", null,
                    new ExpenseAmount(1001), SplitStrategy.EQUAL, false, equalShares);

            // Fixed split; the payer participates with a zero share.
            CommittedMutation fixed = success(create(fixture, payer, group, new ExpenseInput("Rent", "December\n",
                    integer(ExpenseAmount.MAX_VALUE), "fixed", null, List.of(
                            new ExpenseInput.Share(payer.toString(), integer(0)),
                            new ExpenseInput.Share(alice.toString(), integer(ExpenseAmount.MAX_VALUE))))));
            assertEquals(new FinancialRevision(SEEDED_HEAD + 2), fixed.revision());
            ExpenseVersion second = new ExpenseVersion(group, fixed.key(), fixed.revision(), payer, "Rent",
                    "December", new ExpenseAmount(ExpenseAmount.MAX_VALUE), SplitStrategy.FIXED, false,
                    List.of(share(payer, 0), share(alice, ExpenseAmount.MAX_VALUE)));

            assertEquals(Set.of(seeded, first, second), Set.copyOf(FinanceTestFixture.expenseVersions(fixture, group)),
                    "the earlier version is unchanged and each creation added one complete version");
            List<ChangeRecordsRecord> journal = FinanceTestFixture.changeRecords(fixture, group);
            assertEquals(3, journal.size());
            assertJournalEntry(journal.get(1), equal, payer);
            assertJournalEntry(journal.get(2), fixed, payer);
            assertEquals(fixed.revision(), FinanceTestFixture.root(fixture, group).orElseThrow().currentRevision());
        });
    }

    @Test
    void rejectedCreationsReportTheirCodeAndLeaveTheCommittedStateUnchanged() {
        runCreationTest(fixture -> {
            UUID group = openGroup(fixture);
            UUID payer = actor(fixture, group, MembershipState.ACTIVE);
            UUID alice = actor(fixture, group, MembershipState.ACTIVE);
            UUID left = actor(fixture, group, MembershipState.REMOVED);
            UUID otherGroup = openGroup(fixture);
            UUID elsewhere = actor(fixture, otherGroup, MembershipState.ACTIVE);
            CommittedState before = FinanceTestFixture.committedState(fixture);

            assertEquals(Result.err(new MonetaryFailure.ActorNotReady()),
                    create(fixture, payer, group, equal(alice, UUID.randomUUID())));
            assertEquals(Result.err(new MonetaryFailure.ActorInactive()), create(fixture, payer, group, equal(alice, left)));
            assertEquals(Result.err(new MonetaryFailure.ActorNotReady()), create(fixture, payer, group, equal(elsewhere)),
                    "an actor of another group is unknown in this one");
            assertEquals(Result.err(new MonetaryFailure.ActorNotReady()),
                    create(fixture, UUID.randomUUID(), group, equal(alice)));
            assertEquals(Result.err(new MonetaryFailure.ActorInactive()), create(fixture, left, group, equal(alice)));
            assertEquals(Result.err(new MonetaryFailure.ActorNotReady()), create(fixture, elsewhere, group, equal(alice)));
            assertEquals(Result.err(new MonetaryFailure.NotAdmitted(new GroupAuthorizationFailure.AttestationRequired(
                    GroupEvidenceTestFixture.requirement(group)))),
                    withUser(payer, () -> withEvidence(Map.of(),
                            () -> ExpenseDispatch.create(fixture, group, equal(alice)))));
            assertInstanceOf(MonetaryFailure.InvalidInput.class, failure(create(fixture, payer, group,
                    new ExpenseInput("", null, integer(1), "equal", List.of(alice.toString()), null))));

            assertEquals(before, FinanceTestFixture.committedState(fixture));
        });
    }

    @Test
    void creationRequiresAnOpenRootAndNeverCreatesOne() {
        runCreationTest(fixture -> {
            UUID missing = UUID.randomUUID();
            Map<FinancialGroupState, UUID> groups = Map.of(
                    FinancialGroupState.PROVISIONING, seededGroup(fixture, FinancialGroupState.PROVISIONING),
                    FinancialGroupState.CLOSED, seededGroup(fixture, FinancialGroupState.CLOSED),
                    FinancialGroupState.ARCHIVED, seededGroup(fixture, FinancialGroupState.ARCHIVED));
            Map<UUID, UUID> payers = new HashMap<>();
            for (UUID group : groups.values()) {
                payers.put(group, actor(fixture, group, MembershipState.ACTIVE));
            }
            CommittedState before = FinanceTestFixture.committedState(fixture);

            assertEquals(Result.err(new MonetaryFailure.GroupNotReady()),
                    create(fixture, UUID.randomUUID(), missing, equal(UUID.randomUUID())));
            UUID provisioning = groups.get(FinancialGroupState.PROVISIONING);
            assertEquals(Result.err(new MonetaryFailure.GroupNotReady()),
                    create(fixture, payers.get(provisioning), provisioning, equal(payers.get(provisioning))));
            for (FinancialGroupState state : List.of(FinancialGroupState.CLOSED, FinancialGroupState.ARCHIVED)) {
                UUID group = groups.get(state);
                assertEquals(Result.err(new MonetaryFailure.GroupNotOpen()),
                        create(fixture, payers.get(group), group, equal(payers.get(group))), state.name());
            }

            assertEquals(before, FinanceTestFixture.committedState(fixture));
            assertEquals(Optional.empty(), FinanceTestFixture.root(fixture, missing));
        });
    }

    /** 13108 shares need 65540 bind parameters in a single insert, more than PostgreSQL accepts. */
    @Test
    void sharesOfAnyCountThatTheIngressAdmitsAreWrittenAndUnknownOnesAreReported() {
        runCreationTest(fixture -> {
            int count = 13_108;
            UUID group = openGroup(fixture);
            UUID payer = actor(fixture, group, MembershipState.ACTIVE);
            List<UUID> participants = FinanceTestFixture.seedActiveActors(fixture, group, count);

            CommittedMutation committed = success(create(fixture, payer, group, equal(participants)));

            ExpenseVersion stored = FinanceTestFixture.expenseVersions(fixture, group).getFirst();
            assertEquals(committed.key(), stored.key());
            assertEquals(count, stored.shares().size());
            assertEquals(Set.copyOf(participants), Set.copyOf(stored.shares().stream()
                    .map(Allocation::participantId).toList()));

            List<UUID> unknown = new ArrayList<>(count);
            for (int index = 0; index < count; index++) {
                unknown.add(UUID.randomUUID());
            }
            CommittedState before = FinanceTestFixture.committedState(fixture);
            assertEquals(Result.err(new MonetaryFailure.ActorNotReady()), create(fixture, payer, group, equal(unknown)));
            assertEquals(before, FinanceTestFixture.committedState(fixture));
        });
    }

    @Test
    void monetaryOperationsReadNarrowActorFactsAfterLockWithoutRecheckingTheCaller() {
        runTest(fixture -> {
            JooqStatementCapture capture = fixture.context().getBean(JooqStatementCapture.class);
            UUID group = openGroup(fixture);
            UUID payer = actor(fixture, group, MembershipState.ACTIVE);
            UUID participant = actor(fixture, group, MembershipState.ACTIVE);
            Captured<Result<CommittedMutation, MonetaryFailure>> creation = capture.run(() ->
                    create(fixture, payer, group, equal(participant)));
            CommittedMutation created = success(creation.value());
            assertActorReads(creation.sql(), 1);
            Captured<Result<CommittedMutation, MonetaryFailure>> correction = capture.run(() ->
                    ExpenseDispatch.correctAs(fixture, payer, group, created.key(), created.revision().value(),
                            equal(participant, payer)));
            CommittedMutation corrected = success(correction.value());
            assertActorReads(correction.sql(), 1);
            Captured<Result<CommittedMutation, MonetaryFailure>> removal = capture.run(() ->
                    ExpenseDispatch.removeAs(fixture, payer, group, created.key(), corrected.revision().value()));
            success(removal.value());
            assertActorReads(removal.sql(), 1);
            UUID inactive = actor(fixture, group, MembershipState.REMOVED);
            Captured<Result<CommittedMutation, MonetaryFailure>> rejected = capture.run(() ->
                    create(fixture, inactive, group, equal(UUID.randomUUID())));
            assertEquals(Result.err(new MonetaryFailure.ActorInactive()), rejected.value());
            assertActorReads(rejected.sql(), 1);
            assertEquals(2, rejected.sql().size(), rejected.sql()::toString);
        }, ProductionEntityScanConfiguration.class, IdentityTestConfiguration.class,
                GroupEvidenceTestConfiguration.class, JooqStatementCapture.CaptureConfiguration.class);
    }

    private static void assertActorReads(List<String> sql, long expected) {
        assertTrue(sql.getFirst().contains("for update"), sql::toString);
        List<String> actorReads = sql.stream().filter(statement -> statement.contains("from \"finance\".\"actors\"")).toList();
        assertEquals(expected, actorReads.size(), sql::toString);
        assertTrue(actorReads.stream().noneMatch(statement -> statement.contains("upstream_revision")), sql::toString);
    }

    private void runCreationTest(TestCallbacks.Action<IntegrationTestContext> test) {
        runTest(test, ProductionEntityScanConfiguration.class, IdentityTestConfiguration.class,
                GroupEvidenceTestConfiguration.class);
    }

    private static Result<CommittedMutation, MonetaryFailure> create(IntegrationTestContext fixture, UUID caller,
            UUID group, ExpenseInput input) {
        return ExpenseDispatch.createAs(fixture, caller, group, input);
    }

    private static UUID openGroup(IntegrationTestContext fixture) throws SQLException {
        return seededGroup(fixture, FinancialGroupState.OPEN);
    }

    private static UUID seededGroup(IntegrationTestContext fixture, FinancialGroupState state) throws SQLException {
        UUID group = UUID.randomUUID();
        FinanceTestFixture.seedRoot(fixture, group, state, SEEDED_HEAD);
        return group;
    }

    private static UUID actor(IntegrationTestContext fixture, UUID group, MembershipState state) throws SQLException {
        UUID user = UUID.randomUUID();
        FinanceTestFixture.seedActor(fixture, new FinancialActor(group, user, state, 1));
        return user;
    }

    private static void assertJournalEntry(ChangeRecordsRecord entry, CommittedMutation expense, UUID author) {
        assertEquals(expense.revision().value(), entry.getRevision());
        assertEquals(ChangeSubject.expense, entry.getSubject());
        assertEquals(de.hsh.favs.sharewise.finance.internal.persistence.generated.enums.ChangeKind.create,
                entry.getKind());
        assertEquals(author, entry.getActorId());
        assertEquals(expense.key(), entry.getExpenseKey());
        assertNull(entry.getNewState(), "an expense entry carries no group state");
    }

    private static ExpenseInput equal(UUID... participants) {
        return equal(List.of(participants));
    }

    private static ExpenseInput equal(List<UUID> participants) {
        List<String> ids = new ArrayList<>(participants.size());
        for (UUID participant : participants) {
            ids.add(participant.toString());
        }
        return new ExpenseInput("Lunch", null, integer(ExpenseAmount.MAX_VALUE), "equal", ids, null);
    }
}

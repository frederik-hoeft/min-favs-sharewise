package de.hsh.favs.sharewise.groups.internal.persistence;

import static de.hsh.favs.sharewise.finance.internal.events.GroupDeliveryFixture.LISTENERS;
import static de.hsh.favs.sharewise.finance.internal.events.GroupDeliveryFixture.MEMBERSHIP_ADDED;
import static de.hsh.favs.sharewise.finance.internal.events.GroupDeliveryFixture.MEMBERSHIP_REMOVED;
import static de.hsh.favs.sharewise.finance.internal.events.GroupDeliveryFixture.awaitActor;
import static de.hsh.favs.sharewise.finance.internal.events.GroupDeliveryFixture.awaitDelivered;
import static de.hsh.favs.sharewise.groups.internal.persistence.GroupE2ESupport.ALICE;
import static de.hsh.favs.sharewise.groups.internal.persistence.GroupE2ESupport.BOB;
import static de.hsh.favs.sharewise.groups.internal.persistence.GroupE2ESupport.change;
import static de.hsh.favs.sharewise.groups.internal.persistence.GroupE2ESupport.create;
import static de.hsh.favs.sharewise.groups.internal.persistence.GroupE2ESupport.invitation;
import static de.hsh.favs.sharewise.groups.internal.persistence.GroupE2ESupport.membershipRevision;
import static de.hsh.favs.sharewise.groups.internal.persistence.GroupE2ESupport.ok;
import static de.hsh.favs.sharewise.groups.internal.persistence.GroupE2ESupport.redeem;
import static de.hsh.favs.sharewise.groups.internal.persistence.GroupE2ESupport.workspace;
import static de.hsh.favs.sharewise.testsupport.postgres.PostgresLockWaits.WAIT;
import static de.hsh.favs.sharewise.testsupport.postgres.PostgresLockWaits.awaitLockWaiters;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import de.hsh.favs.sharewise.finance.internal.actor.FinancialActor;
import de.hsh.favs.sharewise.finance.internal.actor.MembershipState;
import de.hsh.favs.sharewise.finance.internal.persistence.FinanceTestFixture;
import de.hsh.favs.sharewise.finance.internal.persistence.FinanceTestFixture.CommittedState;
import de.hsh.favs.sharewise.groups.events.GroupMemberAddedV1;
import de.hsh.favs.sharewise.groups.events.GroupMemberRemovedV1;
import de.hsh.favs.sharewise.groups.internal.application.invitation.CreatedInvitation;
import de.hsh.favs.sharewise.groups.internal.application.membership.MembershipChange;
import de.hsh.favs.sharewise.testsupport.e2e.E2ETestBase;
import de.hsh.favs.sharewise.testsupport.execution.TestCallbacks;
import de.hsh.favs.sharewise.testsupport.identity.IdentityTestConfiguration;
import de.hsh.favs.sharewise.testsupport.integration.IntegrationTestContext;
import de.hsh.favs.sharewise.testsupport.messaging.AsyncDeliveries;
import de.hsh.favs.sharewise.testsupport.messaging.EventPublications;
import de.hsh.favs.sharewise.testsupport.messaging.EventPublications.StoredPublication;
import de.hsh.favs.sharewise.testsupport.messaging.TestEventPublisher;
import de.hsh.favs.sharewise.testsupport.postgres.BoundedStatementsConfiguration;
import de.hsh.favs.sharewise.testsupport.postgres.MigrationScripts;
import de.hsh.favs.sharewise.testsupport.postgres.PostgresLockWaits;
import de.hsh.favs.sharewise.testsupport.postgres.ProductionEntityScanConfiguration;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.Executable;
import org.springframework.modulith.events.FailedEventPublications;
import org.springframework.modulith.events.ResubmissionOptions;

/**
 * The operator script that resolves a contradicting membership fact, executed from its production
 * file as the migrator against the real Group services, publication registry and Finance listener.
 * The tests start from a group that Bob joined at revision 2, with a false removal at the same
 * revision retained as {@code FAILED}; one test covers the opposite delivery order.
 */
@Tag("e2e")
class MembershipContradictionRecoveryE2E extends E2ETestBase {

    private static final String SCRIPT = "db/recovery/resolve_membership_contradiction.sql";
    private static final String FAILED = "FAILED";
    private static final long CONTRADICTED = 2;
    private static final long FUTURE = 100;

    @Test
    void agreeingActorIsKeptAndOnlyThePublicationIsDeleted() {
        runRecoveryTest(fixture -> {
            UUID group = contradictedGroup(fixture).group();
            CommittedState before = FinanceTestFixture.committedState(fixture);

            recover(fixture, group);

            assertEquals(before, FinanceTestFixture.committedState(fixture));
            assertEquals(List.of(), publications(fixture));
        });
    }

    /** The corrected actor keeps its revision, so the next real fact applies normally. */
    @Test
    void wrongActorIsCorrectedAndOnlyThePairsPublicationsAreDeleted() {
        runRecoveryTest(fixture -> {
            Contradiction contradiction = contradictedGroup(fixture);
            UUID group = contradiction.group();
            removeFromGroupWithoutFact(fixture, BOB);
            // The pair's first fact after a lost completion, then publications outside the pair.
            retainFailedAddition(fixture, group, BOB, CONTRADICTED);
            retainFailedAddition(fixture, group, BOB, 20);
            retainFailedAddition(fixture, group, ALICE, CONTRADICTED);
            retainFailedAddition(fixture, UUID.randomUUID(), BOB, CONTRADICTED);
            List<StoredPublication> unrelated = publications(fixture).stream()
                .filter(publication -> !isOfPair(publication, group)).toList();
            assertEquals(3, unrelated.size());

            recover(fixture, group);

            assertEquals(new FinancialActor(group, BOB, MembershipState.REMOVED, CONTRADICTED), bob(fixture, group));
            assertEquals(unrelated, publications(fixture));

            executeAsMigrator(fixture, "DELETE FROM messaging.event_publication");
            ok(redeem(fixture, BOB, contradiction.link()));
            awaitActor(fixture, group, BOB, MembershipState.ACTIVE, 3);
            awaitDelivered(fixture);
        });
    }

    /**
     * The opposite delivery order: Finance applied the false removal first, so the real join is the
     * contradicting fact and Group still has Bob as a member. Repeating the command changes nothing,
     * and the next real fact applies normally.
     */
    @Test
    void removedActorIsRestoredWhenTheRealAdditionIsOutstanding() {
        runRecoveryTest(fixture -> {
            Contradiction contradiction = groupWithContradictingAddition(fixture);
            UUID group = contradiction.group();
            FinancialActor alice = new FinancialActor(group, ALICE, MembershipState.ACTIVE, 1);
            assertEquals(List.of(alice, new FinancialActor(group, BOB, MembershipState.REMOVED, CONTRADICTED)),
                FinanceTestFixture.actors(fixture, group));
            // All outside the pair: only the addition can show that its contradiction is outstanding.
            retainFailedRemoval(fixture, group, BOB, 20);
            retainFailedRemoval(fixture, group, ALICE, CONTRADICTED);
            retainFailedRemoval(fixture, UUID.randomUUID(), BOB, CONTRADICTED);
            List<StoredPublication> unrelated = publications(fixture).stream()
                .filter(publication -> !isOfPair(publication, group)).toList();
            assertEquals(3, unrelated.size());

            recover(fixture, group);

            assertEquals(List.of(alice, new FinancialActor(group, BOB, MembershipState.ACTIVE, CONTRADICTED)),
                FinanceTestFixture.actors(fixture, group));
            assertEquals(unrelated, publications(fixture));
            assertEquals(CONTRADICTED, membershipRevision(fixture, group));

            assertChangesNothing(fixture, () -> recover(fixture, group));

            executeAsMigrator(fixture, "DELETE FROM messaging.event_publication");
            ok(change(fixture, BOB, group, contradiction.bobMembership(), new MembershipChange.Remove()));
            awaitActor(fixture, group, BOB, MembershipState.REMOVED, 3);
            awaitDelivered(fixture);
        });
    }

    /** Nothing changes even if Group disagrees, and redelivery completes the publication as stale. */
    @Test
    void newerRevisionIsNeverOverwritten() {
        runRecoveryTest(fixture -> {
            Contradiction contradiction = contradictedGroup(fixture);
            UUID group = contradiction.group();
            ok(change(fixture, BOB, group, contradiction.bobMembership(), new MembershipChange.Remove()));
            awaitActor(fixture, group, BOB, MembershipState.REMOVED, 3);
            ok(redeem(fixture, BOB, contradiction.link()));
            awaitActor(fixture, group, BOB, MembershipState.ACTIVE, 4);
            awaitOnlyContradictionOutstanding(fixture);
            removeFromGroupWithoutFact(fixture, BOB);

            assertChangesNothing(fixture, () -> recover(fixture, group));

            CommittedState before = FinanceTestFixture.committedState(fixture);
            resubmit(fixture);
            awaitDelivered(fixture);
            assertEquals(before, FinanceTestFixture.committedState(fixture), "the redelivery was stale");
        });
    }

    /**
     * A newer fact already being delivered commits while the script waits for the Finance root.
     * The script then evaluates the superseded actor, although Group still disagrees with it.
     */
    @Test
    void newerFactCommittedWhileTheScriptWaitsIsNotOverwritten() {
        runRecoveryTest(fixture -> {
            UUID group = contradictedGroup(fixture).group();
            try (ExecutorService executor = Executors.newSingleThreadExecutor();
                 Connection holder = FinanceTestFixture.lockRoot(fixture, group)) {
                TestEventPublisher.publishCommitted(fixture,
                    new GroupMemberRemovedV1(UUID.randomUUID(), group, BOB, 3, Instant.now()));
                awaitLockWaiters(fixture, holder, 1, WAIT);
                Future<?> recovery = executor.submit(() -> {
                    recover(fixture, group);
                    return null;
                });
                awaitLockWaiters(fixture, holder, 2, WAIT);
                holder.commit();
                PostgresLockWaits.await(recovery);
            }

            awaitOnlyContradictionOutstanding(fixture);
            assertEquals(new FinancialActor(group, BOB, MembershipState.REMOVED, 3), bob(fixture, group));
        });
    }

    /**
     * The script takes the Group row before the Finance root: while it waits for the root, a Group
     * leave waits for the script and a redelivery queues behind it. Both then apply to the resolved
     * state.
     */
    @Test
    void groupWriteAndInFlightDeliveryWaitForTheScript() {
        runRecoveryTest(fixture -> {
            Contradiction contradiction = contradictedGroup(fixture);
            UUID group = contradiction.group();
            try (ExecutorService executor = Executors.newFixedThreadPool(2);
                 Connection holder = FinanceTestFixture.lockRoot(fixture, group)) {
                Future<?> recovery = executor.submit(() -> {
                    recover(fixture, group);
                    return null;
                });
                awaitLockWaiters(fixture, holder, 1, WAIT);
                Future<?> leave = executor.submit(() -> ok(change(fixture, BOB, group,
                    contradiction.bobMembership(), new MembershipChange.Remove())));
                awaitLockWaiters(fixture, holder, 2, WAIT);
                resubmit(fixture);
                awaitLockWaiters(fixture, holder, 3, WAIT);
                assertFalse(recovery.isDone());
                assertFalse(leave.isDone());
                holder.commit();
                PostgresLockWaits.await(recovery);
                PostgresLockWaits.await(leave);
            }

            awaitActor(fixture, group, BOB, MembershipState.REMOVED, 3);
            awaitDelivered(fixture);
            AsyncDeliveries.awaitIdle(fixture);
            assertEquals(List.of(), publications(fixture));
            assertEquals(new FinancialActor(group, BOB, MembershipState.REMOVED, 3), bob(fixture, group));
        });
    }

    /** Without the abort, the absent members of a missing group would remove Bob in Finance. */
    @Test
    void missingGroupRootAbortsWithoutChanges() {
        runRecoveryTest(fixture -> {
            UUID group = contradictedGroup(fixture).group();
            executeAsMigrator(fixture, """
                DELETE FROM groups.invitations;
                DELETE FROM groups.group_members;
                DELETE FROM groups.groups;
                """);

            assertAborts(fixture, group, "Group root " + group + " does not exist");
        });
    }

    /**
     * Actors normally reference their root; the test removes that constraint so a retained actor
     * proves that the abort, not the absence of an actor, prevents the change.
     */
    @Test
    void missingFinanceRootAbortsWithoutChanges() {
        runRecoveryTest(fixture -> {
            UUID group = contradictedGroup(fixture).group();
            removeFromGroupWithoutFact(fixture, BOB);
            executeAsMigrator(fixture, """
                ALTER TABLE finance.actors DROP CONSTRAINT actors_group_id_fkey;
                DELETE FROM finance.groups;
                """);

            assertAborts(fixture, group, "Finance root " + group + " does not exist");
        });
    }

    /**
     * A defective producer contradicts itself at a revision that Group, at revision 2, has not
     * reached. Group also disagrees with the actor, so without the abort the script would both
     * correct the actor and settle the pair at a revision that makes the facts 3 to 99 stale.
     */
    @Test
    void revisionAheadOfGroupAbortsWithoutChanges() {
        runRecoveryTest(fixture -> {
            UUID group = contradictedGroup(fixture).group();
            TestEventPublisher.publishCommitted(fixture,
                new GroupMemberAddedV1(UUID.randomUUID(), group, BOB, FUTURE, Instant.now()));
            awaitActor(fixture, group, BOB, MembershipState.ACTIVE, FUTURE);
            // The initial contradiction is stale now and leaves only the future pair.
            resubmit(fixture);
            awaitDelivered(fixture);
            TestEventPublisher.publishCommitted(fixture,
                new GroupMemberRemovedV1(UUID.randomUUID(), group, BOB, FUTURE, Instant.now()));
            awaitOnlyContradictionOutstanding(fixture);
            retainFailedAddition(fixture, group, BOB, FUTURE);
            removeFromGroupWithoutFact(fixture, BOB);

            assertAborts(fixture, group, FUTURE, "Revision " + FUTURE + " exceeds membership revision "
                + CONTRADICTED + " of group " + group);

            assertEquals(new FinancialActor(group, BOB, MembershipState.ACTIVE, FUTURE), bob(fixture, group));
            assertEquals(2, publications(fixture).size());
        });
    }

    /**
     * The command that resolved revision 2 is repeated after Bob's leave at revision 3, which Finance
     * has not received. Group then disagrees with the actor only because that delivery is pending.
     */
    @Test
    void repeatedRecoveryDoesNotAnticipateAnUndeliveredNewerFact() {
        runRecoveryTest(fixture -> {
            UUID group = resolvedGroupWithUndeliveredLeave(fixture);

            assertChangesNothing(fixture, () -> recover(fixture, group));

            assertEquals(new FinancialActor(group, BOB, MembershipState.ACTIVE, CONTRADICTED), bob(fixture, group));
            deliverLeave(fixture, group);
        });
    }

    /** A lost completion of the fact that the actor retains is outstanding, but contradicts nothing. */
    @Test
    void outstandingFactThatAgreesWithTheActorIsNotAContradiction() {
        runRecoveryTest(fixture -> {
            UUID group = resolvedGroupWithUndeliveredLeave(fixture);
            retainFailedAddition(fixture, group, BOB, CONTRADICTED);

            assertChangesNothing(fixture, () -> recover(fixture, group));

            assertEquals(2, publications(fixture).size());
            deliverLeave(fixture, group);
        });
    }

    private void runRecoveryTest(TestCallbacks.Action<IntegrationTestContext> test) {
        runTest(test, ProductionEntityScanConfiguration.class, IdentityTestConfiguration.class,
            TestEventPublisher.Configuration.class, BoundedStatementsConfiguration.class);
    }

    private record Contradiction(UUID group, CreatedInvitation link, UUID bobMembership) {
    }

    private static Contradiction contradictedGroup(IntegrationTestContext fixture) throws SQLException {
        GroupTestFixture.provision(fixture, ALICE, BOB);
        UUID group = ok(create(fixture, ALICE, "Trip")).id();
        CreatedInvitation link = invitation(fixture, group, null, null);
        ok(redeem(fixture, BOB, link));
        awaitActor(fixture, group, BOB, MembershipState.ACTIVE, CONTRADICTED);
        awaitDelivered(fixture);

        TestEventPublisher.publishCommitted(fixture,
            new GroupMemberRemovedV1(UUID.randomUUID(), group, BOB, CONTRADICTED, Instant.now()));
        awaitOnlyContradictionOutstanding(fixture);
        return new Contradiction(group, link, workspace(fixture, BOB, group).callerMembershipId());
    }

    /** Finance knows Bob only from a false removal at the revision that his join is then assigned. */
    private static Contradiction groupWithContradictingAddition(IntegrationTestContext fixture) throws SQLException {
        GroupTestFixture.provision(fixture, ALICE, BOB);
        UUID group = ok(create(fixture, ALICE, "Trip")).id();
        CreatedInvitation link = invitation(fixture, group, null, null);
        TestEventPublisher.publishCommitted(fixture,
            new GroupMemberRemovedV1(UUID.randomUUID(), group, BOB, CONTRADICTED, Instant.now()));
        awaitActor(fixture, group, BOB, MembershipState.REMOVED, CONTRADICTED);
        awaitDelivered(fixture);

        ok(redeem(fixture, BOB, link));
        awaitOnlyOutstanding(fixture, MEMBERSHIP_ADDED, MEMBERSHIP_REMOVED);
        return new Contradiction(group, link, workspace(fixture, BOB, group).callerMembershipId());
    }

    /**
     * The contradiction is resolved, with Bob active at revision 2. His leave at revision 3 has
     * committed in Group, but Finance cannot apply it until {@link #deliverLeave} is called.
     */
    private static UUID resolvedGroupWithUndeliveredLeave(IntegrationTestContext fixture) throws SQLException {
        Contradiction contradiction = contradictedGroup(fixture);
        UUID group = contradiction.group();
        recover(fixture, group);
        assertEquals(List.of(), publications(fixture));

        executeAsMigrator(fixture, "REVOKE UPDATE ON finance.actors FROM sharewise_app");
        ok(change(fixture, BOB, group, contradiction.bobMembership(), new MembershipChange.Remove()));
        EventPublications.awaitSingle(fixture, MEMBERSHIP_REMOVED, "failed delivery of the leave",
            publication -> FAILED.equals(publication.status()));
        return group;
    }

    /** Lets Finance apply the leave and redelivers every failed publication. */
    private static void deliverLeave(IntegrationTestContext fixture, UUID group) throws SQLException {
        executeAsMigrator(fixture, "GRANT UPDATE ON finance.actors TO sharewise_app");
        resubmit(fixture);
        awaitActor(fixture, group, BOB, MembershipState.REMOVED, 3);
        awaitDelivered(fixture);
    }

    /** Waits until the contradicting removal has failed and no other publication is outstanding. */
    private static void awaitOnlyContradictionOutstanding(IntegrationTestContext fixture) throws SQLException {
        awaitOnlyOutstanding(fixture, MEMBERSHIP_REMOVED, MEMBERSHIP_ADDED);
    }

    private static void awaitOnlyOutstanding(IntegrationTestContext fixture, String contradicting, String completed)
            throws SQLException {
        EventPublications.awaitCompleted(fixture, List.of(completed));
        EventPublications.awaitSingle(fixture, contradicting, "failed contradicting fact of " + contradicting,
            publication -> FAILED.equals(publication.status()));
        assertEquals(1, publications(fixture).size());
    }

    private static void assertAborts(IntegrationTestContext fixture, UUID group, String message) throws SQLException {
        assertAborts(fixture, group, CONTRADICTED, message);
    }

    private static void assertAborts(IntegrationTestContext fixture, UUID group, long revision, String message)
            throws SQLException {
        assertChangesNothing(fixture, () -> {
            SQLException failure = assertThrows(SQLException.class, () -> recover(fixture, group, revision));
            assertTrue(failure.getMessage().contains(message), failure.getMessage());
        });
    }

    private static void assertChangesNothing(IntegrationTestContext fixture, Executable action)
            throws SQLException {
        CommittedState finance = FinanceTestFixture.committedState(fixture);
        List<StoredPublication> publications = publications(fixture);

        assertDoesNotThrow(action);

        assertEquals(finance, FinanceTestFixture.committedState(fixture));
        assertEquals(publications, publications(fixture));
    }

    private static void recover(IntegrationTestContext fixture, UUID group) throws SQLException {
        recover(fixture, group, CONTRADICTED);
    }

    private static void recover(IntegrationTestContext fixture, UUID group, long revision) throws SQLException {
        executeAsMigrator(fixture, recoverySql(group, BOB, revision));
    }

    /** The production script with psql's client-side processing: its error mode and its variables. */
    private static String recoverySql(UUID group, UUID user, long revision) {
        String sql = MigrationScripts.read(SCRIPT).replace("\\set ON_ERROR_STOP on\n", "")
            .replace(":'group_id'", "'" + group + "'")
            .replace(":'user_id'", "'" + user + "'")
            .replace(":'revision'", "'" + revision + "'");
        assertFalse(sql.contains("\\") || sql.contains(":'"), "psql syntax this test does not process");
        return sql;
    }

    /** A producer defect: the membership disappears without a revision or a fact. */
    private static void removeFromGroupWithoutFact(IntegrationTestContext fixture, UUID user) throws SQLException {
        executeAsMigrator(fixture, "DELETE FROM groups.group_members WHERE user_id = '" + user + "'");
    }

    /** A failed addition, derived from the retained contradicting removal. */
    private static void retainFailedAddition(IntegrationTestContext fixture, UUID group, UUID user, long revision)
            throws SQLException {
        retainFailed(fixture, MEMBERSHIP_ADDED, GroupMemberAddedV1.class, MEMBERSHIP_REMOVED, group, user, revision);
    }

    /** A failed removal, derived from the retained contradicting addition. */
    private static void retainFailedRemoval(IntegrationTestContext fixture, UUID group, UUID user, long revision)
            throws SQLException {
        retainFailed(fixture, MEMBERSHIP_REMOVED, GroupMemberRemovedV1.class, MEMBERSHIP_ADDED, group, user, revision);
    }

    /** A publication as a failed delivery leaves it, derived from the contradicting listener's only one. */
    private static void retainFailed(IntegrationTestContext fixture, String listener, Class<?> eventType,
            String contradicting, UUID group, UUID user, long revision) throws SQLException {
        try (Connection migrator = fixture.database().connectAsMigrator();
             PreparedStatement insert = migrator.prepareStatement("""
                 INSERT INTO messaging.event_publication
                     (id, listener_id, event_type, serialized_event, publication_date, status, completion_attempts)
                 SELECT gen_random_uuid(), ?, ?, (serialized_event::jsonb || jsonb_build_object(
                     'groupId', ?::uuid, 'userId', ?::uuid, 'membershipRevision', ?::bigint))::text, now(), 'FAILED', 1
                 FROM messaging.event_publication WHERE listener_id = ?
                 """)) {
            insert.setString(1, listener);
            insert.setString(2, eventType.getName());
            insert.setObject(3, group);
            insert.setObject(4, user);
            insert.setLong(5, revision);
            insert.setString(6, contradicting);
            assertEquals(1, insert.executeUpdate());
        }
    }

    private static boolean isOfPair(StoredPublication publication, UUID group) {
        String event = publication.serializedEvent().replace(" ", "");
        return event.contains(group.toString()) && event.contains(BOB.toString())
            && event.matches(".*\"membershipRevision\":" + CONTRADICTED + "[,}].*");
    }

    private static FinancialActor bob(IntegrationTestContext fixture, UUID group) throws SQLException {
        return FinanceTestFixture.actors(fixture, group).stream()
            .filter(actor -> actor.userId().equals(BOB)).findFirst().orElseThrow();
    }

    private static List<StoredPublication> publications(IntegrationTestContext fixture) throws SQLException {
        return EventPublications.forListeners(fixture, LISTENERS);
    }

    private static void resubmit(IntegrationTestContext fixture) {
        fixture.context().getBean(FailedEventPublications.class).resubmit(ResubmissionOptions.defaults());
    }

    private static void executeAsMigrator(IntegrationTestContext fixture, String sql) throws SQLException {
        try (Connection migrator = fixture.database().connectAsMigrator();
             Statement statement = migrator.createStatement()) {
            statement.execute(sql);
        }
    }
}

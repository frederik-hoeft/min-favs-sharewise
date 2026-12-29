package de.hsh.favs.sharewise.groups.internal.persistence;

import static de.hsh.favs.sharewise.finance.internal.events.GroupDeliveryFixture.LISTENERS;
import static de.hsh.favs.sharewise.finance.internal.events.GroupDeliveryFixture.MEMBERSHIP_ADDED;
import static de.hsh.favs.sharewise.finance.internal.events.GroupDeliveryFixture.MEMBERSHIP_REMOVED;
import static de.hsh.favs.sharewise.finance.internal.events.GroupDeliveryFixture.awaitDelivered;
import static de.hsh.favs.sharewise.groups.internal.persistence.GroupConcurrencyFixture.LOCK_WAIT_TIMEOUT;
import static de.hsh.favs.sharewise.groups.internal.persistence.GroupConcurrencyFixture.lockGroup;
import static de.hsh.favs.sharewise.groups.internal.persistence.GroupE2ESupport.ALICE;
import static de.hsh.favs.sharewise.groups.internal.persistence.GroupE2ESupport.BOB;
import static de.hsh.favs.sharewise.groups.internal.persistence.GroupE2ESupport.change;
import static de.hsh.favs.sharewise.groups.internal.persistence.GroupE2ESupport.create;
import static de.hsh.favs.sharewise.groups.internal.persistence.GroupE2ESupport.invitation;
import static de.hsh.favs.sharewise.groups.internal.persistence.GroupE2ESupport.membershipRevision;
import static de.hsh.favs.sharewise.groups.internal.persistence.GroupE2ESupport.ok;
import static de.hsh.favs.sharewise.groups.internal.persistence.GroupE2ESupport.query;
import static de.hsh.favs.sharewise.groups.internal.persistence.GroupE2ESupport.redeem;
import static de.hsh.favs.sharewise.groups.internal.persistence.GroupE2ESupport.workspace;
import static de.hsh.favs.sharewise.testsupport.postgres.PostgresLockWaits.await;
import static de.hsh.favs.sharewise.testsupport.postgres.PostgresLockWaits.awaitLockWaiters;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;

import de.hsh.favs.sharewise.finance.internal.actor.FinancialActor;
import de.hsh.favs.sharewise.finance.internal.actor.MembershipState;
import de.hsh.favs.sharewise.finance.internal.persistence.FinanceTestFixture;
import de.hsh.favs.sharewise.groups.events.GroupMemberAddedV1;
import de.hsh.favs.sharewise.groups.events.GroupMemberRemovedV1;
import de.hsh.favs.sharewise.groups.internal.application.GroupFailure;
import de.hsh.favs.sharewise.groups.internal.application.invitation.CreatedInvitation;
import de.hsh.favs.sharewise.groups.internal.application.invitation.InvitationRedemption;
import de.hsh.favs.sharewise.groups.internal.application.membership.MembershipChange;
import de.hsh.favs.sharewise.groups.internal.application.membership.MembershipChangeStatus;
import de.hsh.favs.sharewise.shared.result.Result;
import de.hsh.favs.sharewise.testsupport.e2e.E2ETestBase;
import de.hsh.favs.sharewise.testsupport.execution.Eventually;
import de.hsh.favs.sharewise.testsupport.identity.IdentityTestConfiguration;
import de.hsh.favs.sharewise.testsupport.integration.IntegrationTestContext;
import de.hsh.favs.sharewise.testsupport.messaging.EventPublications;
import de.hsh.favs.sharewise.testsupport.messaging.EventPublications.StoredPublication;
import de.hsh.favs.sharewise.testsupport.postgres.BoundedStatementsConfiguration;
import de.hsh.favs.sharewise.testsupport.postgres.ProductionEntityScanConfiguration;
import de.hsh.favs.sharewise.testsupport.transactions.CommitFailures;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.modulith.events.FailedEventPublications;
import org.springframework.modulith.events.ResubmissionOptions;
import tools.jackson.databind.json.JsonMapper;

/**
 * The producer guarantee that lets Finance treat every fact that is not newer as settled
 * (P93C-T05): concurrent membership changes commit distinct consecutive revisions, and each
 * committed change leaves exactly one durable fact with its user, resulting state and revision.
 * Changes queue on the held group row; delivery is held by a revoked Finance privilege, so every
 * committed publication stays observable in the registry.
 */
@Tag("e2e")
class GroupMembershipFactsE2E extends E2ETestBase {

    private static final JsonMapper JSON = JsonMapper.builder().build();

    @Test
    void concurrentChangesOfOneUserCommitOneMatchingFactPerRevision() {
        runTest(fixture -> {
            GroupTestFixture.provision(fixture, ALICE, BOB);
            UUID group = ok(create(fixture, ALICE, "Trip")).id();
            CreatedInvitation link = invitation(fixture, group, null, null);
            ok(redeem(fixture, BOB, link));
            UUID bobMembership = workspace(fixture, BOB, group).callerMembershipId();
            holdDelivery(fixture);

            // The leave queues first, so the rejoin observes it once both have been serialized.
            try (ExecutorService callers = Executors.newFixedThreadPool(2);
                 Connection holder = lockGroup(fixture, group)) {
                Future<Result<MembershipChangeStatus, GroupFailure>> leave = callers.submit(() ->
                    change(fixture, BOB, group, bobMembership, new MembershipChange.Remove()));
                awaitLockWaiters(fixture, holder, 1, LOCK_WAIT_TIMEOUT);
                Future<Result<InvitationRedemption, GroupFailure>> rejoin = callers.submit(() ->
                    redeem(fixture, BOB, link));
                awaitLockWaiters(fixture, holder, 2, LOCK_WAIT_TIMEOUT);
                holder.commit();
                ok(await(leave));
                assertEquals(InvitationRedemption.Outcome.JOINED, ok(await(rejoin)).outcome());
            }

            assertEquals(4, membershipRevision(fixture, group));
            assertEquals(Set.of(ALICE, BOB), members(fixture));
            assertEquals(List.of(new FinancialActor(group, BOB, MembershipState.REMOVED, 3),
                new FinancialActor(group, BOB, MembershipState.ACTIVE, 4)), committedFacts(fixture));

            releaseDelivery(fixture);
            assertEquals(List.of(new FinancialActor(group, ALICE, MembershipState.ACTIVE, 1),
                new FinancialActor(group, BOB, MembershipState.ACTIVE, 4)), FinanceTestFixture.actors(fixture, group));
        }, ProductionEntityScanConfiguration.class, IdentityTestConfiguration.class, BoundedStatementsConfiguration.class);
    }

    @Test
    void concurrentChangesOfDifferentUsersCommitOneMatchingFactPerRevision() {
        runTest(fixture -> {
            UUID carol = UUID.randomUUID();
            GroupTestFixture.provision(fixture, ALICE, BOB, carol);
            UUID group = ok(create(fixture, ALICE, "Trip")).id();
            CreatedInvitation link = invitation(fixture, group, null, null);
            ok(redeem(fixture, BOB, link));
            UUID bobMembership = workspace(fixture, BOB, group).callerMembershipId();
            holdDelivery(fixture);

            try (ExecutorService callers = Executors.newFixedThreadPool(2);
                 Connection holder = lockGroup(fixture, group)) {
                Future<Result<MembershipChangeStatus, GroupFailure>> leave = callers.submit(() ->
                    change(fixture, BOB, group, bobMembership, new MembershipChange.Remove()));
                awaitLockWaiters(fixture, holder, 1, LOCK_WAIT_TIMEOUT);
                Future<Result<InvitationRedemption, GroupFailure>> join = callers.submit(() ->
                    redeem(fixture, carol, link));
                awaitLockWaiters(fixture, holder, 2, LOCK_WAIT_TIMEOUT);
                holder.commit();
                ok(await(leave));
                assertEquals(InvitationRedemption.Outcome.JOINED, ok(await(join)).outcome());
            }

            assertEquals(4, membershipRevision(fixture, group));
            assertEquals(Set.of(ALICE, carol), members(fixture));
            assertEquals(List.of(new FinancialActor(group, BOB, MembershipState.REMOVED, 3),
                new FinancialActor(group, carol, MembershipState.ACTIVE, 4)), committedFacts(fixture));

            releaseDelivery(fixture);
            assertEquals(Set.of(new FinancialActor(group, ALICE, MembershipState.ACTIVE, 1),
                    new FinancialActor(group, BOB, MembershipState.REMOVED, 3),
                    new FinancialActor(group, carol, MembershipState.ACTIVE, 4)),
                Set.copyOf(FinanceTestFixture.actors(fixture, group)));
        }, ProductionEntityScanConfiguration.class, IdentityTestConfiguration.class, BoundedStatementsConfiguration.class);
    }

    /** The first queued change fails at commit, so its revision is assigned to the next one. */
    @Test
    void aFailedCommitAmongConcurrentChangesLeavesNeitherARevisionNorAFact() {
        runTest(fixture -> {
            UUID carol = UUID.randomUUID();
            GroupTestFixture.provision(fixture, ALICE, BOB, carol);
            UUID group = ok(create(fixture, ALICE, "Trip")).id();
            CreatedInvitation link = invitation(fixture, group, null, null);
            ok(redeem(fixture, BOB, link));
            UUID bobMembership = workspace(fixture, BOB, group).callerMembershipId();
            holdDelivery(fixture);

            try (ExecutorService callers = Executors.newFixedThreadPool(2);
                 Connection holder = lockGroup(fixture, group)) {
                Future<Void> failing = callers.submit(() -> {
                    IllegalStateException injected = CommitFailures.failNextCommit(fixture);
                    assertSame(injected, assertThrows(IllegalStateException.class,
                        () -> redeem(fixture, carol, link)));
                    return null;
                });
                awaitLockWaiters(fixture, holder, 1, LOCK_WAIT_TIMEOUT);
                Future<Result<MembershipChangeStatus, GroupFailure>> leave = callers.submit(() ->
                    change(fixture, BOB, group, bobMembership, new MembershipChange.Remove()));
                awaitLockWaiters(fixture, holder, 2, LOCK_WAIT_TIMEOUT);
                holder.commit();
                await(failing);
                ok(await(leave));
            }

            assertEquals(3, membershipRevision(fixture, group));
            assertEquals(Set.of(ALICE), members(fixture));
            assertEquals(List.of(new FinancialActor(group, BOB, MembershipState.REMOVED, 3)), committedFacts(fixture));

            releaseDelivery(fixture);
            assertEquals(List.of(new FinancialActor(group, ALICE, MembershipState.ACTIVE, 1),
                new FinancialActor(group, BOB, MembershipState.REMOVED, 3)), FinanceTestFixture.actors(fixture, group));
        }, ProductionEntityScanConfiguration.class, IdentityTestConfiguration.class, BoundedStatementsConfiguration.class);
    }

    /** Completes the setup's deliveries, then makes every later one fail and keep its publication. */
    private static void holdDelivery(IntegrationTestContext fixture) throws SQLException {
        awaitDelivered(fixture);
        asMigrator(fixture, "REVOKE INSERT ON finance.groups FROM sharewise_app");
    }

    private static void releaseDelivery(IntegrationTestContext fixture) throws SQLException {
        awaitFailed(fixture);
        asMigrator(fixture, "GRANT INSERT ON finance.groups TO sharewise_app");
        fixture.context().getBean(FailedEventPublications.class).resubmit(ResubmissionOptions.defaults());
        awaitDelivered(fixture);
    }

    private static void awaitFailed(IntegrationTestContext fixture) {
        Eventually.await("held deliveries failed",
            () -> EventPublications.forListeners(fixture, LISTENERS).stream()
                .allMatch(publication -> "FAILED".equals(publication.status())));
    }

    /**
     * The outstanding membership publications as the actor states they carry, by revision. Fails
     * on any other publication and on a repeated event ID, so the list is one entry per fact.
     */
    private static List<FinancialActor> committedFacts(IntegrationTestContext fixture) throws SQLException {
        List<FinancialActor> facts = new ArrayList<>();
        List<UUID> eventIds = new ArrayList<>();
        for (StoredPublication publication : EventPublications.forListeners(fixture, LISTENERS)) {
            switch (publication.listenerId()) {
                case MEMBERSHIP_ADDED -> {
                    assertEquals(GroupMemberAddedV1.class.getName(), publication.eventType());
                    GroupMemberAddedV1 event = JSON.readValue(publication.serializedEvent(), GroupMemberAddedV1.class);
                    eventIds.add(event.eventId());
                    facts.add(new FinancialActor(event.groupId(), event.userId(), MembershipState.ACTIVE,
                        event.membershipRevision()));
                }
                case MEMBERSHIP_REMOVED -> {
                    assertEquals(GroupMemberRemovedV1.class.getName(), publication.eventType());
                    GroupMemberRemovedV1 event = JSON.readValue(publication.serializedEvent(), GroupMemberRemovedV1.class);
                    eventIds.add(event.eventId());
                    facts.add(new FinancialActor(event.groupId(), event.userId(), MembershipState.REMOVED,
                        event.membershipRevision()));
                }
                default -> throw new AssertionError("Unexpected listener " + publication.listenerId());
            }
        }
        assertEquals(eventIds.size(), Set.copyOf(eventIds).size(), "each fact has its own event ID");
        facts.sort(Comparator.comparingLong(FinancialActor::upstreamRevision));
        return facts;
    }

    /** The members of the test's only group. */
    private static Set<UUID> members(IntegrationTestContext fixture) throws SQLException {
        return Set.copyOf(query(fixture, "SELECT user_id FROM groups.group_members",
            row -> row.getObject(1, UUID.class)));
    }

    private static void asMigrator(IntegrationTestContext fixture, String sql) throws SQLException {
        try (Connection migrator = fixture.database().connectAsMigrator();
             Statement statement = migrator.createStatement()) {
            statement.execute(sql);
        }
    }
}

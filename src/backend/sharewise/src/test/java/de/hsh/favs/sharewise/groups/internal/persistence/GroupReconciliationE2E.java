package de.hsh.favs.sharewise.groups.internal.persistence;

import static de.hsh.favs.sharewise.groups.internal.persistence.GroupE2ESupport.ALICE;
import static de.hsh.favs.sharewise.groups.internal.persistence.GroupE2ESupport.BOB;
import static de.hsh.favs.sharewise.groups.internal.persistence.GroupE2ESupport.create;
import static de.hsh.favs.sharewise.groups.internal.persistence.GroupE2ESupport.dispatcher;
import static de.hsh.favs.sharewise.groups.internal.persistence.GroupE2ESupport.ok;
import static de.hsh.favs.sharewise.groups.internal.persistence.GroupE2ESupport.query;
import static de.hsh.favs.sharewise.testsupport.identity.IdentityTestFixture.withUser;
import static de.hsh.favs.sharewise.testsupport.postgres.PostgresLockWaits.await;
import static de.hsh.favs.sharewise.testsupport.postgres.PostgresLockWaits.awaitLockWaiters;
import static de.hsh.favs.sharewise.testsupport.postgres.PostgresLockWaits.holdLocks;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import de.hsh.favs.sharewise.groups.internal.application.GroupFailure;
import de.hsh.favs.sharewise.groups.internal.application.MissingCallerProjection;
import de.hsh.favs.sharewise.groups.internal.application.group.GroupDetails;
import de.hsh.favs.sharewise.groups.internal.application.invitation.CreateInvitationCommand;
import de.hsh.favs.sharewise.groups.internal.application.invitation.CreatedInvitation;
import de.hsh.favs.sharewise.groups.internal.application.invitation.GroupInvitationService;
import de.hsh.favs.sharewise.groups.internal.application.invitation.InvitationRedemption;
import de.hsh.favs.sharewise.groups.internal.application.projection.IamUserProjectionService;
import de.hsh.favs.sharewise.identity.IdentityPort;
import de.hsh.favs.sharewise.identity.IdentityVerificationFailure;
import de.hsh.favs.sharewise.identity.VerifiedIdentity;
import de.hsh.favs.sharewise.identity.events.UserRegisteredV1;
import de.hsh.favs.sharewise.shared.infra.transactions.TransactionOutcome;
import de.hsh.favs.sharewise.shared.infra.transactions.Transactions;
import de.hsh.favs.sharewise.shared.result.Result;
import de.hsh.favs.sharewise.testsupport.e2e.E2ETestBase;
import de.hsh.favs.sharewise.testsupport.execution.TestCallbacks;
import de.hsh.favs.sharewise.testsupport.identity.IdentityTestConfiguration;
import de.hsh.favs.sharewise.testsupport.integration.IntegrationTestContext;
import de.hsh.favs.sharewise.testsupport.postgres.BoundedStatementsConfiguration;
import de.hsh.favs.sharewise.testsupport.postgres.JooqStatementCapture;
import de.hsh.favs.sharewise.testsupport.postgres.JooqStatementCapture.Captured;
import de.hsh.favs.sharewise.testsupport.postgres.ProductionEntityScanConfiguration;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import java.util.function.Supplier;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.context.annotation.Scope;
import org.springframework.orm.jpa.JpaTransactionManager;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionExecution;
import org.springframework.transaction.TransactionExecutionListener;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/** Real transaction boundaries, statement visibility and competing identity projection writes. */
@Tag("e2e")
class GroupReconciliationE2E extends E2ETestBase {

    @Test
    void eventCommittedBetweenGroupAndMembershipInsertUsesTheLocalFastPath() {
        runBoundaryScenario(fixture -> {
            seedEligible(fixture, BOB);
            revokeSession(fixture, BOB);
            JooqStatementCapture capture = fixture.context().getBean(JooqStatementCapture.class);
            CompletedSegments segments = fixture.context().getBean(CompletedSegments.class);
            AtomicInteger completions = new AtomicInteger();
            try (ExecutorService pool = Executors.newSingleThreadExecutor(); Hold hold = new Hold(1)) {
                Future<Captured<Result<GroupDetails, GroupFailure>>> creation = pool.submit(() ->
                    segments.observe(() -> capture.run(() -> create(fixture, BOB, "Trip"), sql -> {
                        if (isInsertInto(sql, "group_members")) {
                            hold.pause();
                        }
                    }), result -> completions.incrementAndGet()));
                hold.awaitArrival("conditional membership insert");
                assertEquals(0, completions.get(), "initial business segment must still be active");
                assertEquals(0, gate(fixture).calls());
                assertEquals(List.of(0L), count(fixture, "groups.users"));
                assertEquals(List.of(0L), count(fixture, "groups.groups"), "group insert is not committed yet");
                project(fixture, BOB);
                assertEquals(List.of(BOB), query(fixture, "SELECT id FROM groups.users", row -> row.getObject(1, UUID.class)));
                hold.release();
                Captured<Result<GroupDetails, GroupFailure>> result = await(creation);
                ok(result.value());
                assertInitialCreationStatements(result.sql());
                assertEquals(2, result.sql().size(), result::toString);
            }
            assertEquals(1, completions.get(), "one completed business segment, no provisioning or replay");
            assertEquals(0, gate(fixture).calls(), "the revoked session must not be checked on the local fast path");
            assertCreationState(fixture, 1);
        });
    }

    @Test
    void eventCommittedAfterConfirmedMissCannotBypassAuthority() {
        runBoundaryScenario(fixture -> {
            seedEligible(fixture, BOB);
            revokeSession(fixture, BOB);
            JooqStatementCapture capture = fixture.context().getBean(JooqStatementCapture.class);
            CompletedSegments segments = fixture.context().getBean(CompletedSegments.class);
            AtomicInteger completions = new AtomicInteger();
            try (ExecutorService pool = Executors.newSingleThreadExecutor(); Hold hold = new Hold(1)) {
                Future<Captured<Result<GroupDetails, GroupFailure>>> creation = pool.submit(() ->
                    segments.observe(() -> capture.run(() -> create(fixture, BOB, "Trip")), result -> {
                        if (completions.incrementAndGet() == 1) {
                            assertEquals(Result.err(new MissingCallerProjection(BOB)), result);
                            assertFalse(TransactionSynchronizationManager.isActualTransactionActive());
                            assertFalse(TransactionSynchronizationManager.isSynchronizationActive());
                            hold.pause();
                        }
                    }));
                hold.awaitArrival("completed initial rollback");
                assertEquals(0, gate(fixture).calls(), "authority has not yet been invoked");
                assertEquals(List.of(0L), count(fixture, "groups.users"));
                assertEquals(List.of(0L), count(fixture, "groups.groups"));
                assertEquals(List.of(0L), count(fixture, "groups.group_members"));
                project(fixture, BOB);
                assertEquals(List.of(BOB), query(fixture, "SELECT id FROM groups.users", row -> row.getObject(1, UUID.class)));
                hold.release();
                Captured<Result<GroupDetails, GroupFailure>> result = await(creation);
                assertEquals(Result.err(new GroupFailure.IdentityIneligible()), result.value());
                assertInitialCreationStatements(result.sql());
                assertEquals(3, result.sql().size(), result::toString);
                assertTrue(result.sql().get(2).startsWith("select"), result::toString);
                assertTrue(result.sql().get(2).contains("\"identity\".\"sessions\""), result::toString);
            }
            assertEquals(1, gate(fixture).calls(), "a definite miss requires real IAM verification");
            assertEquals(2, completions.get(), "only initial rollback and authority, no provisioning or replay");
            assertCreationState(fixture, 0);
        });
    }

    private static boolean isInsertInto(String sql, String table) {
        return sql.startsWith("insert into \"groups\".\"" + table + "\"");
    }

    private static void assertInitialCreationStatements(List<String> sql) {
        assertTrue(sql.size() >= 2, sql::toString);
        assertTrue(isInsertInto(sql.get(0), "groups"), sql::toString);
        assertTrue(isInsertInto(sql.get(1), "group_members") && sql.get(1).contains("select"), sql::toString);
    }

    @Test
    void eventBetweenMissAndProvisionDoesNotAvoidRealAuthorityOrDuplicateTheProjection() {
        runScenario(fixture -> {
            seedEligible(fixture, BOB);
            AuthorityGate gate = gate(fixture);
            try (ExecutorService pool = Executors.newSingleThreadExecutor(); Hold hold = gate.hold(1)) {
                Future<Result<GroupDetails, GroupFailure>> creation = pool.submit(() -> create(fixture, BOB, "Trip"));
                hold.awaitDecisions();
                // The first Group transaction has already rolled back, before the event inserts.
                assertEquals(List.of(0L), count(fixture, "groups.groups"));
                project(fixture, BOB);
                hold.release();
                ok(await(creation));
            }
            assertEquals(1, gate.calls());
            assertCreationState(fixture, 1);
        });
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void eventCannotOverrideAuthorityRejection(boolean unavailable) {
        runScenario(fixture -> {
            seedEligible(fixture, BOB);
            AuthorityGate gate = gate(fixture);
            if (unavailable) {
                gate.forceUnavailable();
            } else {
                // A registration fact is legitimate even if the caller's session was later revoked.
                revokeSession(fixture, BOB);
            }
            try (ExecutorService pool = Executors.newSingleThreadExecutor(); Hold hold = gate.hold(1)) {
                Future<Result<GroupDetails, GroupFailure>> creation = pool.submit(() -> create(fixture, BOB, "Trip"));
                hold.awaitDecisions();
                project(fixture, BOB);
                hold.release();
                GroupFailure expected = unavailable ? new GroupFailure.IdentityUnavailable()
                    : new GroupFailure.IdentityIneligible();
                assertEquals(Result.err(expected), await(creation));
            }
            assertEquals(1, gate.calls());
            assertCreationState(fixture, 0);
        });
    }

    @Test
    void concurrentFirstUseWritesBothSucceedWithOneProjection() {
        runScenario(fixture -> {
            seedEligible(fixture, BOB);
            AuthorityGate gate = gate(fixture);
            try (ExecutorService pool = Executors.newFixedThreadPool(2); Hold hold = gate.hold(2)) {
                Future<Result<GroupDetails, GroupFailure>> first = pool.submit(() -> create(fixture, BOB, "First"));
                Future<Result<GroupDetails, GroupFailure>> second = pool.submit(() -> create(fixture, BOB, "Second"));
                hold.awaitDecisions();
                assertEquals(List.of(0L), count(fixture, "groups.groups"));
                hold.release();
                GroupDetails a = ok(await(first));
                GroupDetails b = ok(await(second));
                assertFalse(a.id().equals(b.id()));
            }
            assertEquals(2, gate.calls());
            assertCreationState(fixture, 2);
        });
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void provisioningSurvivesCompetingUncommittedInsertion(boolean commit) {
        runScenario(fixture -> {
            seedEligible(fixture, BOB);
            try (ExecutorService pool = Executors.newSingleThreadExecutor();
                 Connection holder = holdLocks(fixture, "INSERT INTO groups.users(id) VALUES (?)", BOB)) {
                Future<Result<GroupDetails, GroupFailure>> creation = pool.submit(() -> create(fixture, BOB, "Trip"));
                awaitLockWaiters(fixture, holder, 1, Duration.ofSeconds(10));
                // The SELECT in conditional DML sees no committed projection; the cache-aside INSERT waits.
                assertEquals(1, gate(fixture).calls());
                assertFalse(creation.isDone());
                assertEquals(List.of(0L), count(fixture, "groups.groups"));
                if (commit) {
                    holder.commit();
                } else {
                    holder.rollback();
                }
                ok(await(creation));
            }
            assertCreationState(fixture, 1);
        });
    }

    enum InvitationChange { REVOKED, EXPIRED, EXHAUSTED, ALREADY_MEMBER }

    @ParameterizedTest
    @EnumSource(InvitationChange.class)
    void retryReevaluatesTheInvitationAndRetainsCommittedProjection(InvitationChange change) {
        runScenario(fixture -> {
            GroupTestFixture.provision(fixture, ALICE);
            seedEligible(fixture, BOB);
            UUID group = ok(create(fixture, ALICE, "Trip")).id();
            CreatedInvitation link = ok(withUser(ALICE, () -> dispatcher(fixture).dispatch(GroupInvitationService.class,
                service -> service.create(new CreateInvitationCommand(group, null,
                    change == InvitationChange.ALREADY_MEMBER ? null : 1)))));
            AuthorityGate gate = gate(fixture);
            try (ExecutorService pool = Executors.newSingleThreadExecutor(); Hold hold = gate.hold(1)) {
                Future<Result<InvitationRedemption, GroupFailure>> redemption = pool.submit(() -> redeem(fixture, BOB, link));
                hold.awaitDecisions();
                assertEquals(List.of(1L), count(fixture, "groups.group_members"));
                switch (change) {
                    case REVOKED -> ok(withUser(ALICE, () -> dispatcher(fixture).dispatch(GroupInvitationService.class,
                        service -> service.revoke(group, link.invitation().id()))));
                    case EXPIRED -> expire(fixture, link.invitation().id());
                    case EXHAUSTED -> {
                        UUID carol = UUID.randomUUID();
                        GroupTestFixture.provision(fixture, carol);
                        assertEquals(InvitationRedemption.Outcome.JOINED, ok(redeem(fixture, carol, link)).outcome());
                    }
                    case ALREADY_MEMBER -> {
                        project(fixture, BOB);
                        assertEquals(InvitationRedemption.Outcome.JOINED, ok(redeem(fixture, BOB, link)).outcome());
                    }
                }
                hold.release();
                if (change == InvitationChange.ALREADY_MEMBER) {
                    assertEquals(InvitationRedemption.Outcome.ALREADY_MEMBER, ok(await(redemption)).outcome());
                } else {
                    assertEquals(Result.err(new GroupFailure.InvitationUnavailable()), await(redemption));
                }
            }
            assertEquals(1, gate.calls());
            assertTrue(query(fixture, "SELECT id FROM groups.users", row -> row.getObject(1, UUID.class)).contains(BOB));
            List<UUID> members = query(fixture, "SELECT user_id FROM groups.group_members WHERE role = 'member'",
                row -> row.getObject(1, UUID.class));
            assertEquals(change == InvitationChange.ALREADY_MEMBER, members.contains(BOB));
            assertEquals(change == InvitationChange.ALREADY_MEMBER || change == InvitationChange.EXHAUSTED ? 1 : 0,
                members.size());
            // Revocation deletes its row, while an independent join consumes the only successful use.
            assertEquals(List.of(switch (change) { case EXHAUSTED, ALREADY_MEMBER -> 1L; default -> 0L; }),
                query(fixture, "SELECT coalesce(sum(use_count), 0) FROM groups.invitations", row -> row.getLong(1)));
        });
    }

    @Test
    void canceledRealIamQueryReturnsUnavailableAndNeverProvisions() {
        runScenario(fixture -> {
            seedEligible(fixture, BOB);
            try (ExecutorService pool = Executors.newSingleThreadExecutor();
                 Connection blocker = fixture.connectAsApplication(); Statement lock = blocker.createStatement()) {
                blocker.setAutoCommit(false);
                lock.execute("LOCK TABLE identity.sessions IN ACCESS EXCLUSIVE MODE");
                Future<Result<GroupDetails, GroupFailure>> creation = pool.submit(() -> create(fixture, BOB, "Trip"));
                awaitLockWaiters(fixture, blocker, 1, Duration.ofSeconds(10));
                // Cancel exactly the blocked query in this disposable database, not the transaction holder.
                try (Connection observer = fixture.connectAsApplication(); PreparedStatement cancel = observer.prepareStatement("""
                        SELECT pg_cancel_backend(pid) FROM pg_stat_activity
                        WHERE datname = current_database() AND wait_event_type = 'Lock'
                            AND query LIKE '%sessions%' AND query LIKE '%idle_expires_at%'
                        """)) {
                    try (ResultSet rows = cancel.executeQuery()) {
                        assertTrue(rows.next());
                        assertTrue(rows.getBoolean(1));
                        assertFalse(rows.next());
                    }
                }
                assertEquals(Result.err(new GroupFailure.IdentityUnavailable()), await(creation));
                blocker.rollback();
            }
            assertEquals(1, gate(fixture).calls());
            assertEquals(List.of(0L), count(fixture, "groups.groups"));
            assertEquals(List.of(0L), count(fixture, "groups.users"));
            assertEquals(List.of(0L), count(fixture, "groups.group_members"));
            ok(create(fixture, BOB, "Later"));
            assertEquals(2, gate(fixture).calls());
            assertCreationState(fixture, 1);
        });
    }

    @Test
    void actualProvisioningFailureDoesNotReplayTheRolledBackWrite() {
        runScenario(fixture -> {
            seedEligible(fixture, BOB);
            try (Connection connection = fixture.database().connectAsMigrator();
                 Statement statement = connection.createStatement()) {
                statement.execute("REVOKE INSERT ON groups.users FROM sharewise_app");
            }
            assertThrows(RuntimeException.class, () -> create(fixture, BOB, "Trip"));
            assertEquals(1, gate(fixture).calls());
            assertEquals(List.of(0L), count(fixture, "groups.groups"));
            assertEquals(List.of(0L), count(fixture, "groups.users"));
        });
    }

    @ParameterizedTest
    @ValueSource(ints = {1, 2})
    void lostCommitAcknowledgementDoesNotReplayAnyWrite(int commitNumber) {
        runScenario(fixture -> {
            seedEligible(fixture, BOB);
            // A and B roll back. The first commit is projection C, the second is business D.
            IllegalStateException lost = new IllegalStateException("Simulated lost commit acknowledgement");
            Thread caller = Thread.currentThread();
            AtomicInteger commits = new AtomicInteger();
            addCompletionListener(fixture, new TransactionExecutionListener() {
                @Override public void afterCommit(TransactionExecution transaction, Throwable failure) {
                    if (Thread.currentThread() == caller && transaction.isNewTransaction()
                            && failure == null && commits.incrementAndGet() == commitNumber) {
                        throw lost;
                    }
                }
            });
            assertSame(lost, assertThrows(IllegalStateException.class, () -> create(fixture, BOB, "Trip")));
            assertEquals(commitNumber, commits.get());
            assertEquals(1, gate(fixture).calls());
            assertCreationState(fixture, commitNumber == 1 ? 0 : 1);
        });
    }

    @Test
    void failedRollbackAcknowledgementPreventsAuthorityAndReplay() {
        runScenario(fixture -> {
            seedEligible(fixture, BOB);
            IllegalStateException lost = new IllegalStateException("Simulated lost rollback acknowledgement");
            Thread caller = Thread.currentThread();
            AtomicInteger rollbacks = new AtomicInteger();
            addCompletionListener(fixture, new TransactionExecutionListener() {
                @Override public void afterRollback(TransactionExecution transaction, Throwable failure) {
                    if (Thread.currentThread() == caller && transaction.isNewTransaction()
                            && failure == null && rollbacks.incrementAndGet() == 1) {
                        throw lost;
                    }
                }
            });
            assertSame(lost, assertThrows(IllegalStateException.class, () -> create(fixture, BOB, "Trip")));
            assertEquals(1, rollbacks.get());
            assertEquals(0, gate(fixture).calls());
            assertEquals(List.of(0L), count(fixture, "groups.groups"));
            assertEquals(List.of(0L), count(fixture, "groups.users"));
        });
    }

    private static void addCompletionListener(IntegrationTestContext fixture, TransactionExecutionListener listener) {
        // Observe the real manager, not a substitute. Scope fault injection to the calling thread.
        JpaTransactionManager manager = (JpaTransactionManager) fixture.context().getBean(PlatformTransactionManager.class);
        List<TransactionExecutionListener> listeners = new ArrayList<>(manager.getTransactionExecutionListeners());
        listeners.add(listener);
        manager.setTransactionExecutionListeners(listeners);
    }

    private void runScenario(TestCallbacks.Action<IntegrationTestContext> scenario) {
        runTest(scenario, ProductionEntityScanConfiguration.class, IdentityTestConfiguration.class,
            BoundedStatementsConfiguration.class, AuthorityConfiguration.class);
    }

    private void runBoundaryScenario(TestCallbacks.Action<IntegrationTestContext> scenario) {
        runTest(scenario, ProductionEntityScanConfiguration.class, IdentityTestConfiguration.class,
            BoundedStatementsConfiguration.class, AuthorityConfiguration.class,
            JooqStatementCapture.CaptureConfiguration.class, SegmentObservationConfiguration.class);
    }

    private static void revokeSession(IntegrationTestContext fixture, UUID caller) throws SQLException {
        try (Connection connection = fixture.connectAsApplication(); PreparedStatement revoke =
                connection.prepareStatement("UPDATE identity.sessions SET revoked_at = now() WHERE id = ?")) {
            revoke.setObject(1, caller);
            assertEquals(1, revoke.executeUpdate());
        }
    }

    private static void seedEligible(IntegrationTestContext fixture, UUID caller) throws SQLException {
        IntegrationTestContext.seedCommitted(fixture.database(), connection -> {
            try (PreparedStatement user = connection.prepareStatement("""
                    INSERT INTO identity.users(id,email,normalized_email,password_hash) VALUES (?,?,?,'fixture')
                    """); PreparedStatement profile = connection.prepareStatement("""
                    INSERT INTO identity.user_profiles(user_id, display_name) VALUES (?, 'Test user')
                    """); PreparedStatement session = connection.prepareStatement("""
                    INSERT INTO identity.sessions(id,user_id,created_at,idle_expires_at,absolute_expires_at)
                    VALUES (?, ?, now() - interval '1 minute', now() + interval '1 hour', now() + interval '2 hours')
                    """)) {
                user.setObject(1, caller);
                user.setString(2, caller + "@example.test");
                user.setString(3, caller + "@example.test");
                assertEquals(1, user.executeUpdate());
                profile.setObject(1, caller);
                assertEquals(1, profile.executeUpdate());
                // IdentityTestConfiguration binds the same UUID as user and session.
                session.setObject(1, caller);
                session.setObject(2, caller);
                assertEquals(1, session.executeUpdate());
            }
        });
    }

    private static void project(IntegrationTestContext fixture, UUID user) {
        dispatcher(fixture).dispatch(IamUserProjectionService.class, service -> {
            service.project(new UserRegisteredV1(UUID.randomUUID(), user, Instant.now()));
            return null;
        });
    }

    private static Result<InvitationRedemption, GroupFailure> redeem(IntegrationTestContext fixture, UUID user,
            CreatedInvitation link) {
        return withUser(user, () -> dispatcher(fixture).dispatch(GroupInvitationService.class,
            service -> service.redeem(link.token().value())));
    }

    private static void expire(IntegrationTestContext fixture, UUID invitation) throws SQLException {
        try (Connection connection = fixture.database().connectAsMigrator();
             PreparedStatement statement = connection.prepareStatement("""
                 UPDATE groups.invitations SET created_at = clock_timestamp() - interval '2 minutes',
                     expires_at = clock_timestamp() - interval '1 minute' WHERE id = ?
                 """)) {
            statement.setObject(1, invitation);
            assertEquals(1, statement.executeUpdate());
        }
    }

    private static List<Long> count(IntegrationTestContext fixture, String table) throws SQLException {
        return query(fixture, "SELECT count(*) FROM " + table, row -> row.getLong(1));
    }

    private static void assertCreationState(IntegrationTestContext fixture, int groups) throws SQLException {
        assertEquals(List.of(BOB), query(fixture, "SELECT id FROM groups.users", row -> row.getObject(1, UUID.class)));
        assertEquals(List.of((long) groups), count(fixture, "groups.groups"));
        assertEquals(java.util.Collections.nCopies(groups, BOB + "|admin"), query(fixture,
            "SELECT user_id, role FROM groups.group_members", row -> row.getString(1) + "|" + row.getString(2)));
    }

    private static AuthorityGate gate(IntegrationTestContext fixture) {
        return fixture.context().getBean(AuthorityGate.class);
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class AuthorityConfiguration {
        @Bean AuthorityGate authorityGate() { return new AuthorityGate(); }

        @Bean @Primary @Scope("operation")
        IdentityPort gatedIdentityPort(@Qualifier("identityPort") IdentityPort delegate, AuthorityGate gate) {
            return () -> gate.verify(delegate);
        }
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class SegmentObservationConfiguration {
        @Bean CompletedSegments completedSegments() { return new CompletedSegments(); }

        @Bean @Primary @Scope("operation")
        Transactions observedTransactions(@Qualifier("springTransactions") Transactions delegate, CompletedSegments segments) {
            return new Transactions() {
                @Override public <T> T execute(Supplier<TransactionOutcome<T>> operation) {
                    T result = delegate.execute(operation);
                    segments.completed(result);
                    return result;
                }
                @Override public void markRollbackOnly() { delegate.markRollbackOnly(); }
                @Override public boolean isRollbackOnly() { return delegate.isRollbackOnly(); }
            };
        }
    }

    /** Observe only the selected dispatch, after the real coordinator returns and cleans up its segment. */
    static final class CompletedSegments {
        private final ScopedValue<Consumer<Object>> observer = ScopedValue.newInstance();

        <T> T observe(Supplier<T> operation, Consumer<Object> completed) {
            return ScopedValue.where(observer, completed).call(operation::get);
        }

        void completed(Object result) {
            if (observer.isBound()) {
                observer.get().accept(result);
            }
        }
    }

    /** Test-only boundary after a real IAM decision, before Group provisioning; no open transaction is held here. */
    static final class AuthorityGate {
        private final AtomicInteger calls = new AtomicInteger();
        private volatile Hold active;
        private boolean unavailable;

        int calls() { return calls.get(); }
        void forceUnavailable() { unavailable = true; }

        Hold hold(int expected) {
            Hold hold = new Hold(expected);
            active = hold;
            return hold;
        }

        Result<VerifiedIdentity, IdentityVerificationFailure> verify(IdentityPort delegate) {
            calls.incrementAndGet();
            Result<VerifiedIdentity, IdentityVerificationFailure> result = unavailable
                ? Result.err(IdentityVerificationFailure.UNAVAILABLE) : delegate.verifyCurrent();
            Hold hold = active;
            if (hold != null) {
                hold.pause();
            }
            return result;
        }
    }

    static final class Hold implements AutoCloseable {
        private final CountDownLatch arrived;
        private final CountDownLatch released = new CountDownLatch(1);

        Hold(int expected) { arrived = new CountDownLatch(expected); }
        void awaitDecisions() { awaitArrival("authority decisions"); }
        void awaitArrival(String description) { await(arrived, description); }
        void pause() {
            arrived.countDown();
            await(released, "barrier release");
        }
        void release() { released.countDown(); }
        @Override public void close() { release(); }

        private void await(CountDownLatch latch, String description) {
            try {
                assertTrue(latch.await(20, TimeUnit.SECONDS), "Timed out waiting for " + description);
            } catch (InterruptedException failure) {
                Thread.currentThread().interrupt();
                throw new AssertionError(description, failure);
            }
        }
    }
}

package de.hsh.favs.sharewise.identity.internal.auth;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import de.hsh.favs.sharewise.groups.internal.application.group.CreateGroupCommand;
import de.hsh.favs.sharewise.groups.internal.application.group.GroupCreationService;
import de.hsh.favs.sharewise.groups.internal.application.group.GroupDetails;
import de.hsh.favs.sharewise.groups.internal.application.invitation.CreateInvitationCommand;
import de.hsh.favs.sharewise.groups.internal.application.invitation.CreatedInvitation;
import de.hsh.favs.sharewise.groups.internal.application.invitation.GroupInvitationService;
import de.hsh.favs.sharewise.groups.internal.application.invitation.InvitationRedemption;
import de.hsh.favs.sharewise.groups.internal.application.projection.IamUserProjectionService;
import de.hsh.favs.sharewise.identity.events.UserRegisteredV1;
import de.hsh.favs.sharewise.identity.internal.auth.credential.PasswordPolicy;
import de.hsh.favs.sharewise.shared.infra.di.OperationDispatcher;
import de.hsh.favs.sharewise.shared.infra.security.VerifiedJwtCredentialCandidate;
import de.hsh.favs.sharewise.shared.result.Result;
import de.hsh.favs.sharewise.testsupport.e2e.E2ETestBase;
import de.hsh.favs.sharewise.testsupport.integration.IntegrationTestContext;
import de.hsh.favs.sharewise.testsupport.identity.TestAccessTokenConfiguration;
import de.hsh.favs.sharewise.testsupport.identity.TestAccessTokens;
import de.hsh.favs.sharewise.testsupport.postgres.ProductionEntityScanConfiguration;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import java.util.function.Function;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.modulith.events.FailedEventPublications;
import org.springframework.modulith.events.ResubmissionOptions;

/**
 * Real IAM registration and Group projection on PostgreSQL, including durable delivery,
 * recovery and cache-aside reconciliation. Independent SQL observations establish committed state.
 */
@Tag("e2e")
class IamUserProjectionE2E extends E2ETestBase {

    private static final String GROUP_LISTENER_ID = "groups.iam-user-projection.v1";
    private static final String BOOTSTRAP_MIGRATION =
        "db/migration/platform/V202611281010__platform_bootstrap_group_users_from_identity.sql";
    private static final Duration TIMEOUT = Duration.ofSeconds(20);
    private static final String PASSWORD = "long-enough-password";

    @Test
    void registrationIsProjectedIntoGroupUsersAndThePublicationCompleted() {
        runTest(fixture -> {
            UUID userId = register(fixture, "projected@example.org");

            await("groups.users projection", () -> projected(fixture, userId));
            await("publication completion", () -> groupPublications(fixture) == 0);
        }, ProductionEntityScanConfiguration.class, IamAuthenticationE2E.Fixtures.class);
    }

    @Test
    void duplicateDeliveryProvisionsExactlyOnce() {
        runTest(fixture -> {
            UUID userId = UUID.randomUUID();
            UserRegisteredV1 event = new UserRegisteredV1(UUID.randomUUID(), userId, Instant.now());

            project(fixture, event);
            project(fixture, event);

            assertEquals(1, count(fixture, "select count(*) from groups.users where id = ?", userId));
        }, ProductionEntityScanConfiguration.class, IamAuthenticationE2E.Fixtures.class);
    }

    @Test
    void concurrentFirstDeliveryWaitsForTheCompetingInsertAndSucceeds() {
        runTest(fixture -> {
            UUID userId = UUID.randomUUID();
            UserRegisteredV1 event = new UserRegisteredV1(UUID.randomUUID(), userId, Instant.now());
            ExecutorService pool = Executors.newSingleThreadExecutor();
            try (Connection competing = fixture.connectAsApplication()) {
                // A competing delivery has inserted the same new ID but not committed yet.
                competing.setAutoCommit(false);
                try (PreparedStatement insert = competing.prepareStatement(
                        "insert into groups.users (id) values (?) on conflict do nothing")) {
                    insert.setObject(1, userId);
                    assertEquals(1, insert.executeUpdate());
                }

                Future<?> delivery = pool.submit(() -> project(fixture, event));
                await("projection blocked on the uncommitted key", () -> waitingLocks(fixture) > 0);
                assertFalse(delivery.isDone(), "the second insert must wait for the first transaction");

                competing.commit();
                delivery.get(TIMEOUT.toSeconds(), TimeUnit.SECONDS);
            } catch (Exception failure) {
                throw new AssertionError("Concurrent first delivery failed", failure);
            } finally {
                pool.shutdownNow();
            }

            assertEquals(1, count(fixture, "select count(*) from groups.users where id = ?", userId));
        }, ProductionEntityScanConfiguration.class, IamAuthenticationE2E.Fixtures.class);
    }

    @Test
    void failedProjectionStaysRecoverableAndResubmissionCompletesIt() {
        runTest(fixture -> {
            // A real database failure in the consumer's own transaction, not a test double.
            asMigrator(fixture, "REVOKE INSERT ON groups.users FROM sharewise_app");
            UUID userId = register(fixture, "recoverable@example.org");

            await("failed publication", () -> failedGroupPublications(fixture) == 1);
            assertFalse(projected(fixture, userId), "the consumer write rolled back");
            assertEquals(1, count(fixture, "select count(*) from identity.users where id = ?", userId),
                "IAM registration is independent of Group processing");

            asMigrator(fixture, "GRANT INSERT ON groups.users TO sharewise_app");
            // Resubmission only selects publications older than "now" of the registry's Clock. The
            // auth Fixtures provide a fixed Clock that Spring Modulith also picks up, so publication
            // date and cutoff would be identical. Back-date the row to make it eligible.
            asMigrator(fixture, "UPDATE messaging.event_publication"
                + " SET publication_date = publication_date - INTERVAL '1 hour'"
                + " WHERE listener_id = '" + GROUP_LISTENER_ID + "'");
            fixture.context().getBean(FailedEventPublications.class).resubmit(ResubmissionOptions.defaults());

            await("projection after resubmission", () -> projected(fixture, userId));
            await("publication completion", () -> groupPublications(fixture) == 0);
        }, ProductionEntityScanConfiguration.class, IamAuthenticationE2E.Fixtures.class);
    }

    @Test
    void firstCreationAndJoinReconcileBeforeRealRegistrationPublicationsAreRedelivered() {
        runTest(fixture -> {
            // Hold delivery in the durable FAILED state without holding an open database transaction.
            // The fixture's fixed clock keeps automatic recovery's backoff from elapsing.
            asMigrator(fixture, "REVOKE INSERT ON groups.users FROM sharewise_app");
            AuthenticationResult creator = registerAuthentication(fixture, "creator@example.org");
            AuthenticationResult joiner = registerAuthentication(fixture, "joiner@example.org");
            await("both failed registration publications", () -> failedGroupPublications(fixture) == 2);
            assertFalse(projected(fixture, creator.userId()));
            assertFalse(projected(fixture, joiner.userId()));
            asMigrator(fixture, "GRANT INSERT ON groups.users TO sharewise_app");

            GroupDetails group = ok(asCaller(fixture, creator, GroupCreationService.class,
                service -> service.create(new CreateGroupCommand("First group", null))));
            CreatedInvitation invitation = ok(asCaller(fixture, creator, GroupInvitationService.class,
                service -> service.create(new CreateInvitationCommand(group.id(), null, 1))));
            assertEquals(InvitationRedemption.Outcome.JOINED,
                ok(asCaller(fixture, joiner, GroupInvitationService.class,
                    service -> service.redeem(invitation.token().value()))).outcome());
            assertEquals(2, failedGroupPublications(fixture), "no registration delivery enabled these writes");
            assertEquals(1, count(fixture, "SELECT count(*) FROM groups.groups WHERE id = ?", group.id()));
            assertEquals(1, count(fixture,
                "SELECT count(*) FROM groups.group_members WHERE user_id = ? AND role = 'admin'", creator.userId()));
            assertEquals(1, count(fixture,
                "SELECT count(*) FROM groups.group_members WHERE user_id = ? AND role = 'member'", joiner.userId()));
            assertEquals(1, count(fixture,
                "SELECT use_count FROM groups.invitations WHERE id = ?", invitation.invitation().id()));
            assertTrue(projected(fixture, creator.userId()));
            assertTrue(projected(fixture, joiner.userId()));

            // Recover the same publications; the real listener's idempotent write must complete both.
            asMigrator(fixture, "UPDATE messaging.event_publication"
                + " SET publication_date = publication_date - INTERVAL '1 hour'"
                + " WHERE listener_id = '" + GROUP_LISTENER_ID + "'");
            fixture.context().getBean(FailedEventPublications.class).resubmit(ResubmissionOptions.defaults());
            await("both publications completed", () -> groupPublications(fixture) == 0);
            assertTrue(projected(fixture, creator.userId()));
            assertTrue(projected(fixture, joiner.userId()));

            AuthenticationResult alreadyProjected = registerAuthentication(fixture, "event-first@example.org");
            await("event-first projection", () -> projected(fixture, alreadyProjected.userId()));
            await("event-first completion", () -> groupPublications(fixture) == 0);
            // A revoked session would be ineligible if the known-user path called the authority.
            // Ingress still accepts the test-signed access credential under bounded JWT staleness.
            try (Connection connection = fixture.connectAsApplication();
                 PreparedStatement revoke = connection.prepareStatement(
                     "UPDATE identity.sessions SET revoked_at = ? WHERE id = ?")) {
                revoke.setObject(1, java.time.OffsetDateTime.ofInstant(TestAccessTokens.NOW, java.time.ZoneOffset.UTC));
                revoke.setObject(2, alreadyProjected.sessionId());
                assertEquals(1, revoke.executeUpdate());
            }
            GroupDetails later = ok(asCaller(fixture, alreadyProjected, GroupCreationService.class,
                service -> service.create(new CreateGroupCommand("Event first", null))));
            assertEquals(1, count(fixture, "SELECT count(*) FROM groups.groups WHERE id = ?", later.id()));
        }, ProductionEntityScanConfiguration.class, IamAuthenticationE2E.Fixtures.class,
            TestAccessTokenConfiguration.class, AuthorityClockConfiguration.class);
    }

    private static <S, T> T asCaller(IntegrationTestContext fixture, AuthenticationResult caller,
            Class<S> service, Function<S, T> action) {
        String token = TestAccessTokens.accessToken(caller.userId(), caller.sessionId().toString());
        return fixture.context().getBean(OperationDispatcher.class).dispatch(inputs ->
            inputs.add(VerifiedJwtCredentialCandidate.class, TestAccessTokens.primaryCodec().verifyPrimary(token)),
            service, action);
    }

    private static <T, E> T ok(Result<T, E> result) {
        return result.fold(value -> value, failure -> { throw new AssertionError(failure); });
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class AuthorityClockConfiguration {
        // Match the time at which the registration fixtures create real sessions.
        @Bean(defaultCandidate = false) @Primary @Qualifier("iamClock")
        Clock reconciliationClock() { return TestAccessTokens.CLOCK; }
    }

    @Test
    void bootstrapMigrationProjectsPreExistingAccountsIdempotently() {
        runTest(fixture -> {
            // An account committed before the listener existed: no publication can ever deliver it.
            UUID existing = UUID.randomUUID();
            try (Connection migrator = fixture.database().connectAsMigrator();
                 PreparedStatement insert = migrator.prepareStatement("""
                     insert into identity.users (id, email, normalized_email, password_hash)
                     values (?, 'legacy@example.org', 'legacy@example.org', 'not-a-real-hash')
                     """)) {
                insert.setObject(1, existing);
                assertEquals(1, insert.executeUpdate());
            } catch (SQLException failure) {
                throw new AssertionError("Unable to seed a pre-existing account", failure);
            }
            assertFalse(projected(fixture, existing));

            String bootstrap = classpathText(BOOTSTRAP_MIGRATION);
            asMigrator(fixture, bootstrap);
            asMigrator(fixture, bootstrap);

            assertEquals(1, count(fixture, "select count(*) from groups.users where id = ?", existing));
        }, ProductionEntityScanConfiguration.class, IamAuthenticationE2E.Fixtures.class);
    }

    private static UUID register(IntegrationTestContext fixture, String email) {
        return registerAuthentication(fixture, email).userId();
    }

    private static AuthenticationResult registerAuthentication(IntegrationTestContext fixture, String email) {
        Result<AuthenticationResult, RegistrationFailure> result = fixture.context()
            .getBean(OperationDispatcher.class)
            .dispatch(RegistrationService.class,
                service -> service.register(RegistrationCommand.from(email, PASSWORD, "Test user", PasswordPolicy.initial())));
        if (result instanceof Result.Ok<AuthenticationResult, RegistrationFailure> ok) {
            return ok.value();
        }
        throw new AssertionError("Expected successful registration but was " + result);
    }

    private static Void project(IntegrationTestContext fixture, UserRegisteredV1 event) {
        return fixture.context().getBean(OperationDispatcher.class).dispatch(IamUserProjectionService.class,
            projection -> {
                projection.project(event);
                return null;
            });
    }

    private static boolean projected(IntegrationTestContext fixture, UUID userId) {
        return count(fixture, "select count(*) from groups.users where id = ?", userId) == 1;
    }

    private static int groupPublications(IntegrationTestContext fixture) {
        return count(fixture, "select count(*) from messaging.event_publication where listener_id = ?",
            GROUP_LISTENER_ID);
    }

    private static int waitingLocks(IntegrationTestContext fixture) {
        try (Connection connection = fixture.connectAsApplication();
             Statement statement = connection.createStatement();
             ResultSet rows = statement.executeQuery("select count(*) from pg_locks where not granted")) {
            assertTrue(rows.next());
            return rows.getInt(1);
        } catch (SQLException failure) {
            throw new AssertionError("Unable to inspect pg_locks", failure);
        }
    }

    private static int failedGroupPublications(IntegrationTestContext fixture) {
        return count(fixture,
            "select count(*) from messaging.event_publication where listener_id = ? and status = 'FAILED'",
            GROUP_LISTENER_ID);
    }

    private static int count(IntegrationTestContext fixture, String sql, Object parameter) {
        try (Connection connection = fixture.connectAsApplication();
             PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.setObject(1, parameter);
            try (ResultSet rows = statement.executeQuery()) {
                assertTrue(rows.next());
                return rows.getInt(1);
            }
        } catch (SQLException failure) {
            throw new AssertionError("Unable to count rows", failure);
        }
    }

    private static void asMigrator(IntegrationTestContext fixture, String sql) {
        try (Connection migrator = fixture.database().connectAsMigrator();
             Statement statement = migrator.createStatement()) {
            statement.execute(sql);
        } catch (SQLException failure) {
            throw new AssertionError("Migrator statement failed: " + sql, failure);
        }
    }

    private static String classpathText(String resource) {
        try (InputStream input = IamUserProjectionE2E.class.getClassLoader().getResourceAsStream(resource)) {
            if (input == null) {
                throw new AssertionError("Missing classpath resource " + resource);
            }
            return new String(input.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException failure) {
            throw new AssertionError("Unable to read " + resource, failure);
        }
    }

    private static void await(String description, BooleanSupplier condition) {
        long deadline = System.nanoTime() + TIMEOUT.toNanos();
        while (System.nanoTime() < deadline) {
            if (condition.getAsBoolean()) {
                return;
            }
            try {
                Thread.sleep(50);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                throw new AssertionError("Interrupted while waiting for " + description, interrupted);
            }
        }
        fail("Timed out waiting for " + description);
    }
}

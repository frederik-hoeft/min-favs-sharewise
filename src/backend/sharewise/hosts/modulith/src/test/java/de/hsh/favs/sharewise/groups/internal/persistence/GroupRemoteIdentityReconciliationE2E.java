package de.hsh.favs.sharewise.groups.internal.persistence;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import de.hsh.favs.sharewise.ShareWiseApplication;
import de.hsh.favs.sharewise.groups.composition.GroupAuthorityConfiguration;
import de.hsh.favs.sharewise.groups.internal.application.GroupFailure;
import de.hsh.favs.sharewise.groups.internal.application.group.CreateGroupCommand;
import de.hsh.favs.sharewise.groups.internal.application.group.GroupCreationService;
import de.hsh.favs.sharewise.groups.internal.application.group.GroupDetails;
import de.hsh.favs.sharewise.groups.internal.application.projection.IamUserProjectionService;
import de.hsh.favs.sharewise.identity.composition.IamClientConfiguration;
import de.hsh.favs.sharewise.identity.composition.IamRemoteIdentityPortConfiguration;
import de.hsh.favs.sharewise.identity.events.UserRegisteredV1;
import de.hsh.favs.sharewise.identity.internal.IamCredentialVerifier;
import de.hsh.favs.sharewise.identity.internal.auth.AuthenticationResult;
import de.hsh.favs.sharewise.identity.internal.auth.RegistrationCommand;
import de.hsh.favs.sharewise.identity.internal.auth.RegistrationService;
import de.hsh.favs.sharewise.identity.internal.auth.credential.PasswordPolicy;
import de.hsh.favs.sharewise.identity.protocol.IamIdentityVerificationProtocol;
import de.hsh.favs.sharewise.shared.composition.SharedInfrastructureConfiguration;
import de.hsh.favs.sharewise.shared.infra.di.OperationDispatcher;
import de.hsh.favs.sharewise.shared.infra.http.DirectUserCredentialSource;
import de.hsh.favs.sharewise.shared.infra.http.InterServiceClient;
import de.hsh.favs.sharewise.shared.infra.http.InterServiceClientName;
import de.hsh.favs.sharewise.shared.infra.http.InterServiceHttpClient;
import de.hsh.favs.sharewise.shared.infra.security.OpaqueCredential;
import de.hsh.favs.sharewise.shared.infra.security.VerifiedJwtCredentialCandidate;
import de.hsh.favs.sharewise.shared.result.Result;
import de.hsh.favs.sharewise.testsupport.integration.IntegrationTestContext;
import de.hsh.favs.sharewise.testsupport.postgres.PostgresTestDatabase;
import de.hsh.favs.sharewise.testsupport.postgres.ProductionEntityScanConfiguration;
import de.hsh.favs.sharewise.testsupport.remote.RemoteAdmissionProbe;
import de.hsh.favs.sharewise.testsupport.remote.RemoteAuthorityMaterial;
import de.hsh.favs.sharewise.testsupport.remote.RemoteDestinationBinding;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;

/** C4: Groups local-miss reconciliation through the production remote IAM adapter and HTTPS. */
@Tag("e2e")
@Execution(ExecutionMode.SAME_THREAD)
class GroupRemoteIdentityReconciliationE2E {
    private static final String PASSWORD = "original-password-long";

    @TempDir Path directory;
    private final RemoteDestinationBinding iamDestination = new RemoteDestinationBinding(
            RemoteAuthorityMaterial.GROUPS, IamIdentityVerificationProtocol.DESTINATION,
            IamIdentityVerificationProtocol.AUDIENCE);

    @Test
    void missingProjectionReconcilesOnceOverHttpsAndDoesNotReplayOnAPresentUser() throws Exception {
        RemoteAuthorityMaterial material = RemoteAuthorityMaterial.iamProvider(directory);
        try (IntegrationTestContext iam = iamProvider(material);
             IntegrationTestContext groups = groupsConsumer(material, iam)) {
            AuthenticationResult caller = register(iam, "remote-iam@example.test");
            iamDestination.resetDispatches();
            GroupDetails created = ok(create(groups, caller, "Remote Trip"));
            assertEquals(1, iamDestination.dispatches());
            assertEquals(List.of(caller.userId()), users(groups));
            assertEquals(1, count(groups, "groups.groups"));
            assertEquals(created.name(), "Remote Trip");

            iamDestination.resetDispatches();
            ok(create(groups, caller, "Second Trip"));
            assertEquals(0, iamDestination.dispatches(), "a present projection must not call IAM");
            assertEquals(2, count(groups, "groups.groups"));
        }
    }

    @Test
    void ineligibleAuthorityDoesNotProvisionOrWrite() throws Exception {
        RemoteAuthorityMaterial material = RemoteAuthorityMaterial.iamProvider(directory);
        try (IntegrationTestContext iam = iamProvider(material);
             IntegrationTestContext groups = groupsConsumer(material, iam)) {
            AuthenticationResult caller = register(iam, "revoked-remote@example.test");
            revoke(iam, caller.sessionId());
            Result<GroupDetails, GroupFailure> result = create(groups, caller, "Denied Trip");
            assertEquals(Result.err(new GroupFailure.IdentityIneligible()), result);
            assertEquals(List.of(), users(groups));
            assertEquals(0, count(groups, "groups.groups"));
        }
    }

    @Test
    void unavailableAuthorityDoesNotProvisionOrWrite() throws Exception {
        RemoteAuthorityMaterial material = RemoteAuthorityMaterial.iamProvider(directory);
        try (IntegrationTestContext iam = iamProvider(material);
             IntegrationTestContext groups = groupsConsumer(material, iam)) {
            AuthenticationResult caller = register(iam, "offline-remote@example.test");
            iam.close();
            Result<GroupDetails, GroupFailure> result = create(groups, caller, "Unavailable Trip");
            assertEquals(Result.err(new GroupFailure.IdentityUnavailable()), result);
            assertEquals(List.of(), users(groups));
            assertEquals(0, count(groups, "groups.groups"));
        }
    }

    @Test
    void mismatchedIamIdentityDoesNotProvisionOrWrite() throws Exception {
        RemoteAuthorityMaterial material = RemoteAuthorityMaterial.iamProvider(directory);
        RemoteAdmissionProbe.JsonFieldRewriteFilter rewrite = RemoteAdmissionProbe.rewriteSuccessField(
                IamIdentityVerificationProtocol.PATH, "userId", UUID.randomUUID().toString());
        try (IntegrationTestContext iam = iamProvider(material, Map.of("mismatchRewriteFilter", rewrite));
             IntegrationTestContext groups = groupsConsumer(material, iam)) {
            AuthenticationResult caller = register(iam, "mismatch-remote@example.test");
            iamDestination.resetDispatches();
            Result<GroupDetails, GroupFailure> result = create(groups, caller, "Mismatched Trip");
            assertEquals(1, rewrite.rewritten());
            assertEquals(Result.err(new GroupFailure.IdentityUnavailable()), result);
            assertEquals(1, iamDestination.dispatches());
            assertEquals(List.of(), users(groups));
            assertEquals(0, count(groups, "groups.groups"));
        }
    }

    @Test
    void projectedCallerDoesNotCallIam() throws Exception {
        RemoteAuthorityMaterial material = RemoteAuthorityMaterial.iamProvider(directory);
        try (IntegrationTestContext iam = iamProvider(material);
             IntegrationTestContext groups = groupsConsumer(material, iam)) {
            AuthenticationResult caller = register(iam, "projected-remote@example.test");
            groups.context().getBean(OperationDispatcher.class).dispatch(IamUserProjectionService.class, service -> {
                service.project(new UserRegisteredV1(UUID.randomUUID(), caller.userId(), Instant.now()));
                return null;
            });
            iamDestination.resetDispatches();
            ok(create(groups, caller, "Local Fast Path"));
            assertEquals(0, iamDestination.dispatches());
            assertEquals(List.of(caller.userId()), users(groups));
        }
    }

    private IntegrationTestContext iamProvider(RemoteAuthorityMaterial material) {
        return iamProvider(material, Map.of());
    }

    private IntegrationTestContext iamProvider(RemoteAuthorityMaterial material, Map<String, Object> extraSingletons) {
        return IntegrationTestContext.startServlet(
                PostgresTestDatabase.ConnectionSettings.fromEnvironment(), database -> { },
                material.iamServletSettings(), extraSingletons,
                ShareWiseApplication.class, ProductionEntityScanConfiguration.class);
    }

    private IntegrationTestContext groupsConsumer(RemoteAuthorityMaterial material, IntegrationTestContext iam) {
        iamDestination.bind(iam, material.https().transportAnchor(), material.groupsLeaf(), material.iam().ca());
        Map<String, Object> settings = Map.of(
                "sharewise.iam.auth.enabled", "true",
                "sharewise.iam.auth.issuer", RemoteAuthorityMaterial.IAM_ISSUER,
                "sharewise.iam.auth.audience", "sw-api-v1",
                "sharewise.iam.auth.trust-anchor-file", material.credentialAnchor().toString());
        return IntegrationTestContext.start(
                PostgresTestDatabase.ConnectionSettings.fromEnvironment(), database -> { }, settings,
                Map.of("iamDestination", iamDestination),
                GroupsRemoteIamHost.class, ProductionEntityScanConfiguration.class, GroupsRemoteIamWiring.class);
    }

    private static AuthenticationResult register(IntegrationTestContext iam, String email) {
        return iam.context().getBean(OperationDispatcher.class).dispatch(RegistrationService.class,
                service -> service.register(RegistrationCommand.from(email, PASSWORD, "Test user",
                    PasswordPolicy.initial())))
            .fold(value -> value, failure -> { throw new AssertionError(failure); });
    }

    private static Result<GroupDetails, GroupFailure> create(
            IntegrationTestContext groups, AuthenticationResult caller, String name) {
        IamCredentialVerifier verifier = groups.context().getBean(IamCredentialVerifier.class);
        VerifiedJwtCredentialCandidate admitted = verifier.verify(caller.accessToken().value())
                .withMaterial(new OpaqueCredential(caller.accessToken().value()));
        return groups.context().getBean(OperationDispatcher.class).dispatch(
                inputs -> inputs.add(VerifiedJwtCredentialCandidate.class, admitted),
                GroupCreationService.class, service -> service.create(new CreateGroupCommand(name, null)));
    }

    private static void revoke(IntegrationTestContext iam, UUID session) throws Exception {
        try (Connection connection = iam.connectAsApplication();
             PreparedStatement statement = connection.prepareStatement(
                     "UPDATE identity.sessions SET revoked_at = now() WHERE id = ?")) {
            statement.setObject(1, session);
            assertEquals(1, statement.executeUpdate());
        }
    }

    private static List<UUID> users(IntegrationTestContext groups) throws Exception {
        try (Connection connection = groups.connectAsApplication();
             PreparedStatement statement = connection.prepareStatement("SELECT id FROM groups.users");
             ResultSet rows = statement.executeQuery()) {
            java.util.ArrayList<UUID> ids = new java.util.ArrayList<>();
            while (rows.next()) {
                ids.add(rows.getObject(1, UUID.class));
            }
            return ids;
        }
    }

    private static int count(IntegrationTestContext groups, String table) throws Exception {
        try (Connection connection = groups.connectAsApplication();
             PreparedStatement statement = connection.prepareStatement("SELECT count(*) FROM " + table);
             ResultSet rows = statement.executeQuery()) {
            assertTrue(rows.next());
            return rows.getInt(1);
        }
    }

    private static GroupDetails ok(Result<GroupDetails, GroupFailure> result) {
        return result.fold(value -> value, failure -> { throw new AssertionError(failure); });
    }

    @TestConfiguration(proxyBeanMethods = false)
    @EnableAutoConfiguration
    @Import({SharedInfrastructureConfiguration.class, IamClientConfiguration.class,
        IamRemoteIdentityPortConfiguration.class, GroupAuthorityConfiguration.class})
    static class GroupsRemoteIamHost {
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class GroupsRemoteIamWiring {
        @Bean(destroyMethod = "close")
        @InterServiceClient(InterServiceClientName.AUTHORITY)
        InterServiceHttpClient interServiceHttpClient(RemoteDestinationBinding iamDestination,
                ObjectProvider<DirectUserCredentialSource> userCredentials) {
            return iamDestination.openClient(userCredentials);
        }
    }
}

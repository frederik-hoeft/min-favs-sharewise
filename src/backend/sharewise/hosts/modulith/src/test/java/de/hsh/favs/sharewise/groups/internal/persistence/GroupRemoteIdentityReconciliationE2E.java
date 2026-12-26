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
import de.hsh.favs.sharewise.shared.infra.http.DestinationCall;
import de.hsh.favs.sharewise.shared.infra.http.DestinationEndpoint;
import de.hsh.favs.sharewise.shared.infra.http.DestinationHttpClients;
import de.hsh.favs.sharewise.shared.infra.http.DestinationHttpFailure;
import de.hsh.favs.sharewise.shared.infra.http.DestinationId;
import de.hsh.favs.sharewise.shared.infra.http.DirectUserCredentialSource;
import de.hsh.favs.sharewise.shared.infra.http.InterServiceHttpClient;
import de.hsh.favs.sharewise.shared.infra.http.ResponseContract;
import de.hsh.favs.sharewise.shared.infra.security.JwtSignerName;
import de.hsh.favs.sharewise.shared.infra.security.JwtSignerPolicy;
import de.hsh.favs.sharewise.shared.infra.security.OpaqueCredential;
import de.hsh.favs.sharewise.shared.infra.security.ServiceIdentity;
import de.hsh.favs.sharewise.shared.infra.security.VerifiedJwtCredentialCandidate;
import de.hsh.favs.sharewise.shared.result.Result;
import de.hsh.favs.sharewise.testsupport.configuration.RestrictedCompositionFixture;
import de.hsh.favs.sharewise.testsupport.configuration.RestrictedCompositionFixture.TrustMaterial;
import de.hsh.favs.sharewise.testsupport.integration.IntegrationTestContext;
import de.hsh.favs.sharewise.testsupport.postgres.PostgresTestDatabase;
import de.hsh.favs.sharewise.testsupport.postgres.ProductionEntityScanConfiguration;
import de.hsh.favs.sharewise.testsupport.security.CredentialCertificates;
import java.io.OutputStream;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyStore;
import java.security.cert.Certificate;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.context.annotation.ComponentScan;
import org.springframework.context.annotation.Configuration;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.web.server.servlet.context.ServletWebServerApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;

/** C4: Groups local-miss reconciliation through the production remote IAM adapter and HTTPS. */
@Tag("e2e")
@Execution(ExecutionMode.SAME_THREAD)
class GroupRemoteIdentityReconciliationE2E {
    private static final String PASSWORD = "original-password-long";
    private static final ServiceIdentity GROUPS = new ServiceIdentity(
            IamIdentityVerificationProtocol.DELEGATED_PRINCIPAL, "groups-main");
    private static final AtomicReference<URI> IAM_BASE = new AtomicReference<>();
    private static final AtomicReference<Path> TRANSPORT_TRUST = new AtomicReference<>();
    private static final AtomicReference<CredentialCertificates.Issued> GROUPS_LEAF = new AtomicReference<>();
    private static final AtomicReference<CredentialCertificates.Authority> CREDENTIAL_CA = new AtomicReference<>();
    private static final AtomicInteger DISPATCHES = new AtomicInteger();

    @TempDir Path directory;

    @Test
    void missingProjectionReconcilesOnceOverHttpsAndDoesNotReplayOnAPresentUser() throws Exception {
        Material material = material();
        try (IntegrationTestContext iam = iamProvider(material);
             IntegrationTestContext groups = groupsConsumer(material, iam)) {
            AuthenticationResult caller = register(iam, "remote-iam@example.test");
            DISPATCHES.set(0);
            GroupDetails created = ok(create(groups, caller, "Remote Trip"));
            assertEquals(1, DISPATCHES.get());
            assertEquals(List.of(caller.userId()), users(groups));
            assertEquals(1, count(groups, "groups.groups"));
            assertEquals(created.name(), "Remote Trip");

            DISPATCHES.set(0);
            ok(create(groups, caller, "Second Trip"));
            assertEquals(0, DISPATCHES.get(), "a present projection must not call IAM");
            assertEquals(2, count(groups, "groups.groups"));
        }
    }

    @Test
    void ineligibleAuthorityDoesNotProvisionOrWrite() throws Exception {
        Material material = material();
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
        Material material = material();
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
    void projectedCallerDoesNotCallIam() throws Exception {
        Material material = material();
        try (IntegrationTestContext iam = iamProvider(material);
             IntegrationTestContext groups = groupsConsumer(material, iam)) {
            AuthenticationResult caller = register(iam, "projected-remote@example.test");
            groups.context().getBean(OperationDispatcher.class).dispatch(IamUserProjectionService.class, service -> {
                service.project(new UserRegisteredV1(UUID.randomUUID(), caller.userId(), Instant.now()));
                return null;
            });
            DISPATCHES.set(0);
            ok(create(groups, caller, "Local Fast Path"));
            assertEquals(0, DISPATCHES.get());
            assertEquals(List.of(caller.userId()), users(groups));
        }
    }

    private IntegrationTestContext iamProvider(Material material) throws Exception {
        Map<String, Object> settings = new HashMap<>(RestrictedCompositionFixture.propertyMap(material.iam()));
        settings.put("server.ssl.enabled", "true");
        settings.put("server.ssl.key-store", material.keystore().toUri().toString());
        settings.put("server.ssl.key-store-password", "test");
        settings.put("server.ssl.key-store-type", "PKCS12");
        settings.put("server.ssl.key-alias", "server");
        settings.put("sharewise.service.inbound.enabled", "true");
        settings.put("sharewise.service.inbound.audience", IamIdentityVerificationProtocol.AUDIENCE);
        settings.put("sharewise.service.inbound.principals", IamIdentityVerificationProtocol.DELEGATED_PRINCIPAL);
        settings.put("sharewise.service.inbound.trust-anchor-file", material.credentialAnchor().toString());
        return IntegrationTestContext.startServlet(
                PostgresTestDatabase.ConnectionSettings.fromEnvironment(), database -> { }, settings,
                ShareWiseApplication.class, ProductionEntityScanConfiguration.class);
    }

    private IntegrationTestContext groupsConsumer(Material material, IntegrationTestContext iam) {
        int port = ((ServletWebServerApplicationContext) iam.context()).getWebServer().getPort();
        IAM_BASE.set(URI.create("https://localhost:" + port));
        TRANSPORT_TRUST.set(material.transportAnchor());
        GROUPS_LEAF.set(material.groupsLeaf());
        CREDENTIAL_CA.set(material.iam().ca());
        DISPATCHES.set(0);
        Map<String, Object> settings = new HashMap<>();
        settings.put("sharewise.iam.auth.enabled", "true");
        settings.put("sharewise.iam.auth.issuer", "https://iam.sharewise.test");
        settings.put("sharewise.iam.auth.audience", "sw-api-v1");
        settings.put("sharewise.iam.auth.trust-anchor-file", material.credentialAnchor().toString());
        settings.put("sharewise.iam.remote-identity.enabled", "true");
        return IntegrationTestContext.start(
                PostgresTestDatabase.ConnectionSettings.fromEnvironment(), database -> { }, settings,
                GroupsRemoteIamHost.class, ProductionEntityScanConfiguration.class, GroupsRemoteIamWiring.class);
    }

    private Material material() throws Exception {
        TrustMaterial iam = RestrictedCompositionFixture.provision(directory, "sharewise.iam.auth",
                "https://iam.sharewise.test", true);
        Instant notBefore = Instant.now().minus(Duration.ofDays(1));
        Instant notAfter = Instant.now().plus(Duration.ofDays(7));
        CredentialCertificates.Authority transportCa = CredentialCertificates.credentialCa(notBefore, notAfter);
        CredentialCertificates.Issued tls = CredentialCertificates.dnsServer(transportCa, "localhost", notBefore, notAfter);
        Path keystore = directory.resolve("iam-https.p12");
        KeyStore store = KeyStore.getInstance("PKCS12");
        store.load(null, null);
        char[] password = "test".toCharArray();
        store.setKeyEntry("server", tls.keyPair().getPrivate(), password, tls.chain().toArray(Certificate[]::new));
        try (OutputStream output = Files.newOutputStream(keystore)) {
            store.store(output, password);
        }
        Path transportAnchor = CredentialCertificates.writePem(directory, "transport-ca.pem", transportCa.pem());
        Path credentialAnchor = CredentialCertificates.writePem(directory, "credential-ca.pem", iam.ca().pem());
        CredentialCertificates.Issued groupsLeaf = CredentialCertificates.issue(iam.ca(),
                JwtSignerName.service(GROUPS.principal(), GROUPS.deployment()), notBefore, notAfter);
        return new Material(iam, keystore, transportAnchor, credentialAnchor, groupsLeaf);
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

    private record Material(TrustMaterial iam, Path keystore, Path transportAnchor, Path credentialAnchor,
            CredentialCertificates.Issued groupsLeaf) {
    }

    @Configuration(proxyBeanMethods = false)
    @EnableAutoConfiguration
    @ComponentScan(basePackages = "de.hsh.favs.sharewise.identity.events")
    @Import({SharedInfrastructureConfiguration.class, IamClientConfiguration.class,
        IamRemoteIdentityPortConfiguration.class, GroupAuthorityConfiguration.class})
    static class GroupsRemoteIamHost {
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class GroupsRemoteIamWiring {
        @Bean(destroyMethod = "close")
        InterServiceHttpClient interServiceHttpClient(ObjectProvider<DirectUserCredentialSource> userCredentials) {
            InterServiceHttpClient delegate = DestinationHttpClients.create(
                    List.of(DestinationEndpoint.of(
                            IamIdentityVerificationProtocol.DESTINATION,
                            IAM_BASE.get(),
                            IamIdentityVerificationProtocol.AUDIENCE,
                            true)),
                    GROUPS,
                    GROUPS_LEAF.get().signer(CREDENTIAL_CA.get().trust(JwtSignerPolicy.service(GROUPS.principal())),
                            Clock.systemUTC()),
                    TRANSPORT_TRUST.get(),
                    userCredentials,
                    Clock.systemUTC());
            return new InterServiceHttpClient() {
                @Override
                public <T> Result<T, DestinationHttpFailure> execute(
                        DestinationId destination, DestinationCall call, Class<T> type) {
                    DISPATCHES.incrementAndGet();
                    return delegate.execute(destination, call, type);
                }

                @Override
                public <T> Result<T, DestinationHttpFailure> execute(
                        DestinationId destination, DestinationCall call, ResponseContract<T> contract) {
                    DISPATCHES.incrementAndGet();
                    return delegate.execute(destination, call, contract);
                }

                @Override
                public void close() {
                    delegate.close();
                }
            };
        }
    }
}

package de.hsh.favs.sharewise.finance.internal.lifecycle;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;

import de.hsh.favs.sharewise.ShareWiseApplication;
import de.hsh.favs.sharewise.finance.composition.FinanceConfiguration;
import de.hsh.favs.sharewise.finance.internal.actor.FinancialActor;
import de.hsh.favs.sharewise.finance.internal.actor.MembershipState;
import de.hsh.favs.sharewise.finance.internal.group.FinancialGroup;
import de.hsh.favs.sharewise.finance.internal.group.FinancialGroupState;
import de.hsh.favs.sharewise.finance.internal.group.FinancialRevision;
import de.hsh.favs.sharewise.finance.internal.persistence.FinanceTestFixture;
import de.hsh.favs.sharewise.groups.GroupRole;
import de.hsh.favs.sharewise.groups.composition.GroupClientConfiguration;
import de.hsh.favs.sharewise.groups.composition.GroupRemoteAuthorizationPortConfiguration;
import de.hsh.favs.sharewise.groups.internal.persistence.GroupTestFixture;
import de.hsh.favs.sharewise.groups.protocol.GroupMembershipVerificationProtocol;
import de.hsh.favs.sharewise.identity.composition.IamClientConfiguration;
import de.hsh.favs.sharewise.shared.composition.SharedInfrastructureConfiguration;
import de.hsh.favs.sharewise.shared.infra.claims.SupplementaryCredentialInputs;
import de.hsh.favs.sharewise.shared.infra.di.OperationDispatcher;
import de.hsh.favs.sharewise.shared.infra.http.DestinationCall;
import de.hsh.favs.sharewise.shared.infra.http.DestinationEndpoint;
import de.hsh.favs.sharewise.shared.infra.http.DestinationHttpClients;
import de.hsh.favs.sharewise.shared.infra.http.DestinationHttpFailure;
import de.hsh.favs.sharewise.shared.infra.http.DestinationId;
import de.hsh.favs.sharewise.shared.infra.http.DirectUserCredentialSource;
import de.hsh.favs.sharewise.shared.infra.http.InterServiceHttpClient;
import de.hsh.favs.sharewise.shared.infra.http.ResponseContract;
import de.hsh.favs.sharewise.shared.infra.security.JwtCredentialCodec;
import de.hsh.favs.sharewise.shared.infra.security.JwtCredentialProfile;
import de.hsh.favs.sharewise.shared.infra.security.JwtIssueRequest;
import de.hsh.favs.sharewise.shared.infra.security.JwtSignerName;
import de.hsh.favs.sharewise.shared.infra.security.JwtSignerPolicy;
import de.hsh.favs.sharewise.shared.infra.security.OpaqueCredential;
import de.hsh.favs.sharewise.shared.infra.security.ServiceIdentity;
import de.hsh.favs.sharewise.shared.infra.security.SupplementaryCredentialVerifier;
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
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.jooq.SQLDialect;
import org.jooq.impl.DSL;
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

/** C5: Finance archive through the production remote Groups adapter and HTTPS. */
@Tag("e2e")
@Execution(ExecutionMode.SAME_THREAD)
class FinanceRemoteGroupAuthorizationE2E {
    private static final String IAM_ISSUER = "https://iam.sharewise.test";
    private static final String GROUPS_ISSUER = "https://groups.sharewise.test";
    private static final ServiceIdentity FINANCE = new ServiceIdentity(
            GroupMembershipVerificationProtocol.DELEGATED_PRINCIPAL, "finance-shard-0");
    private static final UUID ADMIN = UUID.fromString("019ab800-0000-7000-8000-000000000401");
    private static final UUID SESSION = UUID.fromString("019ab800-0000-7000-8000-000000000402");
    private static final FinancialRevision ZERO = new FinancialRevision(0);
    private static final AtomicReference<URI> GROUPS_BASE = new AtomicReference<>();
    private static final AtomicReference<Path> TRANSPORT_TRUST = new AtomicReference<>();
    private static final AtomicReference<CredentialCertificates.Issued> FINANCE_LEAF = new AtomicReference<>();
    private static final AtomicReference<CredentialCertificates.Authority> CREDENTIAL_CA = new AtomicReference<>();
    private static final AtomicInteger DISPATCHES = new AtomicInteger();

    @TempDir Path directory;

    @Test
    void archiveConfirmsCurrentAdminOverHttpsOnceAndCommits() throws Exception {
        Material material = material();
        try (IntegrationTestContext groups = groupsProvider(material);
             IntegrationTestContext finance = financeConsumer(material, groups)) {
            UUID group = seedOpenGroup(groups, finance, ADMIN);
            DISPATCHES.set(0);
            LifecycleSnapshot archived = ok(transition(finance, material, group, ADMIN, "archived", ZERO));
            assertEquals(1, DISPATCHES.get());
            assertEquals(new LifecycleSnapshot(group, ZERO.next(), FinancialGroupState.ARCHIVED), archived);
            assertEquals(new FinancialGroup(group, FinancialGroupState.ARCHIVED, ZERO.next()),
                    FinanceTestFixture.root(finance, group).orElseThrow());
            assertEquals(1, FinanceTestFixture.changeRecords(finance, group).size());
        }
    }

    @Test
    void demotionRejectsAStillValidAdminAttestationWithoutWriting() throws Exception {
        Material material = material();
        try (IntegrationTestContext groups = groupsProvider(material);
             IntegrationTestContext finance = financeConsumer(material, groups)) {
            UUID group = seedOpenGroup(groups, finance, ADMIN);
            IntegrationTestContext.seedCommitted(groups.database(), connection ->
                    GroupTestFixture.changeRole(DSL.using(connection, SQLDialect.POSTGRES), group, ADMIN,
                            GroupRole.MEMBER));
            FinanceTestFixture.CommittedState before = FinanceTestFixture.committedState(finance);
            DISPATCHES.set(0);
            Result<LifecycleSnapshot, LifecycleFailure> result =
                    transition(finance, material, group, ADMIN, "archived", ZERO);
            assertEquals(1, DISPATCHES.get());
            assertInstanceOf(LifecycleFailure.AdministratorRevoked.class,
                    result.fold(value -> null, failure -> failure));
            assertEquals(before, FinanceTestFixture.committedState(finance));
        }
    }

    @Test
    void missingGroupIsAuthoritativeDenialWithoutWriting() throws Exception {
        Material material = material();
        try (IntegrationTestContext groups = groupsProvider(material);
             IntegrationTestContext finance = financeConsumer(material, groups)) {
            UUID group = UUID.fromString("019ab800-0000-7000-8000-000000000499");
            GroupTestFixture.provision(groups, ADMIN);
            FinanceTestFixture.seedRoot(finance, group, FinancialGroupState.OPEN, 0);
            FinanceTestFixture.seedActor(finance, new FinancialActor(group, ADMIN, MembershipState.ACTIVE, 1));
            FinanceTestFixture.CommittedState before = FinanceTestFixture.committedState(finance);
            DISPATCHES.set(0);
            Result<LifecycleSnapshot, LifecycleFailure> result =
                    transition(finance, material, group, ADMIN, "archived", ZERO);
            assertEquals(1, DISPATCHES.get());
            assertInstanceOf(LifecycleFailure.AdministratorRevoked.class,
                    result.fold(value -> null, failure -> failure));
            assertEquals(before, FinanceTestFixture.committedState(finance));
        }
    }

    @Test
    void unavailableAuthorityDoesNotWrite() throws Exception {
        Material material = material();
        try (IntegrationTestContext groups = groupsProvider(material);
             IntegrationTestContext finance = financeConsumer(material, groups)) {
            UUID group = seedOpenGroup(groups, finance, ADMIN);
            FinanceTestFixture.CommittedState before = FinanceTestFixture.committedState(finance);
            groups.close();
            Result<LifecycleSnapshot, LifecycleFailure> result =
                    transition(finance, material, group, ADMIN, "archived", ZERO);
            assertInstanceOf(LifecycleFailure.AuthorityUnavailable.class,
                    result.fold(value -> null, failure -> failure));
            assertEquals(before, FinanceTestFixture.committedState(finance));
        }
    }

    @Test
    void localRevisionConflictAfterASuccessfulLookupDoesNotWrite() throws Exception {
        Material material = material();
        try (IntegrationTestContext groups = groupsProvider(material);
             IntegrationTestContext finance = financeConsumer(material, groups)) {
            UUID group = seedOpenGroup(groups, finance, ADMIN);
            FinanceTestFixture.CommittedState before = FinanceTestFixture.committedState(finance);
            DISPATCHES.set(0);
            Result<LifecycleSnapshot, LifecycleFailure> result =
                    transition(finance, material, group, ADMIN, "archived", ZERO.next());
            assertEquals(1, DISPATCHES.get());
            assertInstanceOf(LifecycleFailure.GroupRevisionConflict.class,
                    result.fold(value -> null, failure -> failure));
            assertEquals(before, FinanceTestFixture.committedState(finance));
        }
    }

    @Test
    void closeAndReopenDoNotCallGroups() throws Exception {
        Material material = material();
        try (IntegrationTestContext groups = groupsProvider(material);
             IntegrationTestContext finance = financeConsumer(material, groups)) {
            UUID group = seedOpenGroup(groups, finance, ADMIN);
            DISPATCHES.set(0);
            ok(transition(finance, material, group, ADMIN, "closed", ZERO));
            ok(transition(finance, material, group, ADMIN, "open", ZERO.next()));
            assertEquals(0, DISPATCHES.get());
            assertEquals(new FinancialGroup(group, FinancialGroupState.OPEN, new FinancialRevision(2)),
                    FinanceTestFixture.root(finance, group).orElseThrow());
        }
    }

    private IntegrationTestContext groupsProvider(Material material) throws Exception {
        Map<String, Object> settings = new HashMap<>(RestrictedCompositionFixture.propertyMap(material.iam()));
        settings.putAll(RestrictedCompositionFixture.propertyMap(material.groups()));
        settings.put("sharewise.groups.attestation.trusted-primary-issuer", IAM_ISSUER);
        settings.put("server.ssl.enabled", "true");
        settings.put("server.ssl.key-store", material.keystore().toUri().toString());
        settings.put("server.ssl.key-store-password", "test");
        settings.put("server.ssl.key-store-type", "PKCS12");
        settings.put("server.ssl.key-alias", "server");
        settings.put("sharewise.service.inbound.enabled", "true");
        settings.put("sharewise.service.inbound.audience", GroupMembershipVerificationProtocol.AUDIENCE);
        settings.put("sharewise.service.inbound.principals", GroupMembershipVerificationProtocol.DELEGATED_PRINCIPAL);
        settings.put("sharewise.service.inbound.trust-anchor-file", material.credentialAnchor().toString());
        return IntegrationTestContext.startServlet(
                PostgresTestDatabase.ConnectionSettings.fromEnvironment(), database -> { }, settings,
                ShareWiseApplication.class, ProductionEntityScanConfiguration.class);
    }

    private IntegrationTestContext financeConsumer(Material material, IntegrationTestContext groups) {
        int port = ((ServletWebServerApplicationContext) groups.context()).getWebServer().getPort();
        GROUPS_BASE.set(URI.create("https://localhost:" + port));
        TRANSPORT_TRUST.set(material.transportAnchor());
        FINANCE_LEAF.set(material.financeLeaf());
        CREDENTIAL_CA.set(material.iam().ca());
        DISPATCHES.set(0);
        Map<String, Object> settings = new HashMap<>();
        settings.putAll(RestrictedCompositionFixture.propertyMap(material.iam()));
        settings.putAll(RestrictedCompositionFixture.propertyMap(material.groups()));
        settings.put("sharewise.groups.attestation.trusted-primary-issuer", IAM_ISSUER);
        settings.put("sharewise.groups.remote-authorization.enabled", "true");
        return IntegrationTestContext.start(
                PostgresTestDatabase.ConnectionSettings.fromEnvironment(), database -> { }, settings,
                FinanceRemoteGroupsHost.class, ProductionEntityScanConfiguration.class, FinanceRemoteGroupsWiring.class);
    }

    private Material material() throws Exception {
        TrustMaterial iam = RestrictedCompositionFixture.provision(directory, "sharewise.iam.auth",
                IAM_ISSUER, true);
        TrustMaterial groups = RestrictedCompositionFixture.provision(directory, "sharewise.groups.attestation",
                GROUPS_ISSUER, true);
        Instant notBefore = Instant.now().minus(Duration.ofDays(1));
        Instant notAfter = Instant.now().plus(Duration.ofDays(7));
        CredentialCertificates.Authority transportCa = CredentialCertificates.credentialCa(notBefore, notAfter);
        CredentialCertificates.Issued tls = CredentialCertificates.dnsServer(transportCa, "localhost", notBefore, notAfter);
        Path keystore = directory.resolve("groups-https.p12");
        KeyStore store = KeyStore.getInstance("PKCS12");
        store.load(null, null);
        char[] password = "test".toCharArray();
        store.setKeyEntry("server", tls.keyPair().getPrivate(), password, tls.chain().toArray(Certificate[]::new));
        try (OutputStream output = Files.newOutputStream(keystore)) {
            store.store(output, password);
        }
        Path transportAnchor = CredentialCertificates.writePem(directory, "transport-ca.pem", transportCa.pem());
        Path credentialAnchor = CredentialCertificates.writePem(directory, "credential-ca.pem", iam.ca().pem());
        CredentialCertificates.Issued financeLeaf = CredentialCertificates.issue(iam.ca(),
                JwtSignerName.service(FINANCE.principal(), FINANCE.deployment()), notBefore, notAfter);
        return new Material(iam, groups, keystore, transportAnchor, credentialAnchor, financeLeaf);
    }

    private static UUID seedOpenGroup(IntegrationTestContext groups, IntegrationTestContext finance, UUID administrator)
            throws Exception {
        GroupTestFixture.provision(groups, administrator);
        UUID group = GroupTestFixture.seedGroup(groups, "Remote Archive", administrator);
        FinanceTestFixture.seedRoot(finance, group, FinancialGroupState.OPEN, 0);
        FinanceTestFixture.seedActor(finance, new FinancialActor(group, administrator, MembershipState.ACTIVE, 1));
        return group;
    }

    private static Result<LifecycleSnapshot, LifecycleFailure> transition(IntegrationTestContext finance,
            Material material, UUID groupId, UUID user, String newState, FinancialRevision expected) {
        Instant now = Instant.now().truncatedTo(ChronoUnit.SECONDS);
        JwtCredentialCodec primaryCodec = finance.context().getBean("iamPrimaryJwtCredentialCodec",
                JwtCredentialCodec.class);
        SupplementaryCredentialVerifier verifier = finance.context().getBean(SupplementaryCredentialVerifier.class);
        String iamCompact = signer(primaryCodec.profile(), material.iam()).sign(
                new JwtIssueRequest(user, SESSION.toString(), UUID.randomUUID().toString(),
                        now, now, now.plusSeconds(60), Optional.empty(), Map.of()));
        VerifiedJwtCredentialCandidate primary = primaryCodec.verify(iamCompact)
                .withMaterial(new OpaqueCredential(iamCompact));
        VerifiedJwtCredentialCandidate admin = verifier.verify(signer(verifier.profile(), material.groups()).sign(
                new JwtIssueRequest(user, SESSION.toString(), UUID.randomUUID().toString(),
                        now, now, now.plusSeconds(120), Optional.of(IAM_ISSUER),
                        Map.of("group_id", groupId.toString(), "role", "ADMIN"))));
        return finance.context().getBean(OperationDispatcher.class).dispatch(inputs -> {
            inputs.add(VerifiedJwtCredentialCandidate.class, primary);
            inputs.add(SupplementaryCredentialInputs.class, new SupplementaryCredentialInputs(List.of(admin)));
        }, LifecycleService.class, service -> service.transition(
                new LifecycleCommand(groupId, newState, Result.ok(expected))));
    }

    private static JwtCredentialCodec signer(JwtCredentialProfile profile, TrustMaterial material) {
        JwtSignerPolicy policy = profile.kind() == JwtCredentialProfile.Kind.PRIMARY
                ? CredentialCertificates.iamPolicy()
                : CredentialCertificates.groupsPolicy();
        return new JwtCredentialCodec(profile, material.issued().signer(material.ca().trust(policy),
                Clock.systemUTC()), Clock.systemUTC());
    }

    private static LifecycleSnapshot ok(Result<LifecycleSnapshot, LifecycleFailure> result) {
        return result.fold(value -> value, failure -> {
            throw new AssertionError(failure);
        });
    }

    private record Material(TrustMaterial iam, TrustMaterial groups, Path keystore, Path transportAnchor,
            Path credentialAnchor, CredentialCertificates.Issued financeLeaf) {
    }

    @Configuration(proxyBeanMethods = false)
    @EnableAutoConfiguration
    @ComponentScan(basePackages = "de.hsh.favs.sharewise.identity.events")
    @Import({SharedInfrastructureConfiguration.class, IamClientConfiguration.class,
        GroupClientConfiguration.class, GroupRemoteAuthorizationPortConfiguration.class,
        FinanceConfiguration.class})
    static class FinanceRemoteGroupsHost {
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class FinanceRemoteGroupsWiring {
        @Bean(destroyMethod = "close")
        InterServiceHttpClient interServiceHttpClient(ObjectProvider<DirectUserCredentialSource> userCredentials) {
            InterServiceHttpClient delegate = DestinationHttpClients.create(
                    List.of(DestinationEndpoint.of(
                            GroupMembershipVerificationProtocol.DESTINATION,
                            GROUPS_BASE.get(),
                            GroupMembershipVerificationProtocol.AUDIENCE,
                            true)),
                    FINANCE,
                    FINANCE_LEAF.get().signer(CREDENTIAL_CA.get().trust(JwtSignerPolicy.service(FINANCE.principal())),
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

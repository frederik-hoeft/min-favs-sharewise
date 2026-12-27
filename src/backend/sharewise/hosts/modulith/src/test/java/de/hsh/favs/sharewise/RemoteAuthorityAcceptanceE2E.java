package de.hsh.favs.sharewise;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

import com.jayway.jsonpath.JsonPath;
import de.hsh.favs.sharewise.finance.composition.FinanceConfiguration;
import de.hsh.favs.sharewise.finance.internal.actor.FinancialActor;
import de.hsh.favs.sharewise.finance.internal.actor.MembershipState;
import de.hsh.favs.sharewise.finance.internal.group.FinancialGroup;
import de.hsh.favs.sharewise.finance.internal.group.FinancialGroupState;
import de.hsh.favs.sharewise.finance.internal.group.FinancialRevision;
import de.hsh.favs.sharewise.finance.internal.lifecycle.LifecycleCommand;
import de.hsh.favs.sharewise.finance.internal.lifecycle.LifecycleFailure;
import de.hsh.favs.sharewise.finance.internal.lifecycle.LifecycleService;
import de.hsh.favs.sharewise.finance.internal.lifecycle.LifecycleSnapshot;
import de.hsh.favs.sharewise.finance.internal.persistence.FinanceTestFixture;
import de.hsh.favs.sharewise.groups.composition.GroupAuthorityConfiguration;
import de.hsh.favs.sharewise.groups.composition.GroupClientConfiguration;
import de.hsh.favs.sharewise.groups.composition.GroupRemoteAuthorizationPortConfiguration;
import de.hsh.favs.sharewise.groups.internal.application.group.GroupCreationService;
import de.hsh.favs.sharewise.groups.internal.authorization.GroupCurrentMembershipVerification;
import de.hsh.favs.sharewise.groups.protocol.GroupMembershipVerificationProtocol;
import de.hsh.favs.sharewise.identity.IdentityContext;
import de.hsh.favs.sharewise.identity.IdentityPort;
import de.hsh.favs.sharewise.identity.IdentityVerificationFailure;
import de.hsh.favs.sharewise.identity.VerifiedIdentity;
import de.hsh.favs.sharewise.identity.composition.IamClientConfiguration;
import de.hsh.favs.sharewise.identity.composition.IamRemoteIdentityPortConfiguration;
import de.hsh.favs.sharewise.identity.internal.auth.AuthenticationResult;
import de.hsh.favs.sharewise.identity.internal.auth.RegistrationCommand;
import de.hsh.favs.sharewise.identity.internal.auth.RegistrationService;
import de.hsh.favs.sharewise.identity.internal.auth.credential.PasswordPolicy;
import de.hsh.favs.sharewise.identity.internal.verification.IamCurrentIdentityVerification;
import de.hsh.favs.sharewise.identity.protocol.IamIdentityVerificationProtocol;
import de.hsh.favs.sharewise.identity.transport.IamCredentialEntrySecurityContribution;
import de.hsh.favs.sharewise.shared.composition.SharedInfrastructureConfiguration;
import de.hsh.favs.sharewise.shared.infra.claims.SupplementaryCredentialInputs;
import de.hsh.favs.sharewise.shared.infra.di.OperationDispatcher;
import de.hsh.favs.sharewise.shared.infra.http.DestinationCall;
import de.hsh.favs.sharewise.shared.infra.http.DestinationEndpoint;
import de.hsh.favs.sharewise.shared.infra.http.DestinationHttpClients;
import de.hsh.favs.sharewise.shared.infra.http.DestinationHttpFailure;
import de.hsh.favs.sharewise.shared.infra.http.DestinationId;
import de.hsh.favs.sharewise.shared.infra.http.DirectUserCredentialSource;
import de.hsh.favs.sharewise.shared.infra.di.OperationIngressDispatcher;
import de.hsh.favs.sharewise.shared.infra.http.InterServiceHttpClient;
import de.hsh.favs.sharewise.shared.infra.http.ResponseContract;
import de.hsh.favs.sharewise.shared.infra.security.JwtCredentialCodec;
import de.hsh.favs.sharewise.shared.infra.security.JwtCredentialProfile;
import de.hsh.favs.sharewise.shared.infra.security.JwtIssueRequest;
import de.hsh.favs.sharewise.shared.infra.security.JwtSignerName;
import de.hsh.favs.sharewise.shared.infra.security.JwtSignerPolicy;
import de.hsh.favs.sharewise.shared.infra.security.OpaqueCredential;
import de.hsh.favs.sharewise.shared.infra.security.PkixCertificates;
import de.hsh.favs.sharewise.shared.infra.security.ServiceCredentialVerifier;
import de.hsh.favs.sharewise.shared.infra.security.ServiceIdentity;
import de.hsh.favs.sharewise.shared.infra.security.ServicePrincipalContext;
import de.hsh.favs.sharewise.shared.infra.security.SupplementaryCredentialVerifier;
import de.hsh.favs.sharewise.shared.infra.security.VerifiedJwtCredentialCandidate;
import de.hsh.favs.sharewise.shared.infra.web.DelegatedAuthorizationTransport;
import de.hsh.favs.sharewise.shared.result.Result;
import de.hsh.favs.sharewise.testsupport.configuration.RestrictedCompositionFixture;
import de.hsh.favs.sharewise.testsupport.configuration.RestrictedCompositionFixture.TrustMaterial;
import de.hsh.favs.sharewise.testsupport.integration.IntegrationTestContext;
import de.hsh.favs.sharewise.testsupport.postgres.PostgresTestDatabase;
import de.hsh.favs.sharewise.testsupport.postgres.ProductionEntityScanConfiguration;
import de.hsh.favs.sharewise.testsupport.security.CredentialCertificates;
import java.io.OutputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyStore;
import java.security.cert.Certificate;
import java.security.cert.X509Certificate;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.io.IOException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Function;
import javax.net.ssl.SSLContext;
import jakarta.servlet.Filter;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import javax.net.ssl.TrustManagerFactory;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.web.server.servlet.context.ServletWebServerApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.context.annotation.ScopedProxyMode;
import org.springframework.http.HttpHeaders;
import org.springframework.web.context.annotation.RequestScope;

/**
 * C11: both remote consumers against independently addressed HTTPS receivers.
 *
 * <p>From {@code src/backend/sharewise}:
 * {@code ./mvnw -B -ntp -Pe2e-tests -Dit.test=RemoteAuthorityAcceptanceE2E verify}
 */
@Tag("e2e")
@Execution(ExecutionMode.SAME_THREAD)
class RemoteAuthorityAcceptanceE2E {
    private static final String PASSWORD = "original-password-long";
    private static final String IAM_ISSUER = "https://iam.sharewise.test";
    private static final String GROUPS_ISSUER = "https://groups.sharewise.test";
    private static final ServiceIdentity GROUPS = new ServiceIdentity(
            IamIdentityVerificationProtocol.DELEGATED_PRINCIPAL, "groups-main");
    private static final ServiceIdentity FINANCE = new ServiceIdentity(
            GroupMembershipVerificationProtocol.DELEGATED_PRINCIPAL, "finance-shard-0");
    private static final FinancialRevision ZERO = new FinancialRevision(0);
    private static final AtomicReference<URI> IAM_BASE = new AtomicReference<>();
    private static final AtomicReference<URI> GROUPS_BASE = new AtomicReference<>();
    private static final AtomicReference<Path> TRANSPORT_TRUST = new AtomicReference<>();
    private static final AtomicReference<CredentialCertificates.Issued> GROUPS_LEAF = new AtomicReference<>();
    private static final AtomicReference<CredentialCertificates.Issued> FINANCE_LEAF = new AtomicReference<>();
    private static final AtomicReference<CredentialCertificates.Authority> CREDENTIAL_CA = new AtomicReference<>();
    private static final AtomicInteger IAM_DISPATCHES = new AtomicInteger();
    private static final AtomicInteger GROUPS_DISPATCHES = new AtomicInteger();
    private static final AtomicInteger IAM_RECEIVER_HITS = new AtomicInteger();
    private static final AtomicInteger GROUPS_RECEIVER_HITS = new AtomicInteger();
    private static final AtomicReference<String> IAM_DELEGATED = new AtomicReference<>();
    private static final AtomicReference<String> GROUPS_DELEGATED = new AtomicReference<>();
    private static final ConcurrentHashMap<String, AdmissionSnapshot> SNAPSHOTS = new ConcurrentHashMap<>();
    private static final AtomicReference<String> NESTED_HOP = new AtomicReference<>();

    @TempDir Path directory;

    @Test
    void groupsReconcilesThroughIamAndFinanceArchivesThroughGroups() throws Exception {
        Material material = material();
        try (IntegrationTestContext iam = iamProvider(material);
             IntegrationTestContext groups = groupsConsumer(material, iam);
             IntegrationTestContext finance = financeConsumer(material, groups);
             HttpClient client = httpsClient(material.transportAnchor())) {
            AuthenticationResult caller = register(iam, "c11-remote@example.test");
            String iamCompact = caller.accessToken().value();
            resetObservations();
            HttpResponse<String> created = send(client, groupsBase(groups), "POST", "/api/groups/v1/groups",
                    "Bearer " + iamCompact, "{\"name\":\"C11 Trip\"}", Map.of());
            assertEquals(201, created.statusCode(), created.statusCode() + " " + created.body());
            assertEquals(1, IAM_DISPATCHES.get());
            assertEquals(1, IAM_RECEIVER_HITS.get());
            assertEquals("Bearer " + iamCompact, IAM_DELEGATED.get());
            assertSnapshot(IamCurrentIdentityVerification.class, caller, GROUPS.principal(), false);
            assertSnapshot(GroupCreationService.class, caller, "", true);
            UUID group = UUID.fromString(JsonPath.read(created.body(), "$.id"));

            FinanceTestFixture.seedRoot(finance, group, FinancialGroupState.OPEN, 0);
            FinanceTestFixture.seedActor(finance,
                    new FinancialActor(group, caller.userId(), MembershipState.ACTIVE, 1));
            GROUPS_DISPATCHES.set(0);
            GROUPS_DELEGATED.set(null);
            GROUPS_RECEIVER_HITS.set(0);
            NESTED_HOP.set(null);
            LifecycleSnapshot archived = ok(archive(finance, material, group, caller));
            assertEquals(1, GROUPS_DISPATCHES.get());
            assertEquals(1, GROUPS_RECEIVER_HITS.get());
            assertEquals(2, IAM_DISPATCHES.get());
            assertEquals(1, IAM_RECEIVER_HITS.get());
            assertEquals("Bearer " + iamCompact, GROUPS_DELEGATED.get());
            assertSnapshot(GroupCurrentMembershipVerification.class, caller, FINANCE.principal(), false);
            assertEquals("UNAVAILABLE", NESTED_HOP.get());
            assertEquals(new LifecycleSnapshot(group, ZERO.next(), FinancialGroupState.ARCHIVED), archived);
            assertEquals(new FinancialGroup(group, FinancialGroupState.ARCHIVED, ZERO.next()),
                    FinanceTestFixture.root(finance, group).orElseThrow());
        }
    }

    @Test
    void eachReceiverRejectsWrongEvidenceAndRefusesASecondHop() throws Exception {
        Material material = material();
        try (IntegrationTestContext iam = iamProvider(material);
             IntegrationTestContext groups = groupsConsumer(material, iam);
             IntegrationTestContext finance = financeConsumer(material, groups);
             HttpClient client = httpsClient(material.transportAnchor())) {
            AuthenticationResult caller = register(iam, "c11-negatives@example.test");
            String iamBearer = "Bearer " + caller.accessToken().value();
            resetObservations();
            HttpResponse<String> created = send(client, groupsBase(groups), "POST", "/api/groups/v1/groups",
                    iamBearer, "{\"name\":\"C11 Isolation\"}", Map.of());
            assertEquals(201, created.statusCode(), created.statusCode() + " " + created.body());
            UUID group = UUID.fromString(JsonPath.read(created.body(), "$.id"));
            String membership = "{\"kind\":\"membership\",\"scope\":\"" + group + "\"}";
            String identity = "{\"kind\":\"identity\"}";
            String financeOnGroups = "Bearer " + serviceToken(material, FINANCE, material.financeLeaf(),
                    GroupMembershipVerificationProtocol.AUDIENCE);
            String groupsOnIam = "Bearer " + serviceToken(material, GROUPS, material.groupsLeaf(),
                    IamIdentityVerificationProtocol.AUDIENCE);
            int iamHitsAfterCreate = IAM_RECEIVER_HITS.get();

            HttpResponse<String> admitted = send(client, groupsBase(groups), "POST",
                    GroupMembershipVerificationProtocol.PATH, financeOnGroups, membership,
                    Map.of(DelegatedAuthorizationTransport.HEADER, iamBearer));
            assertEquals(200, admitted.statusCode(), admitted.body());
            assertEquals(caller.userId().toString(), JsonPath.read(admitted.body(), "$.userId"));
            assertEquals("ADMIN", JsonPath.read(admitted.body(), "$.role"));
            assertSnapshot(GroupCurrentMembershipVerification.class, caller, FINANCE.principal(), false);
            assertEquals("UNAVAILABLE", NESTED_HOP.get());
            assertEquals(iamHitsAfterCreate, IAM_RECEIVER_HITS.get());

            HttpResponse<String> iamAdmitted = send(client, iamBase(iam), "POST",
                    IamIdentityVerificationProtocol.PATH, groupsOnIam, identity,
                    Map.of(DelegatedAuthorizationTransport.HEADER, iamBearer));
            assertEquals(200, iamAdmitted.statusCode(), iamAdmitted.body());
            assertEquals(caller.userId().toString(), JsonPath.read(iamAdmitted.body(), "$.userId"));
            assertEquals(caller.sessionId().toString(), JsonPath.read(iamAdmitted.body(), "$.sessionId"));
            assertSnapshot(IamCurrentIdentityVerification.class, caller, GROUPS.principal(), false);

            HttpResponse<String> delegatedCreate = send(client, groupsBase(groups), "POST", "/api/groups/v1/groups",
                    financeOnGroups, "{\"name\":\"C11 Nested\"}",
                    Map.of(DelegatedAuthorizationTransport.HEADER, iamBearer));
            assertEquals(403, delegatedCreate.statusCode(), delegatedCreate.body());
            assertEquals("access_denied", JsonPath.read(delegatedCreate.body(), "$.code"));

            HttpResponse<String> expiredIam = send(client, groupsBase(groups), "POST",
                    GroupMembershipVerificationProtocol.PATH, financeOnGroups, membership,
                    Map.of(DelegatedAuthorizationTransport.HEADER, "Bearer " + expiredIam(material, caller)));
            assertEquals(401, expiredIam.statusCode(), expiredIam.body());
            assertEquals("invalid_credential", JsonPath.read(expiredIam.body(), "$.code"));

            HttpResponse<String> duplicateHeaders = sendDuplicateDelegated(client, groupsBase(groups),
                    GroupMembershipVerificationProtocol.PATH, financeOnGroups, membership, iamBearer);
            assertEquals(401, duplicateHeaders.statusCode(), duplicateHeaders.body());
            assertEquals("invalid_credential", JsonPath.read(duplicateHeaders.body(), "$.code"));

            HttpResponse<String> malformedDelegated = send(client, groupsBase(groups), "POST",
                    GroupMembershipVerificationProtocol.PATH, financeOnGroups, membership,
                    Map.of(DelegatedAuthorizationTransport.HEADER, "Bearer not-a-jwt"));
            assertEquals(401, malformedDelegated.statusCode(), malformedDelegated.body());
            assertEquals("invalid_credential", JsonPath.read(malformedDelegated.body(), "$.code"));

            HttpResponse<String> untrustedService = send(client, groupsBase(groups), "POST",
                    GroupMembershipVerificationProtocol.PATH, "Bearer " + untrustedServiceToken(material),
                    membership, Map.of(DelegatedAuthorizationTransport.HEADER, iamBearer));
            assertEquals(401, untrustedService.statusCode(), untrustedService.body());
            assertEquals("invalid_credential", JsonPath.read(untrustedService.body(), "$.code"));

            HttpResponse<String> iamServiceOnly = send(client, iamBase(iam), "POST",
                    IamIdentityVerificationProtocol.PATH, groupsOnIam, identity, Map.of());
            assertEquals(403, iamServiceOnly.statusCode(), iamServiceOnly.body());
            assertEquals("access_denied", JsonPath.read(iamServiceOnly.body(), "$.code"));

            HttpResponse<String> wrongGroupsAudience = send(client, groupsBase(groups), "POST",
                    GroupMembershipVerificationProtocol.PATH,
                    "Bearer " + serviceToken(material, FINANCE, material.financeLeaf(),
                            IamIdentityVerificationProtocol.AUDIENCE),
                    membership, Map.of(DelegatedAuthorizationTransport.HEADER, iamBearer));
            assertEquals(401, wrongGroupsAudience.statusCode(), wrongGroupsAudience.body());
            assertEquals("invalid_credential", JsonPath.read(wrongGroupsAudience.body(), "$.code"));

            HttpResponse<String> groupsPrincipalAtGroups = send(client, groupsBase(groups), "POST",
                    GroupMembershipVerificationProtocol.PATH,
                    "Bearer " + serviceToken(material, GROUPS, material.groupsLeaf(),
                            GroupMembershipVerificationProtocol.AUDIENCE),
                    membership, Map.of(DelegatedAuthorizationTransport.HEADER, iamBearer));
            assertEquals(401, groupsPrincipalAtGroups.statusCode(), groupsPrincipalAtGroups.body());
            assertEquals("invalid_credential", JsonPath.read(groupsPrincipalAtGroups.body(), "$.code"));

            HttpResponse<String> serviceOnly = send(client, groupsBase(groups), "POST",
                    GroupMembershipVerificationProtocol.PATH, financeOnGroups, membership, Map.of());
            assertEquals(403, serviceOnly.statusCode(), serviceOnly.body());
            assertEquals("access_denied", JsonPath.read(serviceOnly.body(), "$.code"));

            HttpResponse<String> financeAtIam = send(client, iamBase(iam), "POST",
                    IamIdentityVerificationProtocol.PATH, financeOnGroups, identity,
                    Map.of(DelegatedAuthorizationTransport.HEADER, iamBearer));
            assertEquals(401, financeAtIam.statusCode(), financeAtIam.body());
            assertEquals("invalid_credential", JsonPath.read(financeAtIam.body(), "$.code"));

            HttpResponse<String> groupsAudienceAtIam = send(client, iamBase(iam), "POST",
                    IamIdentityVerificationProtocol.PATH,
                    "Bearer " + serviceToken(material, GROUPS, material.groupsLeaf(),
                            GroupMembershipVerificationProtocol.AUDIENCE),
                    identity, Map.of(DelegatedAuthorizationTransport.HEADER, iamBearer));
            assertEquals(401, groupsAudienceAtIam.statusCode(), groupsAudienceAtIam.body());
            assertEquals("invalid_credential", JsonPath.read(groupsAudienceAtIam.body(), "$.code"));
        }
    }

    private IntegrationTestContext iamProvider(Material material) {
        Map<String, Object> settings = new HashMap<>(RestrictedCompositionFixture.propertyMap(material.iam()));
        settings.putAll(https(material));
        settings.put("sharewise.service.inbound.enabled", "true");
        settings.put("sharewise.service.inbound.audience", IamIdentityVerificationProtocol.AUDIENCE);
        settings.put("sharewise.service.inbound.principals", IamIdentityVerificationProtocol.DELEGATED_PRINCIPAL);
        settings.put("sharewise.service.inbound.trust-anchor-file", material.credentialAnchor().toString());
        return IntegrationTestContext.startServlet(
                PostgresTestDatabase.ConnectionSettings.fromEnvironment(), database -> { }, settings,
                ShareWiseApplication.class, ProductionEntityScanConfiguration.class, IamCaptureWiring.class);
    }

    private IntegrationTestContext groupsConsumer(Material material, IntegrationTestContext iam) {
        int port = ((ServletWebServerApplicationContext) iam.context()).getWebServer().getPort();
        IAM_BASE.set(URI.create("https://localhost:" + port));
        TRANSPORT_TRUST.set(material.transportAnchor());
        GROUPS_LEAF.set(material.groupsLeaf());
        CREDENTIAL_CA.set(material.iam().ca());
        IAM_DISPATCHES.set(0);
        IAM_RECEIVER_HITS.set(0);
        Map<String, Object> settings = new HashMap<>();
        settings.putAll(RestrictedCompositionFixture.propertyMap(material.iam()));
        settings.putAll(RestrictedCompositionFixture.propertyMap(material.groups()));
        settings.put("sharewise.groups.attestation.trusted-primary-issuer", IAM_ISSUER);
        settings.put("sharewise.iam.remote-identity.enabled", "true");
        settings.putAll(https(material));
        settings.put("sharewise.service.inbound.enabled", "true");
        settings.put("sharewise.service.inbound.audience", GroupMembershipVerificationProtocol.AUDIENCE);
        settings.put("sharewise.service.inbound.principals", GroupMembershipVerificationProtocol.DELEGATED_PRINCIPAL);
        settings.put("sharewise.service.inbound.trust-anchor-file", material.credentialAnchor().toString());
        return IntegrationTestContext.startServlet(
                PostgresTestDatabase.ConnectionSettings.fromEnvironment(), database -> { }, settings,
                GroupsRemoteHost.class, ProductionEntityScanConfiguration.class, GroupsRemoteWiring.class);
    }

    private IntegrationTestContext financeConsumer(Material material, IntegrationTestContext groups) {
        int port = ((ServletWebServerApplicationContext) groups.context()).getWebServer().getPort();
        GROUPS_BASE.set(URI.create("https://localhost:" + port));
        TRANSPORT_TRUST.set(material.transportAnchor());
        FINANCE_LEAF.set(material.financeLeaf());
        CREDENTIAL_CA.set(material.iam().ca());
        GROUPS_DISPATCHES.set(0);
        GROUPS_RECEIVER_HITS.set(0);
        Map<String, Object> settings = new HashMap<>();
        settings.putAll(RestrictedCompositionFixture.propertyMap(material.iam()));
        settings.putAll(RestrictedCompositionFixture.propertyMap(material.groups()));
        settings.put("sharewise.groups.attestation.trusted-primary-issuer", IAM_ISSUER);
        settings.put("sharewise.groups.remote-authorization.enabled", "true");
        return IntegrationTestContext.start(
                PostgresTestDatabase.ConnectionSettings.fromEnvironment(), database -> { }, settings,
                FinanceRemoteHost.class, ProductionEntityScanConfiguration.class, FinanceRemoteWiring.class);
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
        Path keystore = directory.resolve("c11-https.p12");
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
        CredentialCertificates.Issued financeLeaf = CredentialCertificates.issue(iam.ca(),
                JwtSignerName.service(FINANCE.principal(), FINANCE.deployment()), notBefore, notAfter);
        return new Material(iam, groups, keystore, transportAnchor, credentialAnchor, groupsLeaf, financeLeaf);
    }

    private static Map<String, Object> https(Material material) {
        return Map.of(
                "server.ssl.enabled", "true",
                "server.ssl.key-store", material.keystore().toUri().toString(),
                "server.ssl.key-store-password", "test",
                "server.ssl.key-store-type", "PKCS12",
                "server.ssl.key-alias", "server");
    }

    private static AuthenticationResult register(IntegrationTestContext iam, String email) {
        return iam.context().getBean(OperationDispatcher.class).dispatch(RegistrationService.class,
                service -> service.register(RegistrationCommand.from(email, PASSWORD, "Test user",
                        PasswordPolicy.initial())))
                .fold(value -> value, failure -> {
                    throw new AssertionError(failure);
                });
    }

    private static Result<LifecycleSnapshot, LifecycleFailure> archive(IntegrationTestContext finance,
            Material material, UUID groupId, AuthenticationResult caller) {
        Instant now = Instant.now().truncatedTo(ChronoUnit.SECONDS);
        JwtCredentialCodec primaryCodec = finance.context().getBean("iamPrimaryJwtCredentialCodec",
                JwtCredentialCodec.class);
        SupplementaryCredentialVerifier verifier = finance.context().getBean(SupplementaryCredentialVerifier.class);
        String iamCompact = caller.accessToken().value();
        VerifiedJwtCredentialCandidate primary = primaryCodec.verify(iamCompact)
                .withMaterial(new OpaqueCredential(iamCompact));
        VerifiedJwtCredentialCandidate admin = verifier.verify(signer(verifier.profile(), material.groups()).sign(
                new JwtIssueRequest(caller.userId(), caller.sessionId().toString(), UUID.randomUUID().toString(),
                        now, now, now.plusSeconds(120), Optional.of(IAM_ISSUER),
                        Map.of("group_id", groupId.toString(), "role", "ADMIN"))));
        return finance.context().getBean(OperationDispatcher.class).dispatch(inputs -> {
            inputs.add(VerifiedJwtCredentialCandidate.class, primary);
            inputs.add(SupplementaryCredentialInputs.class, new SupplementaryCredentialInputs(List.of(admin)));
        }, LifecycleService.class, service -> service.transition(
                new LifecycleCommand(groupId, "archived", Result.ok(ZERO))));
    }

    private static String serviceToken(Material material, ServiceIdentity identity,
            CredentialCertificates.Issued leaf, String audience) {
        Instant now = Instant.now().truncatedTo(ChronoUnit.SECONDS);
        JwtCredentialProfile profile = new JwtCredentialProfile(
                "service", identity.issuer(), ServiceCredentialVerifier.TOKEN_TYPE, Set.of(audience),
                JwtCredentialProfile.Kind.SERVICE, Set.of(), Duration.ofSeconds(60), Duration.ofSeconds(5),
                ServiceCredentialVerifier.MAX_HTTP_SERVICE_TOKEN_LENGTH);
        JwtCredentialCodec codec = new JwtCredentialCodec(profile,
                leaf.signer(material.iam().ca().trust(JwtSignerPolicy.service(identity.principal())),
                        Clock.systemUTC()),
                Clock.systemUTC());
        return codec.sign(JwtIssueRequest.service(identity, UUID.randomUUID().toString(), now, now,
                now.plusSeconds(30)));
    }

    private static JwtCredentialCodec signer(JwtCredentialProfile profile, TrustMaterial material) {
        JwtSignerPolicy policy = profile.kind() == JwtCredentialProfile.Kind.PRIMARY
                ? CredentialCertificates.iamPolicy()
                : CredentialCertificates.groupsPolicy();
        return new JwtCredentialCodec(profile, material.issued().signer(material.ca().trust(policy),
                Clock.systemUTC()), Clock.systemUTC());
    }

    private static HttpClient httpsClient(Path transportAnchor) throws Exception {
        List<X509Certificate> anchors = PkixCertificates.readPem(transportAnchor);
        KeyStore store = KeyStore.getInstance("PKCS12");
        store.load(null, null);
        int index = 0;
        for (X509Certificate certificate : anchors) {
            store.setCertificateEntry("ca-" + index, certificate);
            index++;
        }
        TrustManagerFactory factory = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
        factory.init(store);
        SSLContext ssl = SSLContext.getInstance("TLS");
        ssl.init(null, factory.getTrustManagers(), null);
        return HttpClient.newBuilder().sslContext(ssl).connectTimeout(Duration.ofSeconds(5)).build();
    }

    private static HttpResponse<String> send(HttpClient client, URI base, String method, String path,
            String authorization, String json, Map<String, String> extra) throws Exception {
        HttpRequest.Builder request = HttpRequest.newBuilder(base.resolve(path)).timeout(Duration.ofSeconds(20))
                .method(method, HttpRequest.BodyPublishers.ofString(json))
                .header("Content-Type", "application/json")
                .header(HttpHeaders.AUTHORIZATION, authorization);
        extra.forEach(request::header);
        return client.send(request.build(), HttpResponse.BodyHandlers.ofString());
    }

    private static HttpResponse<String> sendDuplicateDelegated(HttpClient client, URI base, String path,
            String authorization, String json, String delegated) throws Exception {
        HttpRequest request = HttpRequest.newBuilder(base.resolve(path)).timeout(Duration.ofSeconds(20))
                .method("POST", HttpRequest.BodyPublishers.ofString(json))
                .header("Content-Type", "application/json")
                .header(HttpHeaders.AUTHORIZATION, authorization)
                .header(DelegatedAuthorizationTransport.HEADER, delegated)
                .header(DelegatedAuthorizationTransport.HEADER, delegated)
                .build();
        return client.send(request, HttpResponse.BodyHandlers.ofString());
    }

    private static URI iamBase(IntegrationTestContext iam) {
        int port = ((ServletWebServerApplicationContext) iam.context()).getWebServer().getPort();
        return URI.create("https://localhost:" + port);
    }

    private static URI groupsBase(IntegrationTestContext groups) {
        int port = ((ServletWebServerApplicationContext) groups.context()).getWebServer().getPort();
        return URI.create("https://localhost:" + port);
    }

    private static LifecycleSnapshot ok(Result<LifecycleSnapshot, LifecycleFailure> result) {
        return result.fold(value -> value, failure -> {
            throw new AssertionError(failure);
        });
    }

    private static void resetObservations() {
        IAM_DISPATCHES.set(0);
        GROUPS_DISPATCHES.set(0);
        IAM_RECEIVER_HITS.set(0);
        GROUPS_RECEIVER_HITS.set(0);
        IAM_DELEGATED.set(null);
        GROUPS_DELEGATED.set(null);
        SNAPSHOTS.clear();
        NESTED_HOP.set(null);
    }

    private static void assertSnapshot(Class<?> entry, AuthenticationResult caller, String mediator,
            boolean forwardable) {
        AdmissionSnapshot snapshot = SNAPSHOTS.get(entry.getName());
        assertNotNull(snapshot, "missing admission snapshot for " + entry.getSimpleName());
        assertEquals(caller.userId(), snapshot.userId(), entry.getSimpleName());
        assertEquals(caller.sessionId(), snapshot.sessionId(), entry.getSimpleName());
        assertEquals(mediator, snapshot.mediator(), entry.getSimpleName());
        assertEquals(mediator, snapshot.service(), entry.getSimpleName());
        assertEquals(forwardable, snapshot.forwardable(), entry.getSimpleName());
    }

    private static String expiredIam(Material material, AuthenticationResult caller) {
        Instant now = Instant.now().truncatedTo(ChronoUnit.SECONDS);
        JwtCredentialProfile profile = new JwtCredentialProfile(
                "iam-access", IAM_ISSUER, "sw-iam-access+jwt", Set.of("sw-api-v1"),
                JwtCredentialProfile.Kind.PRIMARY, Set.of(), Duration.ofMinutes(5), Duration.ofSeconds(30), 8192);
        return signer(profile, material.iam()).sign(new JwtIssueRequest(caller.userId(),
                caller.sessionId().toString(), "expired-c11", now.minusSeconds(240), now.minusSeconds(240),
                now.minusSeconds(120), Optional.empty(), Map.of()));
    }

    private static String untrustedServiceToken(Material material) throws Exception {
        Instant notBefore = Instant.now().minus(Duration.ofDays(1));
        Instant notAfter = Instant.now().plus(Duration.ofDays(7));
        CredentialCertificates.Authority rogue = CredentialCertificates.credentialCa(notBefore, notAfter);
        CredentialCertificates.Issued leaf = CredentialCertificates.issue(rogue,
                JwtSignerName.service(FINANCE.principal(), FINANCE.deployment()), notBefore, notAfter);
        Instant now = Instant.now().truncatedTo(ChronoUnit.SECONDS);
        JwtCredentialProfile profile = new JwtCredentialProfile(
                "service", FINANCE.issuer(), ServiceCredentialVerifier.TOKEN_TYPE,
                Set.of(GroupMembershipVerificationProtocol.AUDIENCE),
                JwtCredentialProfile.Kind.SERVICE, Set.of(), Duration.ofSeconds(60), Duration.ofSeconds(5),
                ServiceCredentialVerifier.MAX_HTTP_SERVICE_TOKEN_LENGTH);
        JwtCredentialCodec codec = new JwtCredentialCodec(profile,
                leaf.signer(rogue.trust(JwtSignerPolicy.service(FINANCE.principal())), Clock.systemUTC()),
                Clock.systemUTC());
        return codec.sign(JwtIssueRequest.service(FINANCE, UUID.randomUUID().toString(), now, now, now.plusSeconds(30)));
    }

    private static OperationIngressDispatcher capturing(
            OperationIngressDispatcher delegate,
            ObjectProvider<IdentityContext> identity,
            ObjectProvider<ServicePrincipalContext> service,
            ObjectProvider<DirectUserCredentialSource> source,
            ObjectProvider<IdentityPort> identityPort) {
        return new OperationIngressDispatcher() {
            @Override
            public <S, R> R dispatch(Class<S> entryType, Function<S, R> action) {
                return delegate.dispatch(entryType, entry -> {
                    IdentityContext caller = identity.getObject();
                    ServicePrincipalContext principal = service.getIfAvailable();
                    DirectUserCredentialSource credentials = source.getIfAvailable();
                    SNAPSHOTS.put(entryType.getName(), new AdmissionSnapshot(
                            caller.userId().orElse(null),
                            caller.sessionId().orElse(null),
                            caller.mediator().map(ServiceIdentity::principal).orElse(""),
                            principal == null ? "" : principal.service().map(ServiceIdentity::principal).orElse(""),
                            credentials != null && credentials.directIamCredential().isPresent()));
                    if (GroupCurrentMembershipVerification.class.equals(entryType)
                            && caller.mediator().isPresent()) {
                        IdentityPort port = identityPort.getIfAvailable();
                        if (port != null) {
                            Result<VerifiedIdentity, IdentityVerificationFailure> nested = port.verifyCurrent();
                            NESTED_HOP.set(nested.fold(verified -> "success", failure -> failure.name()));
                        }
                    }
                    return action.apply(entry);
                });
            }
        };
    }

    private record AdmissionSnapshot(UUID userId, UUID sessionId, String mediator, String service,
            boolean forwardable) {
    }

    private record Material(TrustMaterial iam, TrustMaterial groups, Path keystore, Path transportAnchor,
            Path credentialAnchor, CredentialCertificates.Issued groupsLeaf, CredentialCertificates.Issued financeLeaf) {
    }

    @TestConfiguration(proxyBeanMethods = false)
    @EnableAutoConfiguration
    @Import({SharedInfrastructureConfiguration.class, IamClientConfiguration.class,
        IamRemoteIdentityPortConfiguration.class, GroupAuthorityConfiguration.class,
        ApiHttpSecurityConfiguration.class})
    static class GroupsRemoteHost {
    }

    @TestConfiguration(proxyBeanMethods = false)
    @EnableAutoConfiguration
    @Import({SharedInfrastructureConfiguration.class, IamClientConfiguration.class,
        GroupClientConfiguration.class, GroupRemoteAuthorizationPortConfiguration.class,
        FinanceConfiguration.class})
    static class FinanceRemoteHost {
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class IamCaptureWiring {
        @Bean
        Filter iamDelegatedHeaderCaptureFilter() {
            return capture(IamIdentityVerificationProtocol.PATH, IAM_DELEGATED, IAM_RECEIVER_HITS);
        }

        @Bean
        @Primary
        @RequestScope(proxyMode = ScopedProxyMode.INTERFACES)
        OperationIngressDispatcher capturingIngress(
                @Qualifier("httpOperationIngressDispatcher") OperationIngressDispatcher delegate,
                ObjectProvider<IdentityContext> identity,
                ObjectProvider<ServicePrincipalContext> service,
                ObjectProvider<DirectUserCredentialSource> source,
                ObjectProvider<IdentityPort> identityPort) {
            return capturing(delegate, identity, service, source, identityPort);
        }
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class GroupsRemoteWiring {
        @Bean
        IamCredentialEntrySecurityContribution iamCredentialEntrySecurityContribution() {
            return http -> http.csrf(csrf -> csrf.disable());
        }

        @Bean
        Filter groupsDelegatedHeaderCaptureFilter() {
            return capture(GroupMembershipVerificationProtocol.PATH, GROUPS_DELEGATED, GROUPS_RECEIVER_HITS);
        }

        @Bean
        @Primary
        @RequestScope(proxyMode = ScopedProxyMode.INTERFACES)
        OperationIngressDispatcher capturingIngress(
                @Qualifier("httpOperationIngressDispatcher") OperationIngressDispatcher delegate,
                ObjectProvider<IdentityContext> identity,
                ObjectProvider<ServicePrincipalContext> service,
                ObjectProvider<DirectUserCredentialSource> source,
                ObjectProvider<IdentityPort> identityPort) {
            return capturing(delegate, identity, service, source, identityPort);
        }

        @Bean(destroyMethod = "close")
        InterServiceHttpClient interServiceHttpClient(ObjectProvider<DirectUserCredentialSource> userCredentials) {
            return counting(DestinationHttpClients.create(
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
                    Clock.systemUTC()),
                    IAM_DISPATCHES);
        }
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class FinanceRemoteWiring {
        @Bean(destroyMethod = "close")
        InterServiceHttpClient interServiceHttpClient(ObjectProvider<DirectUserCredentialSource> userCredentials) {
            return counting(DestinationHttpClients.create(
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
                    Clock.systemUTC()),
                    GROUPS_DISPATCHES);
        }
    }

    private static Filter capture(String path, AtomicReference<String> delegated, AtomicInteger hits) {
        return new org.springframework.web.filter.OncePerRequestFilter() {
            @Override
            protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response,
                    FilterChain chain) throws ServletException, IOException {
                if (request.getRequestURI().contains(path)) {
                    hits.incrementAndGet();
                    delegated.set(request.getHeader(DelegatedAuthorizationTransport.HEADER));
                }
                chain.doFilter(request, response);
            }
        };
    }

    private static InterServiceHttpClient counting(InterServiceHttpClient delegate, AtomicInteger dispatches) {
        return new InterServiceHttpClient() {
            @Override
            public <T> Result<T, DestinationHttpFailure> execute(
                    DestinationId destination, DestinationCall call, Class<T> type) {
                dispatches.incrementAndGet();
                return delegate.execute(destination, call, type);
            }

            @Override
            public <T> Result<T, DestinationHttpFailure> execute(
                    DestinationId destination, DestinationCall call, ResponseContract<T> contract) {
                dispatches.incrementAndGet();
                return delegate.execute(destination, call, contract);
            }

            @Override
            public void close() {
                delegate.close();
            }
        };
    }
}

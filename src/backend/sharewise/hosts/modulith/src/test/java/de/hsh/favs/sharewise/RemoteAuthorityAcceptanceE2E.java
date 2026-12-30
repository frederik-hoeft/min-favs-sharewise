package de.hsh.favs.sharewise;

import static org.junit.jupiter.api.Assertions.assertEquals;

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
import de.hsh.favs.sharewise.shared.infra.di.OperationIngressDispatcher;
import de.hsh.favs.sharewise.shared.infra.http.DirectUserCredentialSource;
import de.hsh.favs.sharewise.shared.infra.http.InterServiceClient;
import de.hsh.favs.sharewise.shared.infra.http.InterServiceClientName;
import de.hsh.favs.sharewise.shared.infra.http.InterServiceHttpClient;
import de.hsh.favs.sharewise.shared.infra.security.JwtCredentialCodec;
import de.hsh.favs.sharewise.shared.infra.security.JwtCredentialProfile;
import de.hsh.favs.sharewise.shared.infra.security.JwtIssueRequest;
import de.hsh.favs.sharewise.shared.infra.security.JwtSignerName;
import de.hsh.favs.sharewise.shared.infra.security.JwtSignerPolicy;
import de.hsh.favs.sharewise.shared.infra.security.OpaqueCredential;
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
import de.hsh.favs.sharewise.testsupport.remote.RemoteAdmissionProbe;
import de.hsh.favs.sharewise.testsupport.remote.RemoteAuthorityMaterial;
import de.hsh.favs.sharewise.testsupport.remote.RemoteDestinationBinding;
import de.hsh.favs.sharewise.testsupport.security.CredentialCertificates;
import jakarta.servlet.Filter;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Path;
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
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.test.context.TestConfiguration;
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
    private static final FinancialRevision ZERO = new FinancialRevision(0);

    @TempDir Path directory;
    private final RemoteDestinationBinding iamDestination = new RemoteDestinationBinding(
            RemoteAuthorityMaterial.GROUPS, IamIdentityVerificationProtocol.DESTINATION,
            IamIdentityVerificationProtocol.AUDIENCE);
    private final RemoteDestinationBinding groupsDestination = new RemoteDestinationBinding(
            RemoteAuthorityMaterial.FINANCE, GroupMembershipVerificationProtocol.DESTINATION,
            GroupMembershipVerificationProtocol.AUDIENCE);
    private final RemoteAdmissionProbe iamProbe = new RemoteAdmissionProbe();
    private final RemoteAdmissionProbe groupsProbe = new RemoteAdmissionProbe();

    @Test
    void groupsReconcilesThroughIamAndFinanceArchivesThroughGroups() throws Exception {
        RemoteAuthorityMaterial material = RemoteAuthorityMaterial.both(directory);
        try (IntegrationTestContext iam = iamProvider(material);
             IntegrationTestContext groups = groupsConsumer(material, iam);
             IntegrationTestContext finance = financeConsumer(material, groups);
             HttpClient client = material.https().client()) {
            AuthenticationResult caller = register(iam, "c11-remote@example.test");
            String iamCompact = caller.accessToken().value();
            resetObservations();
            HttpResponse<String> created = send(client, groupsDestination.base(), "POST", "/api/groups/v1/groups",
                    "Bearer " + iamCompact, "{\"name\":\"C11 Trip\"}", Map.of());
            assertEquals(201, created.statusCode(), created.statusCode() + " " + created.body());
            assertEquals(1, iamDestination.dispatches());
            assertEquals(1, iamProbe.receiverHits());
            assertEquals("Bearer " + iamCompact, iamProbe.delegated());
            iamProbe.assertSnapshot(IamCurrentIdentityVerification.class, caller,
                    RemoteAuthorityMaterial.GROUPS.principal(), false);
            groupsProbe.assertSnapshot(GroupCreationService.class, caller, "", true);
            UUID group = UUID.fromString(JsonPath.read(created.body(), "$.id"));

            FinanceTestFixture.seedRoot(finance, group, FinancialGroupState.OPEN, 0);
            FinanceTestFixture.seedActor(finance,
                    new FinancialActor(group, caller.userId(), MembershipState.ACTIVE, 1));
            groupsDestination.resetDispatches();
            groupsProbe.resetReceiverHits();
            groupsProbe.clearNestedHop();
            LifecycleSnapshot archived = ok(archive(client, finance, groupsDestination.base(), group, caller));
            assertEquals(1, groupsDestination.dispatches());
            assertEquals(1, groupsProbe.receiverHits());
            assertEquals(2, iamDestination.dispatches());
            assertEquals(1, iamProbe.receiverHits());
            assertEquals("Bearer " + iamCompact, groupsProbe.delegated());
            groupsProbe.assertSnapshot(GroupCurrentMembershipVerification.class, caller,
                    RemoteAuthorityMaterial.FINANCE.principal(), false);
            assertEquals("UNAVAILABLE", groupsProbe.nestedHop());
            assertEquals(new LifecycleSnapshot(group, ZERO.next(), FinancialGroupState.ARCHIVED), archived);
            assertEquals(new FinancialGroup(group, FinancialGroupState.ARCHIVED, ZERO.next()),
                    FinanceTestFixture.root(finance, group).orElseThrow());
        }
    }

    @Test
    void eachReceiverRejectsWrongEvidenceAndRefusesASecondHop() throws Exception {
        RemoteAuthorityMaterial material = RemoteAuthorityMaterial.both(directory);
        try (IntegrationTestContext iam = iamProvider(material);
             IntegrationTestContext groups = groupsConsumer(material, iam);
             IntegrationTestContext finance = financeConsumer(material, groups);
             HttpClient client = material.https().client()) {
            AuthenticationResult caller = register(iam, "c11-negatives@example.test");
            String iamBearer = "Bearer " + caller.accessToken().value();
            resetObservations();
            HttpResponse<String> created = send(client, groupsDestination.base(), "POST", "/api/groups/v1/groups",
                    iamBearer, "{\"name\":\"C11 Isolation\"}", Map.of());
            assertEquals(201, created.statusCode(), created.statusCode() + " " + created.body());
            UUID group = UUID.fromString(JsonPath.read(created.body(), "$.id"));
            String membership = "{\"kind\":\"membership\",\"scope\":\"" + group + "\"}";
            String identity = "{\"kind\":\"identity\"}";
            String financeOnGroups = "Bearer " + serviceToken(material, RemoteAuthorityMaterial.FINANCE,
                    material.financeLeaf(), GroupMembershipVerificationProtocol.AUDIENCE);
            String groupsOnIam = "Bearer " + serviceToken(material, RemoteAuthorityMaterial.GROUPS,
                    material.groupsLeaf(), IamIdentityVerificationProtocol.AUDIENCE);
            int iamHitsAfterCreate = iamProbe.receiverHits();

            HttpResponse<String> admitted = send(client, groupsDestination.base(), "POST",
                    GroupMembershipVerificationProtocol.PATH, financeOnGroups, membership,
                    Map.of(DelegatedAuthorizationTransport.HEADER, iamBearer));
            assertEquals(200, admitted.statusCode(), admitted.body());
            assertEquals(caller.userId().toString(), JsonPath.read(admitted.body(), "$.userId"));
            assertEquals("ADMIN", JsonPath.read(admitted.body(), "$.role"));
            groupsProbe.assertSnapshot(GroupCurrentMembershipVerification.class, caller,
                    RemoteAuthorityMaterial.FINANCE.principal(), false);
            assertEquals("UNAVAILABLE", groupsProbe.nestedHop());
            assertEquals(iamHitsAfterCreate, iamProbe.receiverHits());

            HttpResponse<String> iamAdmitted = send(client, iamDestination.base(), "POST",
                    IamIdentityVerificationProtocol.PATH, groupsOnIam, identity,
                    Map.of(DelegatedAuthorizationTransport.HEADER, iamBearer));
            assertEquals(200, iamAdmitted.statusCode(), iamAdmitted.body());
            assertEquals(caller.userId().toString(), JsonPath.read(iamAdmitted.body(), "$.userId"));
            assertEquals(caller.sessionId().toString(), JsonPath.read(iamAdmitted.body(), "$.sessionId"));
            iamProbe.assertSnapshot(IamCurrentIdentityVerification.class, caller,
                    RemoteAuthorityMaterial.GROUPS.principal(), false);

            HttpResponse<String> delegatedCreate = send(client, groupsDestination.base(), "POST", "/api/groups/v1/groups",
                    financeOnGroups, "{\"name\":\"C11 Nested\"}",
                    Map.of(DelegatedAuthorizationTransport.HEADER, iamBearer));
            assertEquals(403, delegatedCreate.statusCode(), delegatedCreate.body());
            assertEquals("access_denied", JsonPath.read(delegatedCreate.body(), "$.code"));

            HttpResponse<String> expiredIam = send(client, groupsDestination.base(), "POST",
                    GroupMembershipVerificationProtocol.PATH, financeOnGroups, membership,
                    Map.of(DelegatedAuthorizationTransport.HEADER, "Bearer " + expiredIam(material, caller)));
            assertEquals(401, expiredIam.statusCode(), expiredIam.body());
            assertEquals("invalid_credential", JsonPath.read(expiredIam.body(), "$.code"));

            HttpResponse<String> duplicateHeaders = sendDuplicateDelegated(client, groupsDestination.base(),
                    GroupMembershipVerificationProtocol.PATH, financeOnGroups, membership, iamBearer);
            assertEquals(401, duplicateHeaders.statusCode(), duplicateHeaders.body());
            assertEquals("invalid_credential", JsonPath.read(duplicateHeaders.body(), "$.code"));

            HttpResponse<String> malformedDelegated = send(client, groupsDestination.base(), "POST",
                    GroupMembershipVerificationProtocol.PATH, financeOnGroups, membership,
                    Map.of(DelegatedAuthorizationTransport.HEADER, "Bearer not-a-jwt"));
            assertEquals(401, malformedDelegated.statusCode(), malformedDelegated.body());
            assertEquals("invalid_credential", JsonPath.read(malformedDelegated.body(), "$.code"));

            HttpResponse<String> untrustedService = send(client, groupsDestination.base(), "POST",
                    GroupMembershipVerificationProtocol.PATH, "Bearer " + untrustedServiceToken(material),
                    membership, Map.of(DelegatedAuthorizationTransport.HEADER, iamBearer));
            assertEquals(401, untrustedService.statusCode(), untrustedService.body());
            assertEquals("invalid_credential", JsonPath.read(untrustedService.body(), "$.code"));

            HttpResponse<String> iamServiceOnly = send(client, iamDestination.base(), "POST",
                    IamIdentityVerificationProtocol.PATH, groupsOnIam, identity, Map.of());
            assertEquals(403, iamServiceOnly.statusCode(), iamServiceOnly.body());
            assertEquals("access_denied", JsonPath.read(iamServiceOnly.body(), "$.code"));

            HttpResponse<String> wrongGroupsAudience = send(client, groupsDestination.base(), "POST",
                    GroupMembershipVerificationProtocol.PATH,
                    "Bearer " + serviceToken(material, RemoteAuthorityMaterial.FINANCE, material.financeLeaf(),
                            IamIdentityVerificationProtocol.AUDIENCE),
                    membership, Map.of(DelegatedAuthorizationTransport.HEADER, iamBearer));
            assertEquals(401, wrongGroupsAudience.statusCode(), wrongGroupsAudience.body());
            assertEquals("invalid_credential", JsonPath.read(wrongGroupsAudience.body(), "$.code"));

            HttpResponse<String> groupsPrincipalAtGroups = send(client, groupsDestination.base(), "POST",
                    GroupMembershipVerificationProtocol.PATH,
                    "Bearer " + serviceToken(material, RemoteAuthorityMaterial.GROUPS, material.groupsLeaf(),
                            GroupMembershipVerificationProtocol.AUDIENCE),
                    membership, Map.of(DelegatedAuthorizationTransport.HEADER, iamBearer));
            assertEquals(401, groupsPrincipalAtGroups.statusCode(), groupsPrincipalAtGroups.body());
            assertEquals("invalid_credential", JsonPath.read(groupsPrincipalAtGroups.body(), "$.code"));

            HttpResponse<String> serviceOnly = send(client, groupsDestination.base(), "POST",
                    GroupMembershipVerificationProtocol.PATH, financeOnGroups, membership, Map.of());
            assertEquals(403, serviceOnly.statusCode(), serviceOnly.body());
            assertEquals("access_denied", JsonPath.read(serviceOnly.body(), "$.code"));

            HttpResponse<String> financeAtIam = send(client, iamDestination.base(), "POST",
                    IamIdentityVerificationProtocol.PATH, financeOnGroups, identity,
                    Map.of(DelegatedAuthorizationTransport.HEADER, iamBearer));
            assertEquals(401, financeAtIam.statusCode(), financeAtIam.body());
            assertEquals("invalid_credential", JsonPath.read(financeAtIam.body(), "$.code"));

            HttpResponse<String> groupsAudienceAtIam = send(client, iamDestination.base(), "POST",
                    IamIdentityVerificationProtocol.PATH,
                    "Bearer " + serviceToken(material, RemoteAuthorityMaterial.GROUPS, material.groupsLeaf(),
                            GroupMembershipVerificationProtocol.AUDIENCE),
                    identity, Map.of(DelegatedAuthorizationTransport.HEADER, iamBearer));
            assertEquals(401, groupsAudienceAtIam.statusCode(), groupsAudienceAtIam.body());
            assertEquals("invalid_credential", JsonPath.read(groupsAudienceAtIam.body(), "$.code"));
        }
    }

    private IntegrationTestContext iamProvider(RemoteAuthorityMaterial material) {
        return IntegrationTestContext.startServlet(
                PostgresTestDatabase.ConnectionSettings.fromEnvironment(), database -> { },
                material.iamServletSettings(),
                Map.of("iamProbe", iamProbe),
                ShareWiseApplication.class, ProductionEntityScanConfiguration.class, IamCaptureWiring.class);
    }

    private IntegrationTestContext groupsConsumer(RemoteAuthorityMaterial material, IntegrationTestContext iam) {
        iamDestination.bind(iam, material.https().transportAnchor(), material.groupsLeaf(), material.iam().ca());
        Map<String, Object> settings = new HashMap<>(material.groupsServletSettings());
        return IntegrationTestContext.startServlet(
                PostgresTestDatabase.ConnectionSettings.fromEnvironment(), database -> { }, settings,
                Map.of("iamDestination", iamDestination, "groupsProbe", groupsProbe),
                GroupsRemoteHost.class, ProductionEntityScanConfiguration.class, GroupsRemoteWiring.class);
    }

    private IntegrationTestContext financeConsumer(RemoteAuthorityMaterial material, IntegrationTestContext groups) {
        groupsDestination.bind(groups, material.https().transportAnchor(), material.financeLeaf(), material.iam().ca());
        Map<String, Object> settings = new HashMap<>(RestrictedCompositionFixture.propertyMap(material.iam()));
        settings.putAll(RestrictedCompositionFixture.propertyMap(material.groups()));
        settings.put("sharewise.groups.attestation.trusted-primary-issuer", RemoteAuthorityMaterial.IAM_ISSUER);
        return IntegrationTestContext.start(
                PostgresTestDatabase.ConnectionSettings.fromEnvironment(), database -> { }, settings,
                Map.of("groupsDestination", groupsDestination),
                FinanceRemoteHost.class, ProductionEntityScanConfiguration.class, FinanceRemoteWiring.class);
    }

    private static AuthenticationResult register(IntegrationTestContext iam, String email) {
        return iam.context().getBean(OperationDispatcher.class).dispatch(RegistrationService.class,
                service -> service.register(RegistrationCommand.from(email, PASSWORD, "Test user",
                        PasswordPolicy.initial())))
                .fold(value -> value, failure -> {
                    throw new AssertionError(failure);
                });
    }

    private static Result<LifecycleSnapshot, LifecycleFailure> archive(HttpClient client,
            IntegrationTestContext finance, URI groupsBase, UUID groupId, AuthenticationResult caller)
            throws Exception {
        JwtCredentialCodec primaryCodec = finance.context().getBean("iamPrimaryJwtCredentialCodec",
                JwtCredentialCodec.class);
        SupplementaryCredentialVerifier verifier = finance.context().getBean(SupplementaryCredentialVerifier.class);
        String iamCompact = caller.accessToken().value();
        VerifiedJwtCredentialCandidate primary = primaryCodec.verify(iamCompact)
                .withMaterial(new OpaqueCredential(iamCompact));
        HttpResponse<String> issued = send(client, groupsBase, "POST",
                "/api/groups/v1/domain-principal/attestations", "Bearer " + iamCompact,
                "{\"kind\":\"membership\",\"scope\":\"" + groupId + "\"}", Map.of());
        assertEquals(200, issued.statusCode(), issued.body());
        String attestation = JsonPath.read(issued.body(), "$.attestation");
        VerifiedJwtCredentialCandidate admin = verifier.verify(attestation);
        return finance.context().getBean(OperationDispatcher.class).dispatch(inputs -> {
            inputs.add(VerifiedJwtCredentialCandidate.class, primary);
            inputs.add(SupplementaryCredentialInputs.class, new SupplementaryCredentialInputs(List.of(admin)));
        }, LifecycleService.class, service -> service.transition(
                new LifecycleCommand(groupId, "archived", Result.ok(ZERO))));
    }

    private static String serviceToken(RemoteAuthorityMaterial material, ServiceIdentity identity,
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

    private static LifecycleSnapshot ok(Result<LifecycleSnapshot, LifecycleFailure> result) {
        return result.fold(value -> value, failure -> {
            throw new AssertionError(failure);
        });
    }

    private void resetObservations() {
        iamDestination.resetDispatches();
        groupsDestination.resetDispatches();
        iamProbe.reset();
        groupsProbe.reset();
    }

    private static String expiredIam(RemoteAuthorityMaterial material, AuthenticationResult caller) {
        Instant now = Instant.now().truncatedTo(ChronoUnit.SECONDS);
        JwtCredentialProfile profile = new JwtCredentialProfile(
                "iam-access", RemoteAuthorityMaterial.IAM_ISSUER, "sw-iam-access+jwt", Set.of("sw-api-v1"),
                JwtCredentialProfile.Kind.PRIMARY, Set.of(), Duration.ofMinutes(5), Duration.ofSeconds(30), 8192);
        return signer(profile, material.iam()).sign(new JwtIssueRequest(caller.userId(),
                caller.sessionId().toString(), "expired-c11", now.minusSeconds(240), now.minusSeconds(240),
                now.minusSeconds(120), Optional.empty(), Map.of()));
    }

    private static String untrustedServiceToken(RemoteAuthorityMaterial material) throws Exception {
        Instant notBefore = Instant.now().minus(Duration.ofDays(1));
        Instant notAfter = Instant.now().plus(Duration.ofDays(7));
        CredentialCertificates.Authority rogue = CredentialCertificates.credentialCa(notBefore, notAfter);
        CredentialCertificates.Issued leaf = CredentialCertificates.issue(rogue,
                JwtSignerName.service(RemoteAuthorityMaterial.FINANCE.principal(),
                        RemoteAuthorityMaterial.FINANCE.deployment()), notBefore, notAfter);
        Instant now = Instant.now().truncatedTo(ChronoUnit.SECONDS);
        JwtCredentialProfile profile = new JwtCredentialProfile(
                "service", RemoteAuthorityMaterial.FINANCE.issuer(), ServiceCredentialVerifier.TOKEN_TYPE,
                Set.of(GroupMembershipVerificationProtocol.AUDIENCE),
                JwtCredentialProfile.Kind.SERVICE, Set.of(), Duration.ofSeconds(60), Duration.ofSeconds(5),
                ServiceCredentialVerifier.MAX_HTTP_SERVICE_TOKEN_LENGTH);
        JwtCredentialCodec codec = new JwtCredentialCodec(profile,
                leaf.signer(rogue.trust(JwtSignerPolicy.service(RemoteAuthorityMaterial.FINANCE.principal())),
                        Clock.systemUTC()),
                Clock.systemUTC());
        return codec.sign(JwtIssueRequest.service(RemoteAuthorityMaterial.FINANCE, UUID.randomUUID().toString(),
                now, now, now.plusSeconds(30)));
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
        Filter iamDelegatedHeaderCaptureFilter(RemoteAdmissionProbe iamProbe) {
            return iamProbe.captureFilter(IamIdentityVerificationProtocol.PATH);
        }

        @Bean
        @Primary
        @RequestScope(proxyMode = ScopedProxyMode.INTERFACES)
        OperationIngressDispatcher capturingIngress(
                @Qualifier("httpOperationIngressDispatcher") OperationIngressDispatcher delegate,
                ObjectProvider<IdentityContext> identity,
                ObjectProvider<ServicePrincipalContext> service,
                ObjectProvider<DirectUserCredentialSource> source,
                ObjectProvider<IdentityPort> identityPort,
                RemoteAdmissionProbe iamProbe) {
            return iamProbe.capturing(delegate, identity, service, source, identityPort);
        }
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class GroupsRemoteWiring {
        @Bean
        IamCredentialEntrySecurityContribution iamCredentialEntrySecurityContribution() {
            return http -> http.csrf(csrf -> csrf.disable());
        }

        @Bean
        Filter groupsDelegatedHeaderCaptureFilter(RemoteAdmissionProbe groupsProbe) {
            return groupsProbe.captureFilter(GroupMembershipVerificationProtocol.PATH);
        }

        @Bean
        @Primary
        @RequestScope(proxyMode = ScopedProxyMode.INTERFACES)
        OperationIngressDispatcher capturingIngress(
                @Qualifier("httpOperationIngressDispatcher") OperationIngressDispatcher delegate,
                ObjectProvider<IdentityContext> identity,
                ObjectProvider<ServicePrincipalContext> service,
                ObjectProvider<DirectUserCredentialSource> source,
                ObjectProvider<IdentityPort> identityPort,
                RemoteAdmissionProbe groupsProbe) {
            return groupsProbe.capturing(delegate, identity, service, source, identityPort);
        }

        @Bean(destroyMethod = "close")
        @InterServiceClient(InterServiceClientName.AUTHORITY)
        InterServiceHttpClient interServiceHttpClient(RemoteDestinationBinding iamDestination,
                ObjectProvider<DirectUserCredentialSource> userCredentials) {
            return iamDestination.openClient(userCredentials);
        }
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class FinanceRemoteWiring {
        @Bean(destroyMethod = "close")
        @InterServiceClient(InterServiceClientName.AUTHORITY)
        InterServiceHttpClient interServiceHttpClient(RemoteDestinationBinding groupsDestination,
                ObjectProvider<DirectUserCredentialSource> userCredentials) {
            return groupsDestination.openClient(userCredentials);
        }
    }
}

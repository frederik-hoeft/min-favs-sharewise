package de.hsh.favs.sharewise.identity.internal;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import de.hsh.favs.sharewise.ShareWiseApplication;
import de.hsh.favs.sharewise.identity.IdentityContext;
import de.hsh.favs.sharewise.shared.infra.claims.AdmittedCredentialMaterial;
import de.hsh.favs.sharewise.shared.infra.claims.AuthorizationContext;
import de.hsh.favs.sharewise.shared.infra.claims.AuthorizationCredential;
import de.hsh.favs.sharewise.shared.infra.claims.ClaimOrigin;
import de.hsh.favs.sharewise.shared.infra.claims.CredentialReference;
import de.hsh.favs.sharewise.shared.infra.di.OperationIngressDispatcher;
import de.hsh.favs.sharewise.shared.infra.health.ReadinessIndicator;
import de.hsh.favs.sharewise.shared.infra.security.JwtCredentialCodec;
import de.hsh.favs.sharewise.shared.infra.security.JwtCredentialProfile;
import de.hsh.favs.sharewise.shared.infra.security.JwtIssueRequest;
import de.hsh.favs.sharewise.shared.infra.security.JwtSignerPolicy;
import de.hsh.favs.sharewise.shared.infra.security.OpaqueCredential;
import de.hsh.favs.sharewise.shared.infra.security.ServiceIdentity;
import de.hsh.favs.sharewise.shared.infra.security.ServicePrincipalContext;
import de.hsh.favs.sharewise.groups.protocol.GroupMembershipVerificationProtocol;
import de.hsh.favs.sharewise.identity.protocol.IamIdentityVerificationProtocol;
import de.hsh.favs.sharewise.shared.infra.web.ApiAccess;
import de.hsh.favs.sharewise.shared.infra.web.AttestationTransport;
import de.hsh.favs.sharewise.shared.infra.web.DelegatedAuthorizationTransport;
import de.hsh.favs.sharewise.shared.test.ComponentTest;
import de.hsh.favs.sharewise.testsupport.configuration.DatabaseFreeContext;
import de.hsh.favs.sharewise.testsupport.groups.GroupAttestationTestKeys;
import de.hsh.favs.sharewise.testsupport.security.CredentialCertificates;
import de.hsh.favs.sharewise.testsupport.identity.TestAccessTokenConfiguration;
import de.hsh.favs.sharewise.testsupport.identity.TestAccessTokens;
import de.hsh.favs.sharewise.testsupport.identity.TestServiceTokenConfiguration;
import de.hsh.favs.sharewise.testsupport.identity.TestServiceTokens;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestComponent;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Scope;
import org.springframework.http.HttpHeaders;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * C4–C7 and C10: real ingress, correlated contexts, route policy and retained material.
 */
@ComponentTest
@SpringBootTest(classes = {ShareWiseApplication.class, BearerSourceAdmissionTests.Fixture.class}, properties = {
    DatabaseFreeContext.EXCLUDE_DATABASE_AUTOCONFIGURATION,
    "spring.main.lazy-initialization=true"
})
@AutoConfigureMockMvc
class BearerSourceAdmissionTests {

    private static final UUID ALICE = UUID.fromString("12345678-1234-4123-8123-1234567890ab");
    private static final UUID SESSION = UUID.fromString("12345678-1234-4123-8123-1234567890ac");
    private static final UUID GROUP = UUID.fromString("019ab800-0000-7000-8000-000000000301");

    @Autowired MockMvc mvc;
    @Autowired Effects effects;

    @MockitoBean(name = "dataSourceReadinessIndicator", enforceOverride = true)
    ReadinessIndicator dataSourceReadinessIndicator;

    @DynamicPropertySource
    static void groupAttestation(DynamicPropertyRegistry registry) {
        GroupAttestationTestKeys.settings().forEach((key, value) -> registry.add(key, () -> value));
    }

    @Test
    void sourcePermutationsAdmitDistinctModesAndRejectInvalidCombinations() throws Exception {
        String iam = TestAccessTokens.accessToken(ALICE, SESSION.toString());
        String service = TestServiceTokens.token(TestServiceTokens.groups());
        mvc.perform(get("/api/__test/admission/direct"))
            .andExpect(status().isUnauthorized())
            .andExpect(jsonPath("$.code").value("authentication_required"));
        mvc.perform(get("/api/__test/admission/anonymous"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.authenticated").value(false));
        mvc.perform(get("/api/__test/admission/direct").header(HttpHeaders.AUTHORIZATION, "Bearer " + iam))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.userId").value(ALICE.toString()))
            .andExpect(jsonPath("$.mediator").value(""))
            .andExpect(jsonPath("$.service").value(""));
        mvc.perform(get("/api/__test/admission/direct").header(HttpHeaders.AUTHORIZATION, "Bearer " + service))
            .andExpect(status().isForbidden())
            .andExpect(jsonPath("$.code").value("access_denied"));
        mvc.perform(get("/api/__test/admission/projection").header(HttpHeaders.AUTHORIZATION, "Bearer " + service))
            .andExpect(status().isForbidden());
        mvc.perform(get("/api/__test/admission/iam-identity").header(HttpHeaders.AUTHORIZATION, "Bearer " + service))
            .andExpect(status().isForbidden());
        mvc.perform(get("/api/__test/admission/iam-identity").header(HttpHeaders.AUTHORIZATION, "Bearer " + iam))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.mediator").value(""));
        mvc.perform(get("/api/__test/admission/iam-identity")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + TestServiceTokens.token(TestServiceTokens.groups(),
                    IamIdentityVerificationProtocol.AUDIENCE))
                .header(DelegatedAuthorizationTransport.HEADER, "Bearer " + iam))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.userId").value(ALICE.toString()))
            .andExpect(jsonPath("$.mediator").value(TestServiceTokens.GROUPS))
            .andExpect(jsonPath("$.service").value(TestServiceTokens.GROUPS));
        mvc.perform(get("/api/__test/admission/direct")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + service)
                .header(DelegatedAuthorizationTransport.HEADER, "Bearer " + iam))
            .andExpect(status().isForbidden());
        mvc.perform(get("/api/__test/admission/direct")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + iam)
                .header(DelegatedAuthorizationTransport.HEADER, "Bearer " + iam))
            .andExpect(status().isUnauthorized())
            .andExpect(jsonPath("$.code").value("invalid_credential"));
        mvc.perform(get("/api/__test/admission/direct")
                .header(DelegatedAuthorizationTransport.HEADER, "Bearer " + iam))
            .andExpect(status().isUnauthorized())
            .andExpect(jsonPath("$.code").value("invalid_credential"));
        mvc.perform(get("/api/__test/admission/direct")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + iam)
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + iam))
            .andExpect(status().isUnauthorized());
        mvc.perform(get("/api/__test/admission/anonymous").header(HttpHeaders.AUTHORIZATION, "Bearer " + service))
            .andExpect(status().isForbidden());
        mvc.perform(get("/api/__test/admission/delegated-without-audience")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + TestServiceTokens.token(TestServiceTokens.groups(),
                    IamIdentityVerificationProtocol.AUDIENCE))
                .header(DelegatedAuthorizationTransport.HEADER, "Bearer " + iam))
            .andExpect(status().isForbidden())
            .andExpect(jsonPath("$.code").value("access_denied"));
    }

    @Test
    void delegatedPresentationKeepsIamIssuanceMetadataAndIsolatesMaterial() throws Exception {
        String iam = TestAccessTokens.accessToken(ALICE, SESSION.toString());
        String service = TestServiceTokens.token(TestServiceTokens.groups(), IamIdentityVerificationProtocol.AUDIENCE);
        String first = mvc.perform(get("/api/__test/admission/iam-identity")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + service)
                .header(DelegatedAuthorizationTransport.HEADER, "Bearer " + iam))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.hasIamMaterial").value(true))
            .andExpect(jsonPath("$.hasServiceMaterial").value(true))
            .andExpect(jsonPath("$.iamToken").value(iam))
            .andReturn().getResponse().getContentAsString();
        mvc.perform(get("/api/__test/admission/direct").header(HttpHeaders.AUTHORIZATION, "Bearer " + iam))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.mediator").value(""))
            .andExpect(jsonPath("$.hasIamMaterial").value(true))
            .andExpect(jsonPath("$.hasServiceMaterial").value(false));
        mvc.perform(get("/api/__test/admission/iam-identity")
                .header(HttpHeaders.AUTHORIZATION, TestServiceTokens.bearer(TestServiceTokens.groups(),
                    IamIdentityVerificationProtocol.AUDIENCE))
                .header(DelegatedAuthorizationTransport.HEADER, "Bearer " + iam))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.iamToken").value(iam));
        assertFalse(first.contains("OpaqueCredential["));
    }

    @Test
    void serviceOnlyAttestationAndWrongPrincipalAreRejectedWithoutEffects() throws Exception {
        int before = effects.count.get();
        String iam = TestAccessTokens.accessToken(ALICE, SESSION.toString());
        String groups = TestServiceTokens.token(TestServiceTokens.groups());
        String finance = TestServiceTokens.token(TestServiceTokens.finance());
        String attestation = attestation(ALICE, SESSION);
        mvc.perform(get("/api/__test/admission/effect")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + groups)
                .header(AttestationTransport.HEADER, attestation))
            .andExpect(status().isUnauthorized())
            .andExpect(jsonPath("$.code").value("invalid_attestation"));
        mvc.perform(get("/api/__test/admission/projection").header(HttpHeaders.AUTHORIZATION, "Bearer " + groups))
            .andExpect(status().isForbidden());
        mvc.perform(get("/api/__test/admission/iam-identity")
                .header(HttpHeaders.AUTHORIZATION, TestServiceTokens.bearer(TestServiceTokens.finance(),
                    IamIdentityVerificationProtocol.AUDIENCE))
                .header(DelegatedAuthorizationTransport.HEADER, "Bearer " + iam))
            .andExpect(status().isForbidden());
        mvc.perform(get("/api/__test/admission/group-membership")
                .header(HttpHeaders.AUTHORIZATION, TestServiceTokens.bearer(TestServiceTokens.groups(),
                    GroupMembershipVerificationProtocol.AUDIENCE))
                .header(DelegatedAuthorizationTransport.HEADER, "Bearer " + iam))
            .andExpect(status().isForbidden());
        mvc.perform(get("/api/__test/admission/group-membership").header(HttpHeaders.AUTHORIZATION, "Bearer " + iam))
            .andExpect(status().isOk());
        mvc.perform(get("/api/__test/admission/group-membership")
                .header(HttpHeaders.AUTHORIZATION, TestServiceTokens.bearer(TestServiceTokens.finance(),
                    GroupMembershipVerificationProtocol.AUDIENCE))
                .header(DelegatedAuthorizationTransport.HEADER, "Bearer " + iam))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.mediator").value(TestServiceTokens.FINANCE));
        mvc.perform(get("/api/__test/admission/projection")
                .header(HttpHeaders.AUTHORIZATION, TestServiceTokens.bearer(TestServiceTokens.messagingGateway())))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.service").value(TestServiceTokens.MESSAGING_GATEWAY))
            .andExpect(jsonPath("$.authenticated").value(false));
        mvc.perform(get("/api/__test/admission/projection").header(HttpHeaders.AUTHORIZATION, "Bearer " + iam))
            .andExpect(status().isForbidden());
        mvc.perform(get("/api/__test/admission/projection"))
            .andExpect(status().isUnauthorized());
        mvc.perform(get("/api/__test/admission/effect").header(HttpHeaders.AUTHORIZATION, "Bearer " + iam))
            .andExpect(status().isOk());
        assertEquals(before + 1, effects.count.get());
    }

    @Test
    void samePrincipalWrongAudienceIsRefusedForDelegatedAndServiceCallers() throws Exception {
        String iam = TestAccessTokens.accessToken(ALICE, SESSION.toString());
        mvc.perform(get("/api/__test/admission/iam-identity")
                .header(HttpHeaders.AUTHORIZATION, TestServiceTokens.bearer(TestServiceTokens.groups(),
                    GroupMembershipVerificationProtocol.AUDIENCE))
                .header(DelegatedAuthorizationTransport.HEADER, "Bearer " + iam))
            .andExpect(status().isForbidden());
        mvc.perform(get("/api/__test/admission/group-membership")
                .header(HttpHeaders.AUTHORIZATION, TestServiceTokens.bearer(TestServiceTokens.finance(),
                    IamIdentityVerificationProtocol.AUDIENCE))
                .header(DelegatedAuthorizationTransport.HEADER, "Bearer " + iam))
            .andExpect(status().isForbidden());
        mvc.perform(get("/api/__test/admission/projection")
                .header(HttpHeaders.AUTHORIZATION, TestServiceTokens.bearer(
                    TestServiceTokens.messagingGateway(), IamIdentityVerificationProtocol.AUDIENCE)))
            .andExpect(status().isForbidden());
        mvc.perform(get("/api/__test/admission/projection")
                .header(HttpHeaders.AUTHORIZATION, TestServiceTokens.bearer(
                    TestServiceTokens.messagingGateway(), GroupMembershipVerificationProtocol.AUDIENCE)))
            .andExpect(status().isForbidden());
    }

    @Test
    void delegatedSupplementaryBindsToIamPrimaryAndRejectsMismatchedAttestation() throws Exception {
        String iam = TestAccessTokens.accessToken(ALICE, SESSION.toString());
        String service = TestServiceTokens.token(TestServiceTokens.groups(), IamIdentityVerificationProtocol.AUDIENCE);
        String matching = attestation(ALICE, SESSION);
        String mismatched = attestation(ALICE, UUID.fromString("12345678-1234-4123-8123-1234567890ad"));
        mvc.perform(get("/api/__test/admission/iam-identity")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + service)
                .header(DelegatedAuthorizationTransport.HEADER, "Bearer " + iam)
                .header(AttestationTransport.HEADER, matching))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.userId").value(ALICE.toString()))
            .andExpect(jsonPath("$.mediator").value(TestServiceTokens.GROUPS))
            .andExpect(jsonPath("$.attestationCount").value(1))
            .andExpect(jsonPath("$.attestationMediator").value(TestServiceTokens.GROUPS));
        mvc.perform(get("/api/__test/admission/iam-identity")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + service)
                .header(DelegatedAuthorizationTransport.HEADER, "Bearer " + iam)
                .header(AttestationTransport.HEADER, mismatched))
            .andExpect(status().isUnauthorized())
            .andExpect(jsonPath("$.code").value("invalid_attestation"));
    }

    @Test
    void delegatedCallAdmitsFourDistinctSupplementaryScopesAndRejectsFive() throws Exception {
        String iam = TestAccessTokens.accessToken(ALICE, SESSION.toString());
        String service = TestServiceTokens.token(TestServiceTokens.groups(), IamIdentityVerificationProtocol.AUDIENCE);
        UUID second = UUID.fromString("019ab800-0000-7000-8000-000000000302");
        UUID third = UUID.fromString("019ab800-0000-7000-8000-000000000303");
        UUID fourth = UUID.fromString("019ab800-0000-7000-8000-000000000304");
        UUID fifth = UUID.fromString("019ab800-0000-7000-8000-000000000305");
        String four = String.join(",",
            attestation(ALICE, SESSION, GROUP),
            attestation(ALICE, SESSION, second),
            attestation(ALICE, SESSION, third),
            attestation(ALICE, SESSION, fourth));
        mvc.perform(get("/api/__test/admission/iam-identity")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + service)
                .header(DelegatedAuthorizationTransport.HEADER, "Bearer " + iam)
                .header(AttestationTransport.HEADER, four))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.userId").value(ALICE.toString()))
            .andExpect(jsonPath("$.mediator").value(TestServiceTokens.GROUPS))
            .andExpect(jsonPath("$.attestationCount").value(4));
        mvc.perform(get("/api/__test/admission/iam-identity")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + service)
                .header(DelegatedAuthorizationTransport.HEADER, "Bearer " + iam)
                .header(AttestationTransport.HEADER, four + "," + attestation(ALICE, SESSION, fifth)))
            .andExpect(status().isUnauthorized())
            .andExpect(jsonPath("$.code").value("invalid_attestation"));
    }

    @Test
    void existingUserRoutesStayDirectOnlyAndRejectServiceAndDelegatedCallers() throws Exception {
        String iam = TestAccessTokens.accessToken(ALICE, SESSION.toString());
        String service = TestServiceTokens.token(TestServiceTokens.groups());
        UUID group = UUID.fromString("019ab800-0000-7000-8000-000000000401");
        mvc.perform(get("/api/groups/v1/groups").header(HttpHeaders.AUTHORIZATION, "Bearer " + service))
            .andExpect(status().isForbidden())
            .andExpect(jsonPath("$.code").value("access_denied"));
        mvc.perform(get("/api/groups/v1/groups")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + service)
                .header(DelegatedAuthorizationTransport.HEADER, "Bearer " + iam))
            .andExpect(status().isForbidden());
        mvc.perform(get("/api/finance/v1/groups/{groupId}/expenses", group)
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + service))
            .andExpect(status().isForbidden());
        mvc.perform(get("/api/finance/v1/groups/{groupId}/expenses", group)
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + service)
                .header(DelegatedAuthorizationTransport.HEADER, "Bearer " + iam))
            .andExpect(status().isForbidden());
        mvc.perform(get("/api/__test/admission/effect")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + service)
                .header(DelegatedAuthorizationTransport.HEADER, "Bearer " + iam))
            .andExpect(status().isForbidden());
    }

    @Test
    void serviceAndDelegatedTokensAreRejectedAtProfileSizeLimits() throws Exception {
        String service = TestServiceTokens.token(TestServiceTokens.groups());
        String oversizedService = oversizedCompact(service, 4097);
        String oversizedIam = oversizedCompact(TestAccessTokens.accessToken(ALICE, SESSION.toString()), 8193);
        assertTrue(oversizedService.length() > 4096);
        assertTrue(oversizedIam.length() > 8192);
        mvc.perform(get("/api/__test/admission/projection").header(HttpHeaders.AUTHORIZATION, "Bearer " + oversizedService))
            .andExpect(status().isUnauthorized())
            .andExpect(jsonPath("$.code").value("invalid_credential"));
        mvc.perform(get("/api/__test/admission/iam-identity")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + service)
                .header(DelegatedAuthorizationTransport.HEADER, "Bearer " + oversizedIam))
            .andExpect(status().isUnauthorized())
            .andExpect(jsonPath("$.code").value("invalid_credential"));
    }

    private static String attestation(UUID user, UUID session) {
        return attestation(user, session, GROUP);
    }

    private static String attestation(UUID user, UUID session, UUID group) {
        JwtCredentialProfile profile = new JwtCredentialProfile(
            "groups-membership", GroupAttestationTestKeys.ISSUER, "sw-groups-membership+jwt", Set.of("sw-api-v1"),
            JwtCredentialProfile.Kind.SUBORDINATE, Set.of(TestAccessTokens.PROFILE.id()), Duration.ofSeconds(120),
            Duration.ofSeconds(15), 4096);
        JwtCredentialCodec codec = new JwtCredentialCodec(profile, GroupAttestationTestKeys.ISSUED.signer(
            GroupAttestationTestKeys.CA.trust(CredentialCertificates.groupsPolicy()),
            Clock.systemUTC()), Clock.systemUTC());
        Instant now = Instant.now().minusSeconds(1);
        return codec.sign(new JwtIssueRequest(user, session.toString(), UUID.randomUUID().toString(), now, now,
            now.plusSeconds(120), Optional.of(TestAccessTokens.PROFILE.issuer()),
            Map.of("group_id", group.toString(), "role", "MEMBER")));
    }

    private static String oversizedCompact(String token, int minimumLength) {
        int dot = token.indexOf('.');
        int second = token.indexOf('.', dot + 1);
        String pad = "A".repeat(Math.max(0, minimumLength - token.length()));
        return token.substring(0, second) + pad + token.substring(second);
    }

    static final class Effects {
        final AtomicInteger count = new AtomicInteger();
    }

    @TestComponent
    @RestController
    static final class ProbeController {
        private final OperationIngressDispatcher ingress;
        private final Effects effects;

        ProbeController(OperationIngressDispatcher ingress, Effects effects) {
            this.ingress = ingress;
            this.effects = effects;
        }

        @ApiAccess
        @GetMapping("/api/__test/admission/direct")
        Map<String, Object> direct() {
            return ingress.dispatch(AdmissionProbe.class, AdmissionProbe::snapshot);
        }

        @ApiAccess(ApiAccess.Mode.ANONYMOUS)
        @GetMapping("/api/__test/admission/anonymous")
        Map<String, Object> anonymous() {
            return ingress.dispatch(AdmissionProbe.class, AdmissionProbe::snapshot);
        }

        @ApiAccess(value = ApiAccess.Mode.AUTHENTICATED_IAM, also = ApiAccess.Mode.DELEGATED, principals = "groups")
        @GetMapping("/api/__test/admission/delegated-without-audience")
        Map<String, Object> delegatedWithoutAudience() {
            return ingress.dispatch(AdmissionProbe.class, AdmissionProbe::snapshot);
        }

        @ApiAccess(value = ApiAccess.Mode.AUTHENTICATED_IAM, also = ApiAccess.Mode.DELEGATED, principals = "groups",
                audience = IamIdentityVerificationProtocol.AUDIENCE)
        @GetMapping("/api/__test/admission/iam-identity")
        Map<String, Object> iamIdentity() {
            return ingress.dispatch(AdmissionProbe.class, AdmissionProbe::snapshot);
        }

        @ApiAccess(value = ApiAccess.Mode.AUTHENTICATED_IAM, also = ApiAccess.Mode.DELEGATED, principals = "finance",
                audience = GroupMembershipVerificationProtocol.AUDIENCE)
        @GetMapping("/api/__test/admission/group-membership")
        Map<String, Object> groupMembership() {
            return ingress.dispatch(AdmissionProbe.class, AdmissionProbe::snapshot);
        }

        @ApiAccess(value = ApiAccess.Mode.SERVICE, principals = "finance-messaging-gateway",
                audience = TestServiceTokens.API_AUDIENCE)
        @GetMapping("/api/__test/admission/projection")
        Map<String, Object> projection() {
            return ingress.dispatch(AdmissionProbe.class, AdmissionProbe::snapshot);
        }

        @ApiAccess
        @GetMapping("/api/__test/admission/effect")
        Map<String, Object> effect() {
            effects.count.incrementAndGet();
            return ingress.dispatch(AdmissionProbe.class, AdmissionProbe::snapshot);
        }
    }

    static final class AdmissionProbe {
        private final IdentityContext identity;
        private final ServicePrincipalContext service;
        private final AuthorizationContext authorization;
        private final AdmittedCredentialMaterial material;

        AdmissionProbe(IdentityContext identity, ServicePrincipalContext service, AuthorizationContext authorization,
                AdmittedCredentialMaterial material) {
            this.identity = identity;
            this.service = service;
            this.authorization = authorization;
            this.material = material;
        }

        Map<String, Object> snapshot() {
            Optional<ClaimOrigin> iamOrigin = authorization.credentialsFrom(TestAccessTokens.PROFILE.issuer(),
                TestAccessTokens.PROFILE.name()).stream().map(credential -> credential.origin()).findFirst();
            Optional<ClaimOrigin> serviceOrigin = authorization.credentials().stream()
                .map(credential -> credential.origin())
                .filter(origin -> origin.issuer().startsWith(ServiceIdentity.ISSUER_PREFIX))
                .findFirst();
            List<AuthorizationCredential> attestations =
                authorization.credentialsFrom(GroupAttestationTestKeys.ISSUER, "groups-membership");
            String iamToken = iamOrigin.flatMap(material::find).map(OpaqueCredential::compact).orElse("");
            boolean hasIamMaterial = iamOrigin.flatMap(material::find).isPresent();
            boolean hasServiceMaterial = serviceOrigin.flatMap(material::find).isPresent();
            if (iamOrigin.isPresent() && iamOrigin.get().credentialId().isPresent()) {
                Optional<OpaqueCredential> byRef = material.find(CredentialReference.of(iamOrigin.get()));
                assertEquals(hasIamMaterial, byRef.isPresent());
                byRef.ifPresent(value -> assertEquals(iamToken, value.compact()));
                assertEquals("OpaqueCredential", byRef.map(Object::toString).orElse("OpaqueCredential"));
            }
            LinkedHashMap<String, Object> snapshot = new LinkedHashMap<>();
            snapshot.put("authenticated", identity.isAuthenticated());
            snapshot.put("userId", identity.userId().map(UUID::toString).orElse(""));
            snapshot.put("sessionId", identity.sessionId().map(UUID::toString).orElse(""));
            snapshot.put("mediator", identity.mediator().map(ServiceIdentity::principal).orElse(""));
            snapshot.put("service", service.service().map(ServiceIdentity::principal).orElse(""));
            snapshot.put("credentials", authorization.credentials().size());
            snapshot.put("hasIamMaterial", hasIamMaterial);
            snapshot.put("hasServiceMaterial", hasServiceMaterial);
            snapshot.put("iamToken", iamToken);
            snapshot.put("attestationCount", attestations.size());
            snapshot.put("attestationMediator", attestations.isEmpty() ? ""
                : attestations.getFirst().origin().mediator().map(ServiceIdentity::principal).orElse(""));
            return snapshot;
        }
    }

    @TestConfiguration(proxyBeanMethods = false)
    @Import({TestAccessTokenConfiguration.class, TestServiceTokenConfiguration.class})
    static class Fixture {
        @Bean
        Effects effects() {
            return new Effects();
        }

        @Bean
        ProbeController admissionProbeController(OperationIngressDispatcher ingress, Effects effects) {
            return new ProbeController(ingress, effects);
        }

        @Bean
        @Scope("operation")
        AdmissionProbe admissionProbe(IdentityContext identity, ServicePrincipalContext service,
                AuthorizationContext authorization, AdmittedCredentialMaterial material) {
            return new AdmissionProbe(identity, service, authorization, material);
        }
    }
}

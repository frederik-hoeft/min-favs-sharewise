package de.hsh.favs.sharewise.finance.internal.events;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import com.jayway.jsonpath.JsonPath;
import de.hsh.favs.sharewise.ShareWiseApplication;
import de.hsh.favs.sharewise.finance.internal.projection.ActivationOutcome;
import de.hsh.favs.sharewise.finance.internal.projection.FinanceProjectionService;
import de.hsh.favs.sharewise.groups.protocol.GroupMembershipVerificationProtocol;
import de.hsh.favs.sharewise.shared.infra.di.OperationIngressDispatcher;
import de.hsh.favs.sharewise.shared.infra.security.JwtCredentialCodec;
import de.hsh.favs.sharewise.shared.infra.security.JwtCredentialProfile;
import de.hsh.favs.sharewise.shared.infra.security.JwtIssueRequest;
import de.hsh.favs.sharewise.shared.infra.security.JwtSignerName;
import de.hsh.favs.sharewise.shared.infra.security.JwtSignerPolicy;
import de.hsh.favs.sharewise.shared.infra.security.ServiceCredentialVerifier;
import de.hsh.favs.sharewise.shared.infra.security.ServiceIdentity;
import de.hsh.favs.sharewise.shared.test.ComponentTest;
import de.hsh.favs.sharewise.testsupport.configuration.DatabaseFreeContext;
import de.hsh.favs.sharewise.testsupport.identity.TestAccessTokenConfiguration;
import de.hsh.favs.sharewise.testsupport.security.CredentialCertificates;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

/**
 * Projection admission under the production {@code sharewise.service.inbound.*} verifier as a
 * broker-backed modulith configures it: one audience, one principal and the Credential Signing CA
 * (P93C-T13). Evidence for any other audience or principal has no registered profile there and is an
 * invalid credential, unlike on a host that verifies several profiles.
 */
@ComponentTest
@SpringBootTest(classes = ShareWiseApplication.class, properties = {
    DatabaseFreeContext.EXCLUDE_DATABASE_AUTOCONFIGURATION,
    "spring.main.lazy-initialization=true",
    "sharewise.service.inbound.enabled=true",
    "sharewise.service.inbound.audience=urn:sharewise:api:finance",
    "sharewise.service.inbound.principals=finance-messaging-gateway"
})
@AutoConfigureMockMvc
@Import(TestAccessTokenConfiguration.class)
class GroupProjectionInboundTrustTests {

    private static final ServiceIdentity GATEWAY =
        new ServiceIdentity("finance-messaging-gateway", "finance-messaging-gateway-main");
    private static final ServiceIdentity FINANCE = new ServiceIdentity("finance", "finance-shard-0");
    private static final UUID GROUP = UUID.fromString("018f8706-7b6e-7acc-9061-c3e78a1be410");
    private static final Instant NOT_BEFORE = Instant.now().minus(Duration.ofDays(1));
    private static final Instant NOT_AFTER = Instant.now().plus(Duration.ofDays(1));
    private static final CredentialCertificates.Authority CA =
        CredentialCertificates.credentialCa(NOT_BEFORE, NOT_AFTER);

    @TempDir static Path directory;

    @Autowired MockMvc mvc;
    @MockitoBean(name = "httpOperationIngressDispatcher", enforceOverride = true)
    OperationIngressDispatcher ingress;

    @DynamicPropertySource
    static void trust(DynamicPropertyRegistry properties) {
        Path anchor = CredentialCertificates.writePem(directory, "credential-ca.pem", CA.pem());
        properties.add("sharewise.service.inbound.trust-anchor-file", anchor::toString);
    }

    @Test
    void theGatewayIsAdmittedForTheFinanceAudience() throws Exception {
        when(ingress.dispatch(eq(FinanceProjectionService.class), any())).thenReturn(ActivationOutcome.ACTIVATED);

        MockHttpServletResponse response = deliver(token(CA, GATEWAY, FinanceProjectionProtocol.AUDIENCE));

        assertEquals(200, response.getStatus(), response.getContentAsString());
    }

    @Test
    void unconfiguredProfilesAndForeignSignersAreInvalidCredentials() throws Exception {
        CredentialCertificates.Authority foreign = CredentialCertificates.credentialCa(NOT_BEFORE, NOT_AFTER);
        for (String token : Set.of(
                token(CA, GATEWAY, GroupMembershipVerificationProtocol.AUDIENCE),
                token(CA, FINANCE, FinanceProjectionProtocol.AUDIENCE),
                token(foreign, GATEWAY, FinanceProjectionProtocol.AUDIENCE))) {
            MockHttpServletResponse response = deliver(token);

            assertEquals(401, response.getStatus(), response.getContentAsString());
            assertEquals("invalid_credential", JsonPath.read(response.getContentAsString(), "$.code"));
        }
        verifyNoInteractions(ingress);
    }

    private MockHttpServletResponse deliver(String token) throws Exception {
        return mvc.perform(post(GroupFactBodies.path(GROUP, FinanceProjectionProtocol.GROUP_CREATED))
            .header(HttpHeaders.AUTHORIZATION, "Bearer " + token).contentType(MediaType.APPLICATION_JSON)
            .content(GroupFactBodies.created(UUID.randomUUID(), GROUP))).andReturn().getResponse();
    }

    private static String token(CredentialCertificates.Authority ca, ServiceIdentity identity, String audience) {
        JwtSignerPolicy policy = JwtSignerPolicy.service(identity.principal());
        CredentialCertificates.Issued leaf = CredentialCertificates.issue(ca,
            JwtSignerName.service(identity.principal(), identity.deployment()), NOT_BEFORE, NOT_AFTER);
        JwtCredentialProfile profile = new JwtCredentialProfile("service",
            ServiceIdentity.ISSUER_PREFIX + identity.principal(), ServiceCredentialVerifier.TOKEN_TYPE,
            Set.of(audience), JwtCredentialProfile.Kind.SERVICE, Set.of(), Duration.ofSeconds(60),
            Duration.ofSeconds(5), ServiceCredentialVerifier.MAX_HTTP_SERVICE_TOKEN_LENGTH);
        Instant now = Instant.now();
        return new JwtCredentialCodec(profile, leaf.signer(ca.trust(policy), Clock.systemUTC()), Clock.systemUTC())
            .sign(JwtIssueRequest.service(identity, UUID.randomUUID().toString(), now.minusSeconds(1),
                now.minusSeconds(1), now.plusSeconds(50)));
    }
}

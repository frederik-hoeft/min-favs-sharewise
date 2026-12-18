package de.hsh.favs.sharewise.identity.internal;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import de.hsh.favs.sharewise.identity.IdentityContext;
import de.hsh.favs.sharewise.identity.IdentityPort;
import de.hsh.favs.sharewise.identity.composition.IamClientConfiguration;
import de.hsh.favs.sharewise.identity.internal.web.IamBearerIngressFilter;
import de.hsh.favs.sharewise.identity.transport.IamApiSecurityContribution;
import de.hsh.favs.sharewise.shared.infra.claims.internal.AuthorizationConfiguration;
import de.hsh.favs.sharewise.shared.infra.di.OperationDispatcher;
import de.hsh.favs.sharewise.shared.infra.security.Es256JwtSignatureService;
import de.hsh.favs.sharewise.shared.infra.security.JwtCredentialCodec;
import de.hsh.favs.sharewise.shared.infra.security.JwtCredentialException;
import de.hsh.favs.sharewise.shared.infra.security.JwtCredentialProfile;
import de.hsh.favs.sharewise.shared.infra.security.JwtEcKey;
import de.hsh.favs.sharewise.shared.infra.security.JwtIssueRequest;
import de.hsh.favs.sharewise.shared.infra.security.VerifiedJwtCredentialCandidate;
import de.hsh.favs.sharewise.shared.infra.web.HttpProblemWriter;
import de.hsh.favs.sharewise.testsupport.configuration.OperationScopeTestComponents;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.spec.ECGenParameterSpec;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.web.csrf.CsrfTokenRepository;
import tools.jackson.databind.json.JsonMapper;

/** Real IAM client composition on a classpath without IAM authority, persistence or a signer. */
class IamClientCompositionTests {

    private static final UUID USER = UUID.fromString("40000000-4000-7000-8000-000000000001");
    private static final UUID SESSION = UUID.fromString("40000000-4000-7000-8000-000000000002");
    private static final String ISSUER = "https://iam.example.test";

    @TempDir Path directory;

    @Test
    void publicTrustAdmitsVerifiedEvidenceToIndependentOperationScopes() throws Exception {
        KeyPair pair = keys();
        runner(pair).run(context -> {
            assertNull(context.getStartupFailure());
            assertThrows(ClassNotFoundException.class, () -> Class.forName(
                "de.hsh.favs.sharewise.identity.internal.auth.RegistrationService"));
            assertThrows(ClassNotFoundException.class, () -> Class.forName(
                "de.hsh.favs.sharewise.identity.internal.web.IamCredentialEntryFilter"));
            assertTrue(context.getBeanNamesForType(DataSource.class).length == 0);
            assertTrue(context.getBeanNamesForType(IdentityPort.class).length == 0);
            assertTrue(context.getBeanNamesForType(CsrfTokenRepository.class).length == 0);
            assertNotNull(context.getBean(IamApiSecurityContribution.class));

            JwtCredentialCodec codec = context.getBean("iamPrimaryJwtCredentialCodec", JwtCredentialCodec.class);
            IamCredentialVerifier verifier = context.getBean(IamCredentialVerifier.class);
            OperationDispatcher dispatcher = context.getBean(OperationDispatcher.class);
            Instant now = Instant.now().truncatedTo(java.time.temporal.ChronoUnit.SECONDS);
            JwtIssueRequest request = request(SESSION.toString(), now);
            JwtCredentialCodec issuer = signing(codec.profile(), pair);
            assertThrows(IllegalStateException.class, () -> codec.sign(request));
            VerifiedJwtCredentialCandidate candidate = verifier.verify(issuer.sign(request));
            dispatcher.dispatch(inputs -> inputs.add(VerifiedJwtCredentialCandidate.class, candidate),
                IdentityContext.class, identity -> {
                    assertEquals(USER, identity.requireUserId());
                    assertEquals(SESSION, identity.requireSessionId());
                    return null;
                });
            assertFalse(dispatcher.dispatch(IdentityContext.class, IdentityContext::isAuthenticated));

            // Primary HTTP ingress provides the same candidate and rejects invalid supplied credentials.
            IamBearerIngressFilter filter = new IamBearerIngressFilter(verifier, context.getBean(HttpProblemWriter.class));
            MockHttpServletRequest valid = new MockHttpServletRequest("GET", "/api/test/identity");
            valid.addHeader("Authorization", "Bearer " + issuer.sign(request));
            MockHttpServletResponse response = new MockHttpServletResponse();
            filter.doFilter(valid, response, (incoming, outgoing) ->
                assertTrue(context.getBean(IamApiSecurityContribution.class).hasVerifiedIdentity(valid)));
            assertEquals(200, response.getStatus());
            assertNull(valid.getAttribute(IamBearerIngressFilter.VERIFIED_INGRESS_ATTRIBUTE));

            MockHttpServletRequest invalid = new MockHttpServletRequest("GET", "/api/test/identity");
            invalid.addHeader("Authorization", "Bearer invalid");
            MockHttpServletResponse denied = new MockHttpServletResponse();
            filter.doFilter(invalid, denied, (incoming, outgoing) -> { throw new AssertionError("invalid ingress admitted"); });
            assertEquals(401, denied.getStatus());
            assertEquals("Bearer", denied.getHeader("WWW-Authenticate"));
        });
    }

    @Test
    void incorrectProfileSessionExpiryAndSignatureAreRejected() throws Exception {
        KeyPair pair = keys();
        KeyPair untrusted = keys();
        runner(pair).run(context -> {
            assertNull(context.getStartupFailure());
            IamCredentialVerifier verifier = context.getBean(IamCredentialVerifier.class);
            JwtCredentialProfile profile = verifier.requireCodec().profile();
            JwtCredentialCodec issuer = signing(profile, pair);
            Instant now = Instant.now().truncatedTo(java.time.temporal.ChronoUnit.SECONDS);
            JwtCredentialProfile wrong = new JwtCredentialProfile(profile.name(), "https://wrong.example.test",
                profile.tokenType(), profile.audiences(), JwtCredentialProfile.Kind.PRIMARY, Set.of(),
                profile.maximumLifetime(), Duration.ofSeconds(30), 4096);
            assertThrows(JwtCredentialException.class,
                () -> verifier.verify(signing(wrong, pair).sign(request(SESSION.toString(), now))));
            assertThrows(JwtCredentialException.class,
                () -> verifier.verify(issuer.sign(request("not-a-session-uuid", now))));
            assertThrows(JwtCredentialException.class,
                () -> verifier.verify(issuer.sign(request(SESSION.toString(), now.minusSeconds(600)))));
            assertThrows(JwtCredentialException.class,
                () -> verifier.verify(signing(profile, untrusted).sign(request(SESSION.toString(), now))));
        });
    }

    @Test
    void enabledClientWithoutTrustedPublicKeysFailsStartup() {
        new ApplicationContextRunner().withUserConfiguration(IamClientConfiguration.class, Fixture.class)
            .withPropertyValues("sharewise.iam.auth.enabled=true", "sharewise.iam.auth.issuer=" + ISSUER,
                "sharewise.iam.auth.audience=sw-api-v1")
            .run(context -> assertNotNull(context.getStartupFailure()));
    }

    private ApplicationContextRunner runner(KeyPair pair) throws Exception {
        Path publicKey = directory.resolve("public.pem");
        Files.writeString(publicKey, "-----BEGIN PUBLIC KEY-----\n"
            + Base64.getMimeEncoder(64, new byte[]{'\n'}).encodeToString(pair.getPublic().getEncoded())
            + "\n-----END PUBLIC KEY-----\n");
        return new ApplicationContextRunner().withUserConfiguration(IamClientConfiguration.class,
                OperationScopeTestComponents.class, AuthorizationConfiguration.class, Fixture.class)
            .withPropertyValues("sharewise.iam.auth.enabled=true", "sharewise.iam.auth.issuer=" + ISSUER,
                "sharewise.iam.auth.audience=sw-api-v1", "sharewise.iam.auth.keys[0].id=test",
                "sharewise.iam.auth.keys[0].public-key-file=" + publicKey);
    }

    private static KeyPair keys() throws Exception {
        KeyPairGenerator generator = KeyPairGenerator.getInstance("EC");
        generator.initialize(new ECGenParameterSpec("secp256r1"));
        return generator.generateKeyPair();
    }

    private static JwtCredentialCodec signing(JwtCredentialProfile profile, KeyPair pair) {
        return new JwtCredentialCodec(profile, new Es256JwtSignatureService(
            List.of(JwtEcKey.signing("test", pair)), Optional.of("test")), Clock.systemUTC());
    }

    private static JwtIssueRequest request(String session, Instant issuedAt) {
        return new JwtIssueRequest(USER, session, "test-credential", issuedAt, issuedAt, issuedAt.plusSeconds(60),
            Optional.empty(), Map.of());
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class Fixture {
        @Bean HttpProblemWriter problems() { return new HttpProblemWriter(JsonMapper.builder().build()); }
    }
}

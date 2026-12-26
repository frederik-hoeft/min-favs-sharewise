package de.hsh.favs.sharewise.identity.internal.auth;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import de.hsh.favs.sharewise.identity.internal.IamClockConfiguration;
import de.hsh.favs.sharewise.identity.internal.auth.credential.CredentialEncoder;
import de.hsh.favs.sharewise.identity.internal.auth.token.AccessTokenIssuer;
import de.hsh.favs.sharewise.shared.infra.security.JwtCredentialCodec;
import de.hsh.favs.sharewise.shared.infra.security.JwtSignerName;
import de.hsh.favs.sharewise.testsupport.security.CredentialCertificates;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

/** Fail-closed production configuration: no generated test token or untrusted default keys. */
class IamAuthenticationConfigurationTests {
    @TempDir Path directory;

    @Test
    void omittedEnableFlagExposesNeitherProductionIssuerNorEncoder() {
        new ApplicationContextRunner().withUserConfiguration(IamAuthenticationConfiguration.class)
                .run(context -> {
                    assertNull(context.getStartupFailure());
                    assertFalse(context.containsBean("iamPrimaryJwtCredentialCodec"));
                    assertFalse(context.containsBean("iamCredentialEncoder"));
                    assertFalse(context.containsBean("iamRegistrationService"));
                });
    }

    @Test
    void authorityClockIsAvailableWithoutIssuanceAndDoesNotCompeteWithDefaultClock() {
        Clock other = Clock.fixed(Instant.EPOCH, ZoneOffset.UTC);
        new ApplicationContextRunner().withUserConfiguration(IamClockConfiguration.class, IamAuthenticationConfiguration.class)
                .withBean("otherClock", Clock.class, () -> other)
                .run(context -> {
                    assertNull(context.getStartupFailure());
                    assertNotNull(context.getBean("iamClock", Clock.class));
                    assertFalse(context.containsBean("iamPrimaryJwtCredentialCodec"));
                    assertEquals(other, context.getBeanProvider(Clock.class).getIfAvailable());
                });
    }

    @Test
    void enabledWithoutTrustedKeysCannotStart() {
        new ApplicationContextRunner().withUserConfiguration(IamAuthenticationConfiguration.class)
                .withPropertyValues("sharewise.iam.auth.enabled=true")
                .run(context -> assertNotNull(context.getStartupFailure()));
    }

    @Test
    void configuredPrimaryProfileSharesTrustBetweenIssuanceAndVerification() throws Exception {
        List<String> properties = certProperties(true);
        new ApplicationContextRunner().withUserConfiguration(IamAuthenticationConfiguration.class)
                .withPropertyValues(properties.toArray(String[]::new))
                .run(context -> {
                    assertNull(context.getStartupFailure());
                    assertTrue(context.containsBean("iamRegistrationService"));
                    assertTrue(context.containsBean("iamLoginService"));
                    JwtCredentialCodec codec = context.getBean("iamPrimaryJwtCredentialCodec", JwtCredentialCodec.class);
                    AccessTokenIssuer issuer = context.getBean(AccessTokenIssuer.class);
                    UUID user = UUID.fromString("40000000-4000-7000-8000-000000000001");
                    UUID session = UUID.fromString("40000000-4000-7000-8000-000000000002");
                    Instant now = Instant.now();
                    String signed = issuer.issue(user, session, now, now.plusSeconds(300)).value();
                    assertEquals(user, codec.verifyPrimary(signed).userId());
                    assertEquals(session.toString(), codec.verifyPrimary(signed).sessionId());
                    assertEquals("https://iam.sharewise.example", codec.profile().issuer());
                    String dummy = context.getBean(IamAuthenticationConfiguration.DummyVerifier.class).encoded();
                    assertTrue(dummy.matches("[0-9a-f]{96}"));
                    assertFalse(context.getBean(CredentialEncoder.class)
                            .matches("unlikely-actual-password", dummy));
                });
    }

    @Test
    void publicTrustWithoutTheMatchingPrivateKeyCannotStartAnAuthority() throws Exception {
        List<String> properties = certProperties(false);
        ApplicationContextRunner configured = new ApplicationContextRunner()
            .withUserConfiguration(IamAuthenticationConfiguration.class)
            .withPropertyValues(properties.toArray(String[]::new));
        configured.run(context -> assertNotNull(context.getStartupFailure()));
        Instant notBefore = Instant.now().minus(Duration.ofDays(1));
        Instant notAfter = Instant.now().plus(Duration.ofDays(7));
        CredentialCertificates.Authority other = CredentialCertificates.credentialCa(notBefore, notAfter);
        CredentialCertificates.Issued wrong = CredentialCertificates.issue(other, CredentialCertificates.iamSigner("iam-main"),
            notBefore, notAfter);
        Path wrongKey = CredentialCertificates.writePem(directory, "wrong-key.pem", wrong.privateKeyPem());
        configured.withPropertyValues("sharewise.iam.auth.signing-key-file=" + wrongKey)
            .run(context -> assertNotNull(context.getStartupFailure()));
    }

    private List<String> certProperties(boolean signing) {
        Instant notBefore = Instant.now().minus(Duration.ofDays(1));
        Instant notAfter = Instant.now().plus(Duration.ofDays(7));
        CredentialCertificates.Authority ca = CredentialCertificates.credentialCa(notBefore, notAfter);
        CredentialCertificates.Issued issued = CredentialCertificates.issue(ca, CredentialCertificates.iamSigner("iam-main"),
            notBefore, notAfter);
        List<String> properties = new ArrayList<>(List.of(
            "sharewise.iam.auth.enabled=true",
            "sharewise.iam.auth.issuer=https://iam.sharewise.example",
            "sharewise.iam.auth.audience=sw-api-v1"));
        properties.addAll(CredentialCertificates.trustProperties(directory, "sharewise.iam.auth", ca, issued, signing));
        return properties;
    }
}

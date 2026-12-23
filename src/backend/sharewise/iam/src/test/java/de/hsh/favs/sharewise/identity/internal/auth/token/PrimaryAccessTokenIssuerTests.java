package de.hsh.favs.sharewise.identity.internal.auth.token;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import de.hsh.favs.sharewise.shared.infra.security.JwtCredentialCodec;
import de.hsh.favs.sharewise.shared.infra.security.JwtCredentialException;
import de.hsh.favs.sharewise.shared.infra.security.JwtCredentialProfile;
import de.hsh.favs.sharewise.shared.infra.security.JwtSignerName;
import de.hsh.favs.sharewise.shared.infra.security.JwtSignerPolicy;
import de.hsh.favs.sharewise.shared.infra.security.PkixTrust;
import de.hsh.favs.sharewise.shared.infra.security.VerifiedJwtCredentialCandidate;
import de.hsh.favs.sharewise.testsupport.security.CredentialCertificates;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class PrimaryAccessTokenIssuerTests {
    private static final Instant NOW = Instant.parse("2026-11-21T12:00:00Z");
    private static final UUID USER = UUID.fromString("40000000-4000-7000-8000-000000000001");
    private static final UUID SESSION = UUID.fromString("40000000-4000-7000-8000-000000000002");

    @Test
    void issuedJwtRoundTripsThroughProductionVerifierAndCarriesCorrectPrimaryClaims() {
        CredentialCertificates.Issued leaf = leaf();
        JwtCredentialCodec codec = codec(leaf, CA.trust(CredentialCertificates.iamPolicy()),
                "https://iam.sharewise.example", "sw-api-v1");
        PrimaryAccessTokenIssuer issuer = new PrimaryAccessTokenIssuer(codec);
        IssuedAccessToken issued = issuer.issue(USER, SESSION, NOW, NOW.plusSeconds(300));
        VerifiedJwtCredentialCandidate verified = codec.verifyPrimary(issued.value());
        assertEquals(USER, verified.userId());
        assertEquals(SESSION.toString(), verified.sessionId());
        assertEquals("https://iam.sharewise.example", verified.evidence().origin().issuer());
        assertEquals(Set.of("sw-api-v1"), verified.evidence().origin().audiences());
        assertEquals(NOW.plusSeconds(300), issued.expiresAt());
        assertThrows(JwtCredentialException.class,
                () -> codec(leaf, CA.trust(CredentialCertificates.iamPolicy()),
                    "https://wrong.example", "sw-api-v1").verifyPrimary(issued.value()));
        assertThrows(JwtCredentialException.class,
                () -> codec(leaf, CA.trust(CredentialCertificates.iamPolicy()),
                    "https://iam.sharewise.example", "wrong-audience").verifyPrimary(issued.value()));
        CredentialCertificates.Authority other = CredentialCertificates.credentialCa(CERT_NBF, CERT_EXP);
        assertThrows(JwtCredentialException.class,
                () -> new JwtCredentialCodec(profile("https://iam.sharewise.example", "sw-api-v1"),
                    leaf.verifier(other.trust(CredentialCertificates.iamPolicy()), Clock.fixed(NOW, ZoneOffset.UTC)),
                    Clock.fixed(NOW, ZoneOffset.UTC)).verifyPrimary(issued.value()));
    }

    @Test
    void productionSignerFailuresDoNotReturnUnsignedOrFakeTokens() {
        JwtCredentialProfile profile = profile("https://iam.sharewise.example", "sw-api-v1");
        JwtCredentialCodec verifyOnly = new JwtCredentialCodec(profile,
                leaf().verifier(CA.trust(CredentialCertificates.iamPolicy()),
                    Clock.fixed(NOW, ZoneOffset.UTC)),
                Clock.fixed(NOW, ZoneOffset.UTC));
        PrimaryAccessTokenIssuer issuer = new PrimaryAccessTokenIssuer(verifyOnly);
        assertThrows(IllegalStateException.class,
                () -> issuer.issue(USER, SESSION, NOW, NOW.plusSeconds(300)));
        JwtCredentialCodec signing = codec(leaf(), CA.trust(CredentialCertificates.iamPolicy()),
                "https://iam.sharewise.example", "sw-api-v1");
        assertThrows(IllegalArgumentException.class,
                () -> new PrimaryAccessTokenIssuer(signing).issue(USER, SESSION, NOW, NOW.plusSeconds(301)));
    }

    private static final Instant CERT_NBF = NOW.minus(Duration.ofDays(1));
    private static final Instant CERT_EXP = NOW.plus(Duration.ofDays(7));
    private static final CredentialCertificates.Authority CA = CredentialCertificates.credentialCa(CERT_NBF, CERT_EXP);

    private static CredentialCertificates.Issued leaf() {
        return CredentialCertificates.issue(CA, CredentialCertificates.iamSigner("iam-main"), CERT_NBF, CERT_EXP);
    }

    private static JwtCredentialCodec codec(CredentialCertificates.Issued issued, PkixTrust trust, String issuer,
            String audience) {
        return new JwtCredentialCodec(profile(issuer, audience),
                issued.signer(trust, Clock.fixed(NOW, ZoneOffset.UTC)), Clock.fixed(NOW, ZoneOffset.UTC));
    }

    private static JwtCredentialProfile profile(String issuer, String audience) {
        return new JwtCredentialProfile("iam-access", issuer, "sw-iam-access+jwt",
                Set.of(audience), JwtCredentialProfile.Kind.PRIMARY, Set.of(),
                Duration.ofMinutes(5), Duration.ofSeconds(30), 8192);
    }
}

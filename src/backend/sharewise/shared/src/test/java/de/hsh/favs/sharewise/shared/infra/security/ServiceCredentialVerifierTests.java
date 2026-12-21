package de.hsh.favs.sharewise.shared.infra.security;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

class ServiceCredentialVerifierTests {
    private static final Instant NOW = Instant.parse("2026-11-20T12:00:00Z");
    private static final Clock CLOCK = Clock.fixed(NOW, ZoneOffset.UTC);
    private static final Instant CERT_NBF = NOW.minus(Duration.ofDays(1));
    private static final Instant CERT_EXP = NOW.plus(Duration.ofDays(7));
    private static final PkixTestCertificates.Authority CA = PkixTestCertificates.ca(CERT_NBF, CERT_EXP);
    private static final ServiceIdentity GROUPS = new ServiceIdentity("groups", "groups-main");
    private static final ServiceIdentity FINANCE = new ServiceIdentity("finance", "finance-shard-0");

    @Test
    void routesByIssuerThenFullyVerifiesAndRejectsCrossPrincipalImpersonation() {
        JwtCredentialCodec groups = codec(GROUPS);
        JwtCredentialCodec finance = codec(FINANCE);
        ServiceCredentialVerifier verifier = new ServiceCredentialVerifier(List.of(trust(GROUPS), trust(FINANCE)));
        String groupsToken = groups.sign(JwtIssueRequest.service(GROUPS, "g1", NOW, NOW, NOW.plusSeconds(30)));
        String financeToken = finance.sign(JwtIssueRequest.service(FINANCE, "f1", NOW, NOW, NOW.plusSeconds(30)));
        assertEquals(GROUPS, verifier.verify(groupsToken).serviceIdentity().orElseThrow());
        assertEquals(FINANCE, verifier.verify(financeToken).serviceIdentity().orElseThrow());
        assertThrows(JwtCredentialException.class, () -> verifier.verify(groupsToken + "x"));
        assertThrows(IllegalStateException.class, () -> new ServiceCredentialVerifier(List.of(groups, groups)));
        assertThrows(IllegalStateException.class, () -> new ServiceCredentialVerifier(List.of()));
    }

    private static JwtCredentialCodec codec(ServiceIdentity identity) {
        PkixJwtSignatureService signature = PkixTestCertificates.issue(CA,
            JwtSignerName.service(identity.principal(), identity.deployment()), CERT_NBF, CERT_EXP)
            .signing(CA.trust(JwtSignerPolicy.service(identity.principal()), Duration.ofSeconds(5)), CLOCK);
        return new JwtCredentialCodec(profile(identity), signature, CLOCK);
    }

    private static JwtCredentialCodec trust(ServiceIdentity identity) {
        return new JwtCredentialCodec(profile(identity),
            new PkixJwtSignatureService(CA.trust(JwtSignerPolicy.service(identity.principal()), Duration.ofSeconds(5)),
                CLOCK),
            CLOCK);
    }

    private static JwtCredentialProfile profile(ServiceIdentity identity) {
        return new JwtCredentialProfile("service", identity.issuer(), ServiceCredentialVerifier.TOKEN_TYPE,
            Set.of("sw-api-v1"), JwtCredentialProfile.Kind.SERVICE, Set.of(), Duration.ofSeconds(60),
            Duration.ofSeconds(5), ServiceCredentialVerifier.MAX_HTTP_SERVICE_TOKEN_LENGTH);
    }
}

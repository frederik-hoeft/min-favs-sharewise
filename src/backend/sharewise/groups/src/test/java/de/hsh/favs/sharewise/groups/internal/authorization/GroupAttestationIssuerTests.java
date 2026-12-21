package de.hsh.favs.sharewise.groups.internal.authorization;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import de.hsh.favs.sharewise.groups.GroupAuthorizationPort;
import de.hsh.favs.sharewise.groups.GroupAuthorizationVerificationFailure;
import de.hsh.favs.sharewise.groups.GroupRole;
import de.hsh.favs.sharewise.groups.VerifiedGroupMembership;
import de.hsh.favs.sharewise.identity.IdentityContext;
import de.hsh.favs.sharewise.shared.infra.claims.AuthorizationContext;
import de.hsh.favs.sharewise.shared.infra.claims.AuthorizationCredential;
import de.hsh.favs.sharewise.shared.infra.claims.ClaimOrigin;
import de.hsh.favs.sharewise.shared.infra.security.JwtCredentialCodec;
import de.hsh.favs.sharewise.shared.infra.security.JwtCredentialProfile;
import de.hsh.favs.sharewise.shared.infra.security.JwtSignatureService;
import de.hsh.favs.sharewise.shared.infra.security.JwtSignerName;
import de.hsh.favs.sharewise.shared.infra.security.JwtSignerPolicy;
import de.hsh.favs.sharewise.shared.infra.security.ReloadingJwtSigner;
import de.hsh.favs.sharewise.shared.result.Result;
import de.hsh.favs.sharewise.testsupport.security.CredentialCertificates;
import com.nimbusds.jwt.SignedJWT;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtClaimsSet;

class GroupAttestationIssuerTests {
    private static final Instant OBSERVED = Instant.parse("2026-11-26T12:00:00Z");
    private static final Instant EXPIRY = OBSERVED.plusSeconds(120);
    private static final String IAM = "https://iam.example";
    private static final UUID USER = UUID.randomUUID();
    private static final UUID SESSION = UUID.randomUUID();
    private static final UUID GROUP = UUID.randomUUID();
    private final MutableClock clock = new MutableClock();
    private final IdentityContext identity = mock(IdentityContext.class);
    private final AuthorizationContext authorization = mock(AuthorizationContext.class);
    private final GroupAuthorizationPort memberships = mock(GroupAuthorizationPort.class);
    private SigningFixture signer;
    private JwtCredentialCodec codec;
    private GroupAttestationIssuer issuer;
    @TempDir Path directory;

    @BeforeEach
    void configure() {
        Instant notBefore = OBSERVED.minus(Duration.ofDays(1));
        Instant notAfter = OBSERVED.plus(Duration.ofDays(7));
        CredentialCertificates.Authority ca = CredentialCertificates.credentialCa(notBefore, notAfter);
        CredentialCertificates.Issued issued = CredentialCertificates.issue(ca,
            JwtSignerName.groupsMembership("groups-main"), notBefore, notAfter);
        signer = new SigningFixture(issued.signer(ca.trust(JwtSignerPolicy.groupsMembership(), Duration.ofSeconds(15)),
            clock));
        JwtCredentialProfile profile = GroupMembershipTrust.profile("https://groups.example", "sw-api-v1", IAM, Duration.ofSeconds(15));
        codec = new JwtCredentialCodec(profile, signer, clock);
        StaticListableBeanFactory beans = new StaticListableBeanFactory();
        beans.addBean("trust", new GroupAttestationSigning(Optional.of(codec)));
        ObjectProvider<GroupAttestationSigning> signing = beans.getBeanProvider(GroupAttestationSigning.class);
        when(identity.requireUserId()).thenReturn(USER);
        when(identity.requireSessionId()).thenReturn(SESSION);
        ClaimOrigin origin = new ClaimOrigin(IAM, "iam-access", Set.of("sw-api-v1"), Optional.of(USER.toString()),
            Optional.empty(), Optional.empty(), Optional.empty(), Optional.empty());
        when(authorization.credentialsFrom(IAM, "iam-access")).thenReturn(List.of(new AuthorizationCredential(origin, List.of())));
        when(memberships.verifyCurrent(GROUP)).thenReturn(Result.ok(new VerifiedGroupMembership(USER, GROUP, GroupRole.MEMBER, OBSERVED)));
        issuer = new GroupAttestationIssuer(identity, authorization, memberships, signing, clock);
    }

    @Test
    void delayedSigningPreservesObservationBoundInSignedClaimsAndResponse() {
        clock.now = OBSERVED.plusSeconds(20);
        signer.delay = Duration.ofSeconds(20);
        Result<IssuedGroupAttestation, GroupAuthorizationVerificationFailure> result = issuer.issue(GROUP);
        IssuedGroupAttestation issued = result.fold(value -> value, failure -> { throw new AssertionError(failure); });
        assertEquals(EXPIRY, issued.expiresAt());
        assertEquals(Optional.of(EXPIRY), codec.verify(issued.attestation()).evidence().origin().expiresAt());
        assertEquals(OBSERVED.plusSeconds(40), clock.instant());
        assertEquals(1, signer.calls);
    }

    @Test
    void expiredObservationDoesNotInvokeSigner() {
        clock.now = EXPIRY;
        assertUnavailable();
        assertEquals(0, signer.calls);
    }

    @Test
    void expiryDuringSigningDoesNotReturnCredential() {
        clock.now = EXPIRY.minusSeconds(1);
        signer.delay = Duration.ofSeconds(1);
        assertUnavailable();
        assertEquals(1, signer.calls);
    }

    @Test
    void signingFailureReturnsTypedUnavailability() {
        signer.fail = true;
        assertUnavailable();
        assertEquals(1, signer.calls);
    }

    @Test
    void leafRotationKeepsObservationExpiryAndAShortLeafCannotExtendFreshness() throws Exception {
        Instant notBefore = OBSERVED.minus(Duration.ofDays(1));
        Instant notAfter = OBSERVED.plus(Duration.ofDays(7));
        CredentialCertificates.Authority ca = CredentialCertificates.credentialCa(notBefore, notAfter);
        CredentialCertificates.Issued first = CredentialCertificates.issue(ca,
            JwtSignerName.groupsMembership("groups-main"), notBefore, notAfter);
        CredentialCertificates.Issued rotated = CredentialCertificates.issue(ca,
            JwtSignerName.groupsMembership("groups-main"), notBefore, notAfter);
        Path certificate = directory.resolve("leaf.pem");
        Path key = directory.resolve("key.pem");
        Files.writeString(certificate, first.certificatePem());
        Files.writeString(key, first.privateKeyPem());
        ReloadingJwtSigner reloading = new ReloadingJwtSigner(
            ca.trust(JwtSignerPolicy.groupsMembership(), Duration.ofSeconds(15)),
            certificate, key, Duration.ofMinutes(1), clock);
        JwtCredentialProfile profile = GroupMembershipTrust.profile("https://groups.example", "sw-api-v1", IAM,
            Duration.ofSeconds(15));
        codec = new JwtCredentialCodec(profile, reloading, clock);
        StaticListableBeanFactory beans = new StaticListableBeanFactory();
        beans.addBean("trust", new GroupAttestationSigning(Optional.of(codec)));
        issuer = new GroupAttestationIssuer(identity, authorization, memberships,
            beans.getBeanProvider(GroupAttestationSigning.class), clock);
        IssuedGroupAttestation original = issuer.issue(GROUP).fold(value -> value, failure -> {
            throw new AssertionError(failure);
        });
        assertEquals(EXPIRY, original.expiresAt());
        Files.writeString(certificate, rotated.certificatePem());
        Files.writeString(key, rotated.privateKeyPem());
        clock.now = OBSERVED.plus(Duration.ofMinutes(1));
        IssuedGroupAttestation renewed = issuer.issue(GROUP).fold(value -> value, failure -> {
            throw new AssertionError(failure);
        });
        assertEquals(EXPIRY, renewed.expiresAt());
        assertEquals(Optional.of(EXPIRY), codec.verify(renewed.attestation()).evidence().origin().expiresAt());
        assertEquals(java.util.Base64.getEncoder().encodeToString(rotated.chain().getFirst().getEncoded()),
            SignedJWT.parse(renewed.attestation()).getHeader().getX509CertChain().getFirst().toString());
        CredentialCertificates.Issued shortLived = CredentialCertificates.issue(ca,
            JwtSignerName.groupsMembership("groups-main"), notBefore, OBSERVED.plusSeconds(30));
        Files.writeString(directory.resolve("short-leaf.pem"), shortLived.certificatePem());
        Files.writeString(directory.resolve("short-key.pem"), shortLived.privateKeyPem());
        clock.now = OBSERVED;
        ReloadingJwtSigner shortSigner = new ReloadingJwtSigner(
            ca.trust(JwtSignerPolicy.groupsMembership(), Duration.ofSeconds(15)),
            directory.resolve("short-leaf.pem"), directory.resolve("short-key.pem"), Duration.ofMinutes(1), clock);
        codec = new JwtCredentialCodec(profile, shortSigner, clock);
        StaticListableBeanFactory shortBeans = new StaticListableBeanFactory();
        shortBeans.addBean("trust", new GroupAttestationSigning(Optional.of(codec)));
        issuer = new GroupAttestationIssuer(identity, authorization, memberships,
            shortBeans.getBeanProvider(GroupAttestationSigning.class), clock);
        assertEquals(Result.err(GroupAuthorizationVerificationFailure.UNAVAILABLE), issuer.issue(GROUP));
    }

    private void assertUnavailable() {
        assertEquals(Result.err(GroupAuthorizationVerificationFailure.UNAVAILABLE), issuer.issue(GROUP));
    }

    private final class SigningFixture implements JwtSignatureService {
        private final JwtSignatureService delegate;
        private Duration delay = Duration.ZERO;
        private boolean fail;
        private int calls;

        SigningFixture(JwtSignatureService delegate) { this.delegate = delegate; }

        @Override public String sign(String tokenType, JwtClaimsSet claims) {
            calls++;
            if (fail) throw new IllegalStateException("fixture signing failure");
            String token = delegate.sign(tokenType, claims);
            clock.now = clock.now.plus(delay);
            return token;
        }

        @Override public Jwt verify(String token, String expectedType) { return delegate.verify(token, expectedType); }
    }

    private static final class MutableClock extends Clock {
        private Instant now = OBSERVED;
        @Override public ZoneId getZone() { return ZoneOffset.UTC; }
        @Override public Clock withZone(ZoneId zone) { return Clock.fixed(now, zone); }
        @Override public Instant instant() { return now; }
    }
}

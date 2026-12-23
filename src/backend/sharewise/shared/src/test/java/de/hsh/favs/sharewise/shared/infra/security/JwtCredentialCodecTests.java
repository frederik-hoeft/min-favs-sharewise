package de.hsh.favs.sharewise.shared.infra.security;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.nimbusds.jose.JOSEObjectType;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.ECDSASigner;
import com.nimbusds.jose.crypto.RSASSASigner;
import com.nimbusds.jose.jwk.Curve;
import com.nimbusds.jose.jwk.ECKey;
import com.nimbusds.jose.util.Base64;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import de.hsh.favs.sharewise.shared.infra.claims.AuthorizationCredential;
import de.hsh.favs.sharewise.shared.infra.claims.Claim;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.cert.X509Certificate;
import java.security.interfaces.ECPrivateKey;
import java.security.interfaces.ECPublicKey;
import java.security.interfaces.RSAPrivateKey;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Date;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.Executable;

/** Real certificate-backed ES256 fixtures for JWT credential verification. */
class JwtCredentialCodecTests {
    private static final Instant NOW = Instant.parse("2026-11-20T12:00:00Z");
    private static final Clock CLOCK = Clock.fixed(NOW, ZoneOffset.UTC);
    private static final Instant CERT_NBF = NOW.minus(Duration.ofDays(1));
    private static final Instant CERT_EXP = NOW.plus(Duration.ofDays(7));
    private static final String IAM_ISSUER = "https://iam.sharewise.test";
    private static final String GROUP_ISSUER = "https://groups.sharewise.test";
    private static final UUID ALICE = UUID.fromString("12345678-1234-4123-8123-1234567890ab");
    private static final UUID BOB = UUID.fromString("87654321-4321-4432-8432-ba0987654321");
    private static final String SESSION = "iam-session-c4e1a87f";

    private static final JwtCredentialProfile IAM = new JwtCredentialProfile(
        "iam-access", IAM_ISSUER, "sw-iam-access+jwt", Set.of("sw-api-v1"),
        JwtCredentialProfile.Kind.PRIMARY, Set.of(), Duration.ofMinutes(5), Duration.ofSeconds(30), 8192);
    private static final JwtCredentialProfile GROUP = new JwtCredentialProfile(
        "groups-membership", GROUP_ISSUER, "sw-groups-membership+jwt", Set.of("sw-api-v1"),
        JwtCredentialProfile.Kind.SUBORDINATE, Set.of(IAM.id()), Duration.ofSeconds(120), Duration.ofSeconds(15), 4096);
    private static final JwtCredentialProfile FINANCE_SERVICE = new JwtCredentialProfile(
        "service", "urn:sharewise:service:finance", "sw-service+jwt", Set.of("urn:sharewise:api:groups"),
        JwtCredentialProfile.Kind.SERVICE, Set.of(), Duration.ofSeconds(60), Duration.ofSeconds(5), 4096);

    private static PkixTestCertificates.Authority CA;
    private static PkixTestCertificates.Issued IAM_LEAF;
    private static PkixTestCertificates.Issued IAM_ROTATED;
    private static PkixTestCertificates.Issued GROUP_LEAF;
    private static PkixTestCertificates.Issued FINANCE_A;
    private static PkixTestCertificates.Issued FINANCE_B;

    @BeforeAll
    static void certificates() {
        CA = PkixTestCertificates.ca(CERT_NBF, CERT_EXP);
        IAM_LEAF = PkixTestCertificates.issue(CA, PkixTestCertificates.iamSigner("iam-main"), CERT_NBF, CERT_EXP);
        IAM_ROTATED = PkixTestCertificates.issue(CA, PkixTestCertificates.iamSigner("iam-main"), CERT_NBF, CERT_EXP);
        GROUP_LEAF = PkixTestCertificates.issue(CA, PkixTestCertificates.groupsSigner("groups-main"), CERT_NBF, CERT_EXP);
        FINANCE_A = PkixTestCertificates.issue(CA, JwtSignerName.service("finance", "finance-shard-0"), CERT_NBF, CERT_EXP);
        FINANCE_B = PkixTestCertificates.issue(CA, JwtSignerName.service("finance", "finance-shard-1"), CERT_NBF, CERT_EXP);
    }

    @Test
    void signsAndVerifiesTypedPrimaryEvidenceWithOriginAndDirectClaimProvenance() {
        JwtCredentialCodec codec = iam();
        VerifiedJwtCredentialCandidate verified = codec.verifyPrimary(codec.sign(issue(ALICE, SESSION)));
        AuthorizationCredential credential = verified.evidence();

        assertEquals(ALICE, verified.userId());
        assertEquals(SESSION, verified.sessionId());
        assertEquals(JwtCredentialProfile.Kind.PRIMARY, verified.kind());
        assertEquals(IAM_ISSUER, credential.origin().issuer());
        assertEquals("iam-access", credential.origin().profile());
        assertEquals(Set.of("sw-api-v1"), credential.origin().audiences());
        assertEquals(Optional.of(ALICE.toString()), credential.origin().subject());
        assertEquals(Optional.of("test-token-1"), credential.origin().credentialId());
        assertEquals("desktop", claim(credential, "device"));
        assertEquals(SESSION, claim(credential, "sid"));
        assertTrue(credential.claims().stream().allMatch(c -> c.origin() == credential.origin()));
        assertThrows(UnsupportedOperationException.class,
            () -> credential.claims().add(new Claim("role", "admin", credential.origin())));
        assertTrue(header(codec.sign(issue(ALICE, SESSION))).getX509CertChain() != null);
        assertTrue(codec.sign(issue(ALICE, SESSION)).length() < 8192);
    }

    @Test
    void rotatingLeafUnderTheSameCaDoesNotRequireVerifierKeyChanges() {
        JwtCredentialCodec previous = new JwtCredentialCodec(IAM, IAM_LEAF.signing(iamTrust(), CLOCK), CLOCK);
        JwtCredentialCodec current = new JwtCredentialCodec(IAM, IAM_ROTATED.signing(iamTrust(), CLOCK), CLOCK);
        JwtCredentialCodec verifier = new JwtCredentialCodec(IAM, IAM_LEAF.verifying(iamTrust(), CLOCK), CLOCK);
        String oldToken = previous.sign(issue(ALICE, SESSION));
        String newToken = current.sign(issue(ALICE, SESSION));
        assertEquals(ALICE, verifier.verifyPrimary(oldToken).userId());
        assertEquals(ALICE, verifier.verifyPrimary(newToken).userId());
        PkixTestCertificates.Authority otherCa = PkixTestCertificates.ca(CERT_NBF, CERT_EXP);
        PkixTestCertificates.Issued foreign = PkixTestCertificates.issue(otherCa, PkixTestCertificates.iamSigner("iam-main"),
            CERT_NBF, CERT_EXP);
        String foreignToken = new JwtCredentialCodec(IAM, foreign.signing(otherCa.trust(PkixTestCertificates.iamPolicy()), CLOCK), CLOCK).sign(issue(ALICE, SESSION));
        assertRejected(() -> verifier.verifyPrimary(foreignToken));
    }

    @Test
    void serviceTokensAcceptIndependentFinanceDeploymentsAndRejectImpersonation() {
        JwtCredentialCodec shard0 = service(FINANCE_A);
        JwtCredentialCodec shard1 = service(FINANCE_B);
        String a = shard0.sign(JwtIssueRequest.service(new ServiceIdentity("finance", "finance-shard-0"),
            "svc-a", NOW.minusSeconds(1), NOW.minusSeconds(1), NOW.plusSeconds(30)));
        String b = shard1.sign(JwtIssueRequest.service(new ServiceIdentity("finance", "finance-shard-1"),
            "svc-b", NOW.minusSeconds(1), NOW.minusSeconds(1), NOW.plusSeconds(30)));
        assertEquals("finance-shard-0", shard0.verify(a).serviceIdentity().orElseThrow().deployment());
        assertEquals("finance-shard-1", shard1.verify(b).serviceIdentity().orElseThrow().deployment());
        assertEquals("finance", shard0.verify(a).serviceIdentity().orElseThrow().principal());
        JwtCredentialCodec financeVerifier = new JwtCredentialCodec(FINANCE_SERVICE,
            FINANCE_A.verifying(CA.trust(JwtSignerPolicy.service("finance")), CLOCK), CLOCK);
        assertEquals("finance-shard-0", financeVerifier.verify(a).serviceIdentity().orElseThrow().deployment());
        assertEquals("finance-shard-1", financeVerifier.verify(b).serviceIdentity().orElseThrow().deployment());
        PkixTestCertificates.Issued groupsService = PkixTestCertificates.issue(CA,
            JwtSignerName.service("groups", "groups-main"), CERT_NBF, CERT_EXP);
        JwtCredentialProfile groupsProfile = new JwtCredentialProfile("service", "urn:sharewise:service:groups",
            "sw-service+jwt", Set.of("urn:sharewise:api:groups"), JwtCredentialProfile.Kind.SERVICE, Set.of(),
            Duration.ofSeconds(60), Duration.ofSeconds(5), 4096);
        String groupsToken = new JwtCredentialCodec(groupsProfile, groupsService.signing(
            CA.trust(JwtSignerPolicy.service("groups")), CLOCK), CLOCK)
            .sign(JwtIssueRequest.service(new ServiceIdentity("groups", "groups-main"), "g",
                NOW.minusSeconds(1), NOW.minusSeconds(1), NOW.plusSeconds(30)));
        assertRejected(() -> shard0.verify(groupsToken));
        assertThrows(IllegalStateException.class, () -> shard0.verify(a).userId());
        assertThrows(IllegalArgumentException.class, () -> shard0.sign(JwtIssueRequest.service(
            new ServiceIdentity("finance", "finance-shard-1"), "wrong-sub", NOW.minusSeconds(1),
            NOW.minusSeconds(1), NOW.plusSeconds(30))));
    }

    @Test
    void rejectsWrongPurposeCertificatesMalformedChainsAndTokenControlledTrust() throws Exception {
        JwtCredentialCodec codec = iam();
        String good = codec.sign(issue(ALICE, SESSION));
        assertRejected(() -> codec.verifyPrimary(""));
        assertRejected(() -> codec.verifyPrimary(null));
        String[] pieces = good.split("\\.");
        assertRejected(() -> codec.verifyPrimary(pieces[0] + "." + pieces[1] + "."
            + (pieces[2].charAt(0) == 'A' ? 'B' : 'A') + pieces[2].substring(1)));
        String noneHeader = b64("{\"alg\":\"none\",\"typ\":\"sw-iam-access+jwt\"}");
        assertRejected(() -> codec.verifyPrimary(noneHeader + "." + pieces[1] + "."));
        PkixTestCertificates.Issued tls = PkixTestCertificates.tls(CA, PkixTestCertificates.iamSigner("iam-main"), CERT_NBF, CERT_EXP);
        assertRejected(() -> new JwtCredentialCodec(IAM, tls.signing(iamTrust(), CLOCK), CLOCK).sign(issue(ALICE, SESSION)));
        PkixTestCertificates.Issued asCa = PkixTestCertificates.asCa(CA, PkixTestCertificates.iamSigner("iam-main"), CERT_NBF, CERT_EXP);
        assertThrows(JwtCredentialException.class, () -> asCa.verifying(iamTrust(), CLOCK)
            .verify(manual(x5cHeader(asCa.chain(), IAM.tokenType()), validPayload().build(), asCa), IAM.tokenType()));
        PkixTestCertificates.Issued noSan = PkixTestCertificates.noSan(CA, CERT_NBF, CERT_EXP);
        assertThrows(Exception.class, noSan::material);
        JWSHeader remote = new JWSHeader.Builder(JWSAlgorithm.ES256)
            .type(new JOSEObjectType(IAM.tokenType()))
            .jwkURL(URI.create("https://evil.example.test/jwks.json"))
            .x509CertChain(x5c(IAM_LEAF.chain()))
            .build();
        assertRejected(() -> codec.verifyPrimary(manual(remote, validPayload().build(), IAM_LEAF)));
        JWSHeader missingChain = new JWSHeader.Builder(JWSAlgorithm.ES256)
            .type(new JOSEObjectType(IAM.tokenType())).build();
        assertRejected(() -> codec.verifyPrimary(manual(missingChain, validPayload().build(), IAM_LEAF)));
        JWSHeader jwkHeader = new JWSHeader.Builder(JWSAlgorithm.ES256)
            .type(new JOSEObjectType(IAM.tokenType()))
            .jwk(new ECKey.Builder(Curve.P_256,
                (ECPublicKey) IAM_LEAF.keyPair().getPublic()).build())
            .x509CertChain(x5c(IAM_LEAF.chain()))
            .build();
        assertRejected(() -> codec.verifyPrimary(manual(jwkHeader, validPayload().build(), IAM_LEAF)));
        JWSHeader x5uHeader = new JWSHeader.Builder(JWSAlgorithm.ES256)
            .type(new JOSEObjectType(IAM.tokenType()))
            .x509CertURL(URI.create("https://evil.example.test/leaf.cer"))
            .x509CertChain(x5c(IAM_LEAF.chain()))
            .build();
        assertRejected(() -> codec.verifyPrimary(manual(x5uHeader, validPayload().build(), IAM_LEAF)));
        JWSHeader critHeader = new JWSHeader.Builder(JWSAlgorithm.ES256)
            .type(new JOSEObjectType(IAM.tokenType()))
            .criticalParams(Set.of("exp"))
            .x509CertChain(x5c(IAM_LEAF.chain()))
            .build();
        assertRejected(() -> codec.verifyPrimary(manual(critHeader, validPayload().build(), IAM_LEAF)));
        JWSHeader kidHeader = new JWSHeader.Builder(JWSAlgorithm.ES256)
            .type(new JOSEObjectType(IAM.tokenType()))
            .keyID("leaf")
            .x509CertChain(x5c(IAM_LEAF.chain()))
            .build();
        assertRejected(() -> codec.verifyPrimary(manual(kidHeader, validPayload().build(), IAM_LEAF)));
        PkixTestCertificates.Issued groupsLeaf = GROUP_LEAF;
        assertRejected(() -> codec.verifyPrimary(manual(x5cHeader(groupsLeaf.chain(), IAM.tokenType()),
            validPayload().build(), groupsLeaf)));
    }

    @Test
    void enforcesIssuerAudienceProtectedTypeAndExactProfileSelection() {
        JwtCredentialCodec verifier = iam();
        JwtCredentialProfile wrongIssuer = new JwtCredentialProfile("iam-access", "https://other.test",
            IAM.tokenType(), IAM.audiences(), IAM.kind(), IAM.trustedPrimaryProfiles(), IAM.maximumLifetime(), IAM.clockSkew(), 8192);
        JwtCredentialProfile wrongAudience = new JwtCredentialProfile("iam-access", IAM_ISSUER,
            IAM.tokenType(), Set.of("other-service"), IAM.kind(), IAM.trustedPrimaryProfiles(), IAM.maximumLifetime(), IAM.clockSkew(), 8192);
        JwtCredentialProfile wrongType = new JwtCredentialProfile("iam-access", IAM_ISSUER,
            "sw-refresh+jwt", IAM.audiences(), IAM.kind(), IAM.trustedPrimaryProfiles(), IAM.maximumLifetime(), IAM.clockSkew(), 8192);
        for (JwtCredentialProfile profile : List.of(wrongIssuer, wrongAudience, wrongType)) {
            JwtCredentialCodec signer = new JwtCredentialCodec(profile, IAM_LEAF.signing(iamTrust(), CLOCK), CLOCK);
            assertRejected(() -> verifier.verifyPrimary(signer.sign(issue(ALICE, SESSION))));
        }
        assertRejected(() -> verifier.verifyPrimary(group().sign(subordinateIssue(ALICE, SESSION, IAM_ISSUER))));
        assertRejected(() -> group().verifyPrimary(group().sign(subordinateIssue(ALICE, SESSION, IAM_ISSUER))));
    }

    @Test
    void strictlyChecksExpiryNotBeforeClockSkewAndMaximumLifetime() {
        JwtCredentialCodec codec = iam();
        JwtIssueRequest insideSkew = new JwtIssueRequest(ALICE, SESSION, "old",
            NOW.minusSeconds(240), NOW.minusSeconds(240), NOW.minusSeconds(29), Optional.empty(), Map.of());
        JwtIssueRequest outsideSkew = new JwtIssueRequest(ALICE, SESSION, "old",
            NOW.minusSeconds(240), NOW.minusSeconds(240), NOW.minusSeconds(31), Optional.empty(), Map.of());
        assertNotNull(codec.verifyPrimary(codec.sign(insideSkew)));
        assertRejected(() -> codec.verifyPrimary(codec.sign(outsideSkew)));
        JwtIssueRequest notYet = new JwtIssueRequest(ALICE, SESSION, "future",
            NOW.plusSeconds(40), NOW.plusSeconds(40), NOW.plusSeconds(100), Optional.empty(), Map.of());
        assertRejected(() -> codec.verifyPrimary(codec.sign(notYet)));
        JwtIssueRequest tooLong = new JwtIssueRequest(ALICE, SESSION, "too-long",
            NOW, NOW, NOW.plusSeconds(301), Optional.empty(), Map.of());
        assertThrows(IllegalArgumentException.class, () -> codec.sign(tooLong));
    }

    @Test
    void rejectsMalformedMissingAndWronglyTypedPrincipalAndSessionClaims() throws Exception {
        JwtCredentialCodec codec = iam();
        assertRejected(() -> codec.verifyPrimary(manual(x5cHeader(IAM_LEAF.chain(), IAM.tokenType()),
            validPayload().subject("not-a-uuid").build(), IAM_LEAF)));
        assertRejected(() -> codec.verifyPrimary(manual(x5cHeader(IAM_LEAF.chain(), IAM.tokenType()),
            validPayload().claim("sid", 123).build(), IAM_LEAF)));
        assertRejected(() -> codec.verifyPrimary(manual(x5cHeader(IAM_LEAF.chain(), IAM.tokenType()),
            validPayload().claim("device", Map.of("arbitrary", "object")).build(), IAM_LEAF)));
    }

    @Test
    void subordinateVerificationRequiresMatchingVerifiedPrimaryIssuerUserAndSession() {
        JwtCredentialCodec iam = iam();
        JwtCredentialCodec groups = group();
        VerifiedJwtCredentialCandidate primary = iam.verifyPrimary(iam.sign(issue(ALICE, SESSION)));
        String matching = groups.sign(subordinateIssue(ALICE, SESSION, IAM_ISSUER));
        VerifiedJwtCredentialCandidate valid = groups.verify(matching);
        assertEquals(JwtCredentialProfile.Kind.SUBORDINATE, valid.kind());
        assertEquals(Optional.of(IAM_ISSUER), valid.principalIssuer());
        JwtPrincipalBinding.requireBound(primary, valid);
        assertEquals("admin", claim(valid.evidence(), "role"));
        assertRejected(() -> verifyAndBind(groups, groups.sign(subordinateIssue(BOB, SESSION, IAM_ISSUER)), primary));
        assertRejected(() -> verifyAndBind(groups, matching, valid));
    }

    @Test
    void validatesIssuerQualifiedTrustedPrimaryProfileConfiguration() {
        assertEquals(new JwtCredentialProfile.Id(IAM_ISSUER, "iam-access"), IAM.id());
        assertThrows(IllegalArgumentException.class, () -> new JwtCredentialProfile(
            GROUP.name(), GROUP.issuer(), GROUP.tokenType(), GROUP.audiences(), GROUP.kind(),
            Set.of(), GROUP.maximumLifetime(), GROUP.clockSkew(), 4096));
        assertThrows(IllegalArgumentException.class, () -> new JwtCredentialProfile(
            IAM.name(), IAM.issuer(), IAM.tokenType(), IAM.audiences(), IAM.kind(),
            Set.of(IAM.id()), IAM.maximumLifetime(), IAM.clockSkew(), 8192));
    }

    @Test
    void actualCertificateBackedTokensStayWithinCoordinatedBudgets() {
        String primary = iam().sign(issue(ALICE, SESSION));
        String attestation = group().sign(subordinateIssue(ALICE, SESSION, IAM_ISSUER));
        String service = service(FINANCE_A).sign(JwtIssueRequest.service(
            new ServiceIdentity("finance", "finance-shard-0"), "s", NOW.minusSeconds(1), NOW.minusSeconds(1),
            NOW.plusSeconds(30)));
        assertTrue(primary.length() <= 8192, () -> "primary " + primary.length());
        assertTrue(attestation.length() <= 4096, () -> "attestation " + attestation.length());
        assertTrue(service.length() <= 4096, () -> "service " + service.length());
        PkixTestCertificates.Issued chained = PkixTestCertificates.withIntermediate(CA,
            PkixTestCertificates.iamSigner("iam-main"), CERT_NBF, CERT_EXP);
        String withIntermediate = new JwtCredentialCodec(IAM, chained.signing(iamTrust(), CLOCK), CLOCK)
            .sign(issue(ALICE, SESSION));
        assertTrue(withIntermediate.length() <= 8192, () -> "intermediate " + withIntermediate.length());
        assertEquals(ALICE, new JwtCredentialCodec(IAM, chained.verifying(iamTrust(), CLOCK), CLOCK)
            .verifyPrimary(withIntermediate).userId());
    }

    @Test
    void unusedExpiredTrustAnchorDoesNotRejectALiveCaPath() {
        PkixTestCertificates.Authority expired = PkixTestCertificates.ca(CERT_NBF, NOW.minus(Duration.ofMinutes(1)));
        PkixTrust dual = new PkixTrust(List.of(expired.certificate(), CA.certificate()),
            PkixTestCertificates.iamPolicy());
        JwtCredentialCodec verifier = new JwtCredentialCodec(IAM, IAM_LEAF.verifying(dual, CLOCK), CLOCK);
        assertEquals(ALICE, verifier.verifyPrimary(iam().sign(issue(ALICE, SESSION))).userId());
    }

    @Test
    void usedTrustAnchorExpiryDoesNotUseJwtSkew() throws Exception {
        Instant caExpiry = NOW;
        PkixTestCertificates.Authority expiring = PkixTestCertificates.ca(CERT_NBF, caExpiry);
        PkixTestCertificates.Issued leaf = PkixTestCertificates.issue(expiring, PkixTestCertificates.iamSigner("iam-main"),
            CERT_NBF, CERT_EXP);
        PkixTrust trust = expiring.trust(PkixTestCertificates.iamPolicy());
        String token = manual(x5cHeader(leaf.chain(), IAM.tokenType()), validPayload().build(), leaf);
        Clock before = Clock.fixed(NOW.minusSeconds(1), ZoneOffset.UTC);
        assertEquals(ALICE, new JwtCredentialCodec(IAM, leaf.verifying(trust, before), before).verifyPrimary(token)
            .userId());
        Clock atExpiry = Clock.fixed(NOW, ZoneOffset.UTC);
        JwtCredentialCodec at = new JwtCredentialCodec(IAM, leaf.verifying(trust, atExpiry), atExpiry);
        assertRejected(() -> at.verifyPrimary(token));
        Clock after = Clock.fixed(NOW.plusSeconds(1), ZoneOffset.UTC);
        JwtCredentialCodec later = new JwtCredentialCodec(IAM, leaf.verifying(trust, after), after);
        assertRejected(() -> later.verifyPrimary(token));
        assertRejected(() -> later.verifyPrimary(token));
    }

    @Test
    void leafExpiryAtNotAfterIsRejectedWithoutJwtSkew() throws Exception {
        Instant leafExpiry = NOW;
        PkixTestCertificates.Issued leaf = PkixTestCertificates.issue(CA, PkixTestCertificates.iamSigner("iam-main"),
            CERT_NBF, leafExpiry);
        PkixTrust trust = iamTrust();
        Clock before = Clock.fixed(NOW.minusSeconds(1), ZoneOffset.UTC);
        String token = manual(x5cHeader(leaf.chain(), IAM.tokenType()), validPayload().build(), leaf);
        assertEquals(ALICE, new JwtCredentialCodec(IAM, leaf.verifying(trust, before), before).verifyPrimary(token)
            .userId());
        JwtCredentialCodec atExpiry = new JwtCredentialCodec(IAM, leaf.verifying(trust, CLOCK), CLOCK);
        assertRejected(() -> atExpiry.verifyPrimary(token));
    }

    @Test
    void warmedPathCacheRejectsWhenClockMovesBeforeNotBefore() throws Exception {
        Instant leafNbf = NOW;
        PkixTestCertificates.Issued leaf = PkixTestCertificates.issue(CA, PkixTestCertificates.iamSigner("iam-main"),
            leafNbf, CERT_EXP);
        MutableClock clock = new MutableClock(NOW);
        JwtCredentialCodec verifier = new JwtCredentialCodec(IAM, leaf.verifying(iamTrust(), clock), clock);
        String token = manual(x5cHeader(leaf.chain(), IAM.tokenType()), validPayload().build(), leaf);
        assertEquals(ALICE, verifier.verifyPrimary(token).userId());
        clock.now = NOW.minusSeconds(1);
        assertRejected(() -> verifier.verifyPrimary(token));
    }

    @Test
    void signerNameParsesIamPurposeWithoutConstructorPolicy() {
        JwtSignerName refresh = JwtSignerName.parse(URI.create("urn:sharewise:signer:iam:refresh:iam-main"));
        assertEquals("iam", refresh.category());
        assertEquals("refresh", refresh.purpose());
        assertFalse(PkixTestCertificates.iamPolicy().matches(refresh));
        assertTrue(PkixTestCertificates.iamPolicy().matches(PkixTestCertificates.iamSigner("iam-main")));
    }

    @Test
    void chainCountAndDerLimitsRejectOversizedInputs() throws Exception {
        String der = java.util.Base64.getEncoder().encodeToString(IAM_LEAF.chain().getFirst().getEncoded());
        assertThrows(JwtCredentialException.class, () -> PkixCertificates.parseX5c(List.of(der, der, der, der)));
        assertThrows(JwtCredentialException.class, () -> PkixCertificates.parseDer(new byte[PkixTrust.MAX_CERTIFICATE_DER_BYTES + 1]));
        PkixTestCertificates.Issued chained = PkixTestCertificates.withIntermediate(CA,
            PkixTestCertificates.iamSigner("iam-main"), CERT_NBF, CERT_EXP);
        assertEquals(ALICE, new JwtCredentialCodec(IAM, chained.verifying(iamTrust(), CLOCK), CLOCK)
            .verifyPrimary(new JwtCredentialCodec(IAM, chained.signing(iamTrust(), CLOCK), CLOCK)
                .sign(issue(ALICE, SESSION))).userId());
    }

    @Test
    void expiredUsedTrustAnchorRejectsAStillValidLeaf() throws Exception {
        Instant caExpiry = NOW.minus(Duration.ofMinutes(1));
        PkixTestCertificates.Authority expired = PkixTestCertificates.ca(CERT_NBF, caExpiry);
        PkixTestCertificates.Issued leaf = PkixTestCertificates.issue(expired, PkixTestCertificates.iamSigner("iam-main"),
            CERT_NBF, CERT_EXP);
        PkixTrust trust = expired.trust(PkixTestCertificates.iamPolicy());
        String token = manual(x5cHeader(leaf.chain(), IAM.tokenType()), validPayload().build(), leaf);
        JwtCredentialCodec verifier = new JwtCredentialCodec(IAM, leaf.verifying(trust, CLOCK), CLOCK);
        assertRejected(() -> verifier.verifyPrimary(token));
        PkixTrust dual = new PkixTrust(List.of(expired.certificate(), CA.certificate()),
            PkixTestCertificates.iamPolicy());
        assertRejected(() -> new JwtCredentialCodec(IAM, leaf.verifying(dual, CLOCK), CLOCK).verifyPrimary(token));
        assertThrows(IllegalStateException.class, () -> new JwtCredentialCodec(IAM, leaf.signing(trust, CLOCK), CLOCK)
            .sign(issue(ALICE, SESSION)));
    }

    @Test
    void invalidInputsAndConfigurationFailBeforeSigningOrTrustPublication() {
        assertThrows(IllegalArgumentException.class, () -> new JwtCredentialProfile("x", IAM_ISSUER,
            "x+jwt", Set.of(), JwtCredentialProfile.Kind.PRIMARY, Set.of(), Duration.ofMinutes(5), Duration.ZERO, 4096));
        assertThrows(IllegalArgumentException.class, () -> new PkixTrust(List.of(), PkixTestCertificates.iamPolicy()));
        assertThrows(IllegalArgumentException.class, () -> new JwtIssueRequest(ALICE, SESSION, "id",
            NOW, NOW, NOW.plusSeconds(60), Optional.empty(), Map.of("iss", "forged")));
        assertThrows(IllegalArgumentException.class, () -> group().sign(issue(ALICE, SESSION)));
        assertThrows(IllegalArgumentException.class, () -> iam().sign(subordinateIssue(ALICE, SESSION, IAM_ISSUER)));
        assertFalse(IAM_LEAF.material().toString().contains("PRIVATE KEY"));
    }

    @Test
    void rejectsNonCanonicalCompactSignatureAlphabet() {
        String token = iam().sign(issue(ALICE, SESSION));
        assertRejected(() -> iam().verifyPrimary(token + "!"));
        assertRejected(() -> iam().verifyPrimary(token + "$"));
        assertRejected(() -> iam().verifyPrimary(token + "="));
        assertRejected(() -> group().verify(group().sign(subordinateIssue(ALICE, SESSION, IAM_ISSUER)) + "!"));
        String service = service(FINANCE_A).sign(JwtIssueRequest.service(
            new ServiceIdentity("finance", "finance-shard-0"), "s", NOW.minusSeconds(1), NOW.minusSeconds(1),
            NOW.plusSeconds(30)));
        assertRejected(() -> service(FINANCE_A).verify(service + "="));
        assertRejected(() -> iam().verifyPrimary(unusedBitMutation(token)));
        assertRejected(() -> group().verify(unusedBitMutation(
            group().sign(subordinateIssue(ALICE, SESSION, IAM_ISSUER)))));
        assertRejected(() -> service(FINANCE_A).verify(unusedBitMutation(service)));
    }

    @Test
    void rejectsActualRs256Token() throws Exception {
        KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
        generator.initialize(2048);
        KeyPair rsa = generator.generateKeyPair();
        SignedJWT signed = new SignedJWT(new JWSHeader.Builder(JWSAlgorithm.RS256)
            .type(new JOSEObjectType(IAM.tokenType())).x509CertChain(x5c(IAM_LEAF.chain())).build(),
            validPayload().build());
        signed.sign(new RSASSASigner((RSAPrivateKey) rsa.getPrivate()));
        assertRejected(() -> iam().verifyPrimary(signed.serialize()));
    }

    private static VerifiedJwtCredentialCandidate verifyAndBind(JwtCredentialCodec codec, String token,
                                                                 VerifiedJwtCredentialCandidate primary) {
        VerifiedJwtCredentialCandidate candidate = codec.verify(token);
        JwtPrincipalBinding.requireBound(primary, candidate);
        return candidate;
    }

    private static JwtCredentialCodec iam() {
        return new JwtCredentialCodec(IAM, IAM_LEAF.signing(iamTrust(), CLOCK), CLOCK);
    }

    private static JwtCredentialCodec group() {
        return new JwtCredentialCodec(GROUP, GROUP_LEAF.signing(CA.trust(PkixTestCertificates.groupsPolicy()), CLOCK), CLOCK);
    }

    private static JwtCredentialCodec service(PkixTestCertificates.Issued issued) {
        return new JwtCredentialCodec(FINANCE_SERVICE, issued.signing(
            CA.trust(JwtSignerPolicy.service("finance")), CLOCK), CLOCK);
    }

    private static PkixTrust iamTrust() {
        return CA.trust(PkixTestCertificates.iamPolicy());
    }

    private static String claim(AuthorizationCredential credential, String name) {
        return credential.claims().stream().filter(c -> c.type().equals(name)).findFirst().orElseThrow().value();
    }

    private static JwtIssueRequest issue(UUID subject, String session) {
        return new JwtIssueRequest(subject, session, "test-token-1", NOW.minusSeconds(1),
            NOW.minusSeconds(1), NOW.plusSeconds(180), Optional.empty(), Map.of("device", "desktop"));
    }

    private static JwtIssueRequest subordinateIssue(UUID subject, String session, String primaryIssuer) {
        return new JwtIssueRequest(subject, session, "group-token-1", NOW.minusSeconds(1),
            NOW.minusSeconds(1), NOW.plusSeconds(90), Optional.of(primaryIssuer), Map.of("role", "admin"));
    }

    private static JWTClaimsSet.Builder validPayload() {
        return new JWTClaimsSet.Builder().issuer(IAM_ISSUER).subject(ALICE.toString())
            .audience("sw-api-v1").issueTime(Date.from(NOW.minusSeconds(1)))
            .notBeforeTime(Date.from(NOW.minusSeconds(1))).expirationTime(Date.from(NOW.plusSeconds(100)))
            .jwtID("token-123").claim("sid", SESSION);
    }

    private static JWSHeader x5cHeader(List<X509Certificate> chain, String type) throws Exception {
        List<Base64> encoded = new ArrayList<>();
        for (X509Certificate certificate : chain) {
            encoded.add(Base64.encode(certificate.getEncoded()));
        }
        return new JWSHeader.Builder(JWSAlgorithm.ES256)
            .type(new JOSEObjectType(type)).x509CertChain(encoded).build();
    }

    private static List<Base64> x5c(List<X509Certificate> chain) throws Exception {
        List<Base64> encoded = new ArrayList<>();
        for (X509Certificate certificate : chain) {
            encoded.add(Base64.encode(certificate.getEncoded()));
        }
        return encoded;
    }

    private static JWSHeader header(String token) {
        try {
            return SignedJWT.parse(token).getHeader();
        } catch (Exception failure) {
            throw new AssertionError(failure);
        }
    }

    private static String manual(JWSHeader header, JWTClaimsSet claims, PkixTestCertificates.Issued issued) {
        try {
            SignedJWT jwt = new SignedJWT(header, claims);
            jwt.sign(new ECDSASigner((ECPrivateKey) issued.keyPair().getPrivate()));
            return jwt.serialize();
        } catch (Exception failure) {
            throw new AssertionError(failure);
        }
    }

    private static String b64(String value) {
        return java.util.Base64.getUrlEncoder().withoutPadding()
            .encodeToString(value.getBytes(StandardCharsets.US_ASCII));
    }

    private static String unusedBitMutation(String token) {
        int dot = token.lastIndexOf('.');
        String prefix = token.substring(0, dot + 1);
        String signature = token.substring(dot + 1);
        byte[] canonical = java.util.Base64.getUrlDecoder().decode(signature);
        String alphabet = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_";
        for (int index = 0; index < alphabet.length(); index++) {
            String candidate = signature.substring(0, signature.length() - 1) + alphabet.charAt(index);
            if (candidate.equals(signature)) {
                continue;
            }
            try {
                if (Arrays.equals(canonical, java.util.Base64.getUrlDecoder().decode(candidate))) {
                    return prefix + candidate;
                }
            } catch (IllegalArgumentException ignored) {
                // not a same-bytes mutation
            }
        }
        throw new AssertionError("unused-bit signature mutation");
    }

    private static final class MutableClock extends Clock {
        private Instant now;

        private MutableClock(Instant now) {
            this.now = now;
        }

        @Override
        public ZoneOffset getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return Clock.fixed(now, zone);
        }

        @Override
        public Instant instant() {
            return now;
        }
    }

    private static void assertRejected(Executable executable) {
        assertThrows(JwtCredentialException.class, executable);
    }
}

package de.hsh.favs.sharewise.shared.infra.security;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** File-backed signer snapshots, rotation and fail-closed reload (C8). */
class ReloadingJwtSignerTests {
    private static final Instant NOW = Instant.parse("2026-11-20T12:00:00Z");
    private static final Instant CERT_NBF = NOW.minus(Duration.ofDays(1));
    private static final Instant CERT_EXP = NOW.plus(Duration.ofDays(7));
    private static final JwtCredentialProfile PROFILE = new JwtCredentialProfile(
        "iam-access", "https://iam.sharewise.test", "sw-iam-access+jwt", Set.of("sw-api-v1"),
        JwtCredentialProfile.Kind.PRIMARY, Set.of(), Duration.ofMinutes(5), Duration.ofSeconds(30), 8192);
    private static final UUID USER = UUID.fromString("40000000-4000-7000-8000-000000000001");

    @TempDir Path directory;

    @Test
    void p384SigningMaterialIsRejectedAtStartup() throws Exception {
        PkixTestCertificates.Authority ca = PkixTestCertificates.ca(CERT_NBF, CERT_EXP);
        PkixTrust trust = ca.trust(PkixTestCertificates.iamPolicy());
        PkixTestCertificates.Issued p384 = PkixTestCertificates.p384(ca, PkixTestCertificates.iamSigner("iam-main"),
            CERT_NBF, CERT_EXP);
        Path certificate = directory.resolve("leaf.pem");
        Path key = directory.resolve("key.pem");
        write(certificate, p384.certificatePem());
        write(key, p384.privateKeyPem());
        MutableClock clock = new MutableClock(NOW);
        IllegalStateException failure = assertThrows(IllegalStateException.class,
            () -> new ReloadingJwtSigner(trust, certificate, key, Duration.ofMinutes(1), clock));
        assertEquals("JWT signing material is unavailable", failure.getMessage());
        assertThrows(JwtCredentialException.class, () -> PkixPathValidator.validate(p384.chain(), trust, NOW));
        assertThrows(JwtCredentialException.class, p384::material);
    }

    @Test
    void p384ReplacementKeepsThePreviousSnapshotUntilAValidReload() throws Exception {
        PkixTestCertificates.Authority ca = PkixTestCertificates.ca(CERT_NBF, CERT_EXP);
        PkixTrust trust = ca.trust(PkixTestCertificates.iamPolicy());
        PkixTestCertificates.Issued first = PkixTestCertificates.issue(ca, PkixTestCertificates.iamSigner("iam-main"),
            CERT_NBF, CERT_EXP);
        Path certificate = directory.resolve("leaf.pem");
        Path key = directory.resolve("key.pem");
        write(certificate, first.certificatePem());
        write(key, first.privateKeyPem());
        MutableClock clock = new MutableClock(NOW);
        ReloadingJwtSigner signer = new ReloadingJwtSigner(trust, certificate, key, Duration.ofMinutes(1), clock);
        JwtCredentialCodec codec = new JwtCredentialCodec(PROFILE, signer, clock);
        String original = codec.sign(issue(NOW.plusSeconds(180)));
        PkixTestCertificates.Issued p384 = PkixTestCertificates.p384(ca, PkixTestCertificates.iamSigner("iam-main"),
            CERT_NBF, CERT_EXP);
        write(certificate, p384.certificatePem());
        write(key, p384.privateKeyPem());
        clock.now = NOW.plus(Duration.ofMinutes(1));
        String retained = codec.sign(issue(clock.now.plusSeconds(180)));
        assertEquals(USER, codec.verifyPrimary(original).userId());
        assertEquals(USER, codec.verifyPrimary(retained).userId());
        PkixTestCertificates.Issued recovered = PkixTestCertificates.issue(ca, PkixTestCertificates.iamSigner("iam-main"),
            CERT_NBF, CERT_EXP);
        write(certificate, recovered.certificatePem());
        write(key, recovered.privateKeyPem());
        clock.now = NOW.plus(Duration.ofMinutes(2));
        String current = codec.sign(issue(clock.now.plusSeconds(180)));
        assertEquals(USER, codec.verifyPrimary(retained).userId());
        assertEquals(USER, codec.verifyPrimary(current).userId());
    }

    @Test
    void missingMaterialFailsClosedAtConstruction() {
        MutableClock clock = new MutableClock(NOW);
        PkixTrust trust = PkixTestCertificates.ca(CERT_NBF, CERT_EXP).trust(PkixTestCertificates.iamPolicy());
        assertThrows(IllegalStateException.class, () -> new ReloadingJwtSigner(trust,
            directory.resolve("missing-leaf.pem"), directory.resolve("missing-key.pem"),
            Duration.ofMinutes(1), clock));
    }

    @Test
    void rotatedLeafIsUsedAfterRefreshWhilePreviousStillVerifies() throws Exception {
        PkixTestCertificates.Authority ca = PkixTestCertificates.ca(CERT_NBF, CERT_EXP);
        PkixTrust trust = ca.trust(PkixTestCertificates.iamPolicy());
        PkixTestCertificates.Issued first = PkixTestCertificates.issue(ca, PkixTestCertificates.iamSigner("iam-main"),
            CERT_NBF, CERT_EXP);
        Path certificate = directory.resolve("leaf.pem");
        Path key = directory.resolve("key.pem");
        write(certificate, first.certificatePem());
        write(key, first.privateKeyPem());
        MutableClock clock = new MutableClock(NOW);
        ReloadingJwtSigner signer = new ReloadingJwtSigner(trust, certificate, key, Duration.ofMinutes(1), clock);
        JwtCredentialCodec codec = new JwtCredentialCodec(PROFILE, signer, clock);
        String previous = codec.sign(issue(NOW.plusSeconds(180)));
        PkixTestCertificates.Issued rotated = PkixTestCertificates.issue(ca, PkixTestCertificates.iamSigner("iam-main"),
            CERT_NBF, CERT_EXP);
        write(certificate, rotated.certificatePem());
        write(key, rotated.privateKeyPem());
        clock.now = NOW.plus(Duration.ofMinutes(1));
        String current = codec.sign(issue(clock.now.plusSeconds(180)));
        JwtCredentialCodec verifier = new JwtCredentialCodec(PROFILE, first.verifying(trust, clock), clock);
        assertEquals(USER, verifier.verifyPrimary(previous).userId());
        assertEquals(USER, verifier.verifyPrimary(current).userId());
        assertEquals(USER, codec.verifyPrimary(current).userId());
    }

    @Test
    void malformedReplacementKeepsThePreviousSnapshot() throws Exception {
        PkixTestCertificates.Authority ca = PkixTestCertificates.ca(CERT_NBF, CERT_EXP);
        PkixTrust trust = ca.trust(PkixTestCertificates.iamPolicy());
        PkixTestCertificates.Issued issued = PkixTestCertificates.issue(ca, PkixTestCertificates.iamSigner("iam-main"),
            CERT_NBF, CERT_EXP);
        Path certificate = directory.resolve("leaf.pem");
        Path key = directory.resolve("key.pem");
        write(certificate, issued.certificatePem());
        write(key, issued.privateKeyPem());
        MutableClock clock = new MutableClock(NOW);
        ReloadingJwtSigner signer = new ReloadingJwtSigner(trust, certificate, key, Duration.ofMinutes(1), clock);
        JwtCredentialCodec codec = new JwtCredentialCodec(PROFILE, signer, clock);
        String original = codec.sign(issue(NOW.plusSeconds(180)));
        write(certificate, "-----BEGIN CERTIFICATE-----\nbad\n-----END CERTIFICATE-----\n");
        clock.now = NOW.plus(Duration.ofMinutes(1));
        String retained = codec.sign(issue(clock.now.plusSeconds(180)));
        assertEquals(USER, codec.verifyPrimary(original).userId());
        assertEquals(USER, codec.verifyPrimary(retained).userId());
    }

    @Test
    void foreignCaLeafIsNotLoadedAndExpiredMaterialCannotSign() throws Exception {
        PkixTestCertificates.Authority ca = PkixTestCertificates.ca(CERT_NBF, CERT_EXP);
        PkixTrust trust = ca.trust(PkixTestCertificates.iamPolicy());
        Instant shortExp = NOW.plus(Duration.ofMinutes(3));
        PkixTestCertificates.Issued issued = PkixTestCertificates.issue(ca, PkixTestCertificates.iamSigner("iam-main"),
            CERT_NBF, shortExp);
        Path certificate = directory.resolve("leaf.pem");
        Path key = directory.resolve("key.pem");
        write(certificate, issued.certificatePem());
        write(key, issued.privateKeyPem());
        MutableClock clock = new MutableClock(NOW);
        ReloadingJwtSigner signer = new ReloadingJwtSigner(trust, certificate, key, Duration.ofMinutes(1), clock);
        JwtCredentialCodec codec = new JwtCredentialCodec(PROFILE, signer, clock);
        PkixTestCertificates.Authority other = PkixTestCertificates.ca(CERT_NBF, CERT_EXP);
        PkixTestCertificates.Issued foreign = PkixTestCertificates.issue(other, PkixTestCertificates.iamSigner("iam-main"),
            CERT_NBF, CERT_EXP);
        write(certificate, foreign.certificatePem());
        write(key, foreign.privateKeyPem());
        clock.now = NOW.plus(Duration.ofMinutes(1));
        assertEquals(USER, codec.verifyPrimary(codec.sign(issue(clock.now.plusSeconds(60)))).userId());
        clock.now = shortExp;
        assertThrows(IllegalStateException.class, () -> codec.sign(issue(clock.now.plusSeconds(30))));
        PkixTestCertificates.Issued recovered = PkixTestCertificates.issue(ca, PkixTestCertificates.iamSigner("iam-main"),
            CERT_NBF, CERT_EXP);
        write(certificate, recovered.certificatePem());
        write(key, recovered.privateKeyPem());
        assertThrows(IllegalStateException.class, () -> codec.sign(issue(clock.now.plusSeconds(30))));
        clock.now = shortExp.plusSeconds(30);
        assertEquals(USER, codec.verifyPrimary(codec.sign(issue(clock.now.plusSeconds(180)))).userId());
    }

    @Test
    void mixedGenerationFilesKeepThePreviousSnapshot() throws Exception {
        PkixTestCertificates.Authority ca = PkixTestCertificates.ca(CERT_NBF, CERT_EXP);
        PkixTrust trust = ca.trust(PkixTestCertificates.iamPolicy());
        PkixTestCertificates.Issued first = PkixTestCertificates.issue(ca, PkixTestCertificates.iamSigner("iam-main"),
            CERT_NBF, CERT_EXP);
        PkixTestCertificates.Issued second = PkixTestCertificates.issue(ca, PkixTestCertificates.iamSigner("iam-main"),
            CERT_NBF, CERT_EXP);
        Path certificate = directory.resolve("leaf.pem");
        Path key = directory.resolve("key.pem");
        write(certificate, first.certificatePem());
        write(key, first.privateKeyPem());
        MutableClock clock = new MutableClock(NOW);
        ReloadingJwtSigner signer = new ReloadingJwtSigner(trust, certificate, key, Duration.ofMinutes(1), clock);
        JwtCredentialCodec codec = new JwtCredentialCodec(PROFILE, signer, clock);
        String original = codec.sign(issue(NOW.plusSeconds(180)));
        write(certificate, first.certificatePem());
        write(key, second.privateKeyPem());
        clock.now = NOW.plus(Duration.ofMinutes(1));
        String retained = codec.sign(issue(clock.now.plusSeconds(180)));
        assertEquals(USER, codec.verifyPrimary(original).userId());
        assertEquals(USER, codec.verifyPrimary(retained).userId());
    }

    @Test
    void concurrentSignAndVerifySurviveAMatchingReload() throws Exception {
        PkixTestCertificates.Authority ca = PkixTestCertificates.ca(CERT_NBF, CERT_EXP);
        PkixTrust trust = ca.trust(PkixTestCertificates.iamPolicy());
        PkixTestCertificates.Issued first = PkixTestCertificates.issue(ca, PkixTestCertificates.iamSigner("iam-main"),
            CERT_NBF, CERT_EXP);
        Path certificate = directory.resolve("leaf.pem");
        Path key = directory.resolve("key.pem");
        write(certificate, first.certificatePem());
        write(key, first.privateKeyPem());
        MutableClock clock = new MutableClock(NOW);
        ReloadingJwtSigner signer = new ReloadingJwtSigner(trust, certificate, key, Duration.ofMinutes(1), clock);
        JwtCredentialCodec codec = new JwtCredentialCodec(PROFILE, signer, clock);
        PkixTestCertificates.Issued rotated = PkixTestCertificates.issue(ca, PkixTestCertificates.iamSigner("iam-main"),
            CERT_NBF, CERT_EXP);
        write(certificate, rotated.certificatePem());
        write(key, rotated.privateKeyPem());
        clock.now = NOW.plus(Duration.ofMinutes(1));
        int workers = 8;
        CyclicBarrier start = new CyclicBarrier(workers);
        CountDownLatch done = new CountDownLatch(workers);
        AtomicInteger failures = new AtomicInteger();
        for (int i = 0; i < workers; i++) {
            Thread.ofVirtual().start(() -> {
                try {
                    start.await(5, TimeUnit.SECONDS);
                    String token = codec.sign(issue(clock.now.plusSeconds(180)));
                    assertEquals(USER, codec.verifyPrimary(token).userId());
                } catch (Exception failure) {
                    failures.incrementAndGet();
                } finally {
                    done.countDown();
                }
            });
        }
        assertTrue(done.await(10, TimeUnit.SECONDS));
        assertEquals(0, failures.get());
    }

    @Test
    void failedReloadWithoutUsableSnapshotWaitsForRetryBeforeReadingAgain() throws Exception {
        PkixTestCertificates.Authority ca = PkixTestCertificates.ca(CERT_NBF, CERT_EXP);
        PkixTrust trust = ca.trust(PkixTestCertificates.iamPolicy());
        Instant shortExp = NOW.plus(Duration.ofMinutes(3));
        PkixTestCertificates.Issued issued = PkixTestCertificates.issue(ca, PkixTestCertificates.iamSigner("iam-main"),
            CERT_NBF, shortExp);
        Path certificate = directory.resolve("leaf.pem");
        Path key = directory.resolve("key.pem");
        write(certificate, issued.certificatePem());
        write(key, issued.privateKeyPem());
        MutableClock clock = new MutableClock(NOW);
        ReloadingJwtSigner signer = new ReloadingJwtSigner(trust, certificate, key, Duration.ofMinutes(1), clock);
        JwtCredentialCodec codec = new JwtCredentialCodec(PROFILE, signer, clock);
        write(certificate, "-----BEGIN CERTIFICATE-----\nbad\n-----END CERTIFICATE-----\n");
        clock.now = shortExp;
        assertThrows(IllegalStateException.class, () -> codec.sign(issue(clock.now.plusSeconds(30))));
        PkixTestCertificates.Issued recovered = PkixTestCertificates.issue(ca, PkixTestCertificates.iamSigner("iam-main"),
            CERT_NBF, CERT_EXP);
        write(certificate, recovered.certificatePem());
        write(key, recovered.privateKeyPem());
        assertThrows(IllegalStateException.class, () -> codec.sign(issue(clock.now.plusSeconds(30))));
        clock.now = shortExp.plusSeconds(30);
        assertEquals(USER, codec.verifyPrimary(codec.sign(issue(clock.now.plusSeconds(180)))).userId());
    }

    private static JwtIssueRequest issue(Instant expires) {
        Instant issued = expires.minusSeconds(180);
        return new JwtIssueRequest(USER, "session", "reloading-token", issued, issued, expires, Optional.empty(),
            Map.of());
    }

    private static void write(Path file, String pem) throws Exception {
        Files.writeString(file, pem);
    }

    private static final class MutableClock extends Clock {
        private Instant now;

        private MutableClock(Instant now) {
            this.now = now;
        }

        @Override public ZoneOffset getZone() {
            return ZoneOffset.UTC;
        }

        @Override public Clock withZone(ZoneId zone) {
            return Clock.fixed(now, zone);
        }

        @Override public Instant instant() {
            return now;
        }
    }
}

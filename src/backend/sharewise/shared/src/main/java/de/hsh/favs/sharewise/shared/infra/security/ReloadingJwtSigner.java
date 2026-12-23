package de.hsh.favs.sharewise.shared.infra.security;

import java.nio.file.Path;
import java.security.interfaces.ECPrivateKey;
import java.security.cert.X509Certificate;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtClaimsSet;

/**
 * File-backed JWT signer that reloads a matching certificate chain and private key
 * as one immutable snapshot.
 *
 * <p>Verification trust anchors are loaded separately and are not mixed with a
 * new private key. Expired material cannot be used; a previously valid snapshot
 * may serve a transient incomplete replacement. Refresh is single-flight: a
 * failed load retries after a short delay even when no snapshot is usable, and
 * signing never revalidates the PKIX path per token.
 */
public final class ReloadingJwtSigner implements JwtSignatureService {
    private static final Logger LOG = LoggerFactory.getLogger(ReloadingJwtSigner.class);

    private final PkixTrust trust;
    private final Path certificateFile;
    private final Path privateKeyFile;
    private final Duration refresh;
    private final Clock clock;
    private final PkixJwtSignatureService verifier;
    private final AtomicReference<Snapshot> snapshot = new AtomicReference<>();
    private final Object refreshLock = new Object();

    public ReloadingJwtSigner(PkixTrust trust, Path certificateFile, Path privateKeyFile,
            Duration refresh, Clock clock) {
        this.trust = Objects.requireNonNull(trust, "trust");
        this.certificateFile = Objects.requireNonNull(certificateFile, "certificateFile");
        this.privateKeyFile = Objects.requireNonNull(privateKeyFile, "privateKeyFile");
        this.refresh = Objects.requireNonNull(refresh, "refresh");
        this.clock = Objects.requireNonNull(clock, "clock");
        if (refresh.compareTo(Duration.ofMinutes(1)) < 0 || refresh.compareTo(Duration.ofMinutes(5)) > 0) {
            throw new IllegalArgumentException("Signer refresh interval must be between 1 and 5 minutes");
        }
        this.verifier = new PkixJwtSignatureService(trust, clock);
        Snapshot loaded = load(clock.instant()).orElseThrow(() ->
            new IllegalStateException("JWT signing material is unavailable"));
        snapshot.set(loaded);
    }

    @Override
    public String sign(String tokenType, JwtClaimsSet claims) {
        return current().service.sign(tokenType, claims);
    }

    @Override
    public Jwt verify(String token, String expectedType) {
        return verifier.verify(token, expectedType);
    }

    private Snapshot current() {
        Instant now = clock.instant();
        Snapshot present = snapshot.get();
        // Fast path: within the refresh window, never re-run PKIX per signature.
        if (present != null && now.isBefore(present.refreshAt)) {
            if (usable(present, now)) {
                return present;
            }
            throw new IllegalStateException("JWT signing material is expired");
        }
        synchronized (refreshLock) {
            now = clock.instant();
            present = snapshot.get();
            if (present != null && now.isBefore(present.refreshAt)) {
                if (usable(present, now)) {
                    return present;
                }
                throw new IllegalStateException("JWT signing material is expired");
            }
            Optional<Snapshot> reloaded = load(now);
            if (reloaded.isPresent()) {
                snapshot.set(reloaded.get());
                return reloaded.get();
            }
            // Failed load still advances refreshAt so the next attempt waits retryDelay.
            Instant retryAt = now.plus(retryDelay());
            if (present != null && usable(present, now)) {
                LOG.warn("JWT signing material reload failed; retaining the previous snapshot");
                snapshot.set(new Snapshot(present.service(), present.material(), retryAt, present.notBefore(),
                    present.notAfter()));
                return present;
            }
            if (present != null) {
                snapshot.set(new Snapshot(present.service(), present.material(), retryAt, present.notBefore(),
                    present.notAfter()));
                throw new IllegalStateException("JWT signing material is expired");
            }
            throw new IllegalStateException("JWT signing material is unavailable");
        }
    }

    private Duration retryDelay() {
        Duration delay = Duration.ofSeconds(30);
        return delay.compareTo(refresh) < 0 ? delay : refresh;
    }

    private static boolean usable(Snapshot present, Instant now) {
        return !now.isBefore(present.notBefore) && now.isBefore(present.notAfter);
    }

    private Optional<Snapshot> load(Instant now) {
        try {
            List<X509Certificate> certificates = new ArrayList<>(PkixCertificates.readPem(certificateFile));
            Set<X509Certificate> anchors = new HashSet<>(trust.anchors());
            // Signing snapshots never include the trust root; verifiers load anchors separately.
            certificates.removeIf(anchors::contains);
            if (certificates.isEmpty() || certificates.size() > PkixTrust.MAX_CHAIN_CERTIFICATES) {
                return Optional.empty();
            }
            ECPrivateKey key = EcPemKeyLoader.privateKey(privateKeyFile);
            JwtSignerName signer = PkixCertificates.signerName(certificates.getFirst());
            SigningMaterial material = new SigningMaterial(key, certificates, signer);
            if (now.isBefore(material.notBefore()) || !now.isBefore(material.notAfter())) {
                return Optional.empty();
            }
            CertificateValidationCache.Validated validated = PkixPathValidator.validate(material.chain(), trust, now);
            PkixJwtSignatureService service = new PkixJwtSignatureService(trust, material, clock);
            return Optional.of(new Snapshot(service, material, now.plus(refresh), validated.notBefore(),
                validated.notAfter()));
        } catch (RuntimeException failure) {
            LOG.warn("JWT signing material could not be loaded ({})", failure.getClass().getSimpleName());
            return Optional.empty();
        }
    }

    private record Snapshot(PkixJwtSignatureService service, SigningMaterial material, Instant refreshAt,
            Instant notBefore, Instant notAfter) { }
}

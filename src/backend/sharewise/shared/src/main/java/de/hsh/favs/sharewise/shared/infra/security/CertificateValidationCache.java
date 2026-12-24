package de.hsh.favs.sharewise.shared.infra.security;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.cert.X509Certificate;
import java.time.Instant;
import java.util.HexFormat;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Bounded cache of successful PKIX path validation for an exact chain and trust policy.
 *
 * <p>Entries cannot outlive certificate or trust-anchor validity. JWT signatures and
 * claim times are always rechecked at admission.
 */
final class CertificateValidationCache {
    static final int MAX_ENTRIES = 256;

    private final ConcurrentHashMap<String, Entry> entries = new ConcurrentHashMap<>();

    record Validated(X509Certificate leaf, JwtSignerName signer, Instant notBefore, Instant notAfter) { }

    Optional<Validated> get(String key, Instant now) {
        Objects.requireNonNull(key, "key");
        Objects.requireNonNull(now, "now");
        Entry entry = entries.get(key);
        if (entry == null) {
            return Optional.empty();
        }
        if (now.isBefore(entry.validated.notBefore()) || !now.isBefore(entry.validated.notAfter())) {
            entries.remove(key, entry);
            return Optional.empty();
        }
        return Optional.of(entry.validated);
    }

    void put(String key, Validated validated, Instant now) {
        Objects.requireNonNull(key, "key");
        Objects.requireNonNull(validated, "validated");
        Objects.requireNonNull(now, "now");
        if (now.isBefore(validated.notBefore()) || !now.isBefore(validated.notAfter())) {
            return;
        }
        if (entries.size() >= MAX_ENTRIES) {
            entries.clear();
        }
        entries.put(key, new Entry(validated));
    }

    void invalidate() {
        entries.clear();
    }

    static String key(List<X509Certificate> chain, PkixTrust trust) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            for (X509Certificate certificate : chain) {
                digest.update(certificate.getEncoded());
            }
            for (X509Certificate anchor : trust.anchors()) {
                digest.update(anchor.getEncoded());
            }
            digest.update(trust.policy().category().getBytes(StandardCharsets.US_ASCII));
            digest.update(trust.policy().purpose().getBytes(StandardCharsets.US_ASCII));
            return HexFormat.of().formatHex(digest.digest());
        } catch (Exception failure) {
            throw new JwtCredentialException();
        }
    }

    private record Entry(Validated validated) { }
}

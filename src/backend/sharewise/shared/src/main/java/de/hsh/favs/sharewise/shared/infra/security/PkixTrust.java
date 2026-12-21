package de.hsh.favs.sharewise.shared.infra.security;

import java.security.cert.X509Certificate;
import java.time.Duration;
import java.util.List;
import java.util.Objects;

/**
 * Credential Signing CA trust and the signer-purpose policy for one JWT profile.
 *
 * <p>Anchors are independent of token-supplied chains. A matching leaf is not a permission.
 */
public record PkixTrust(List<X509Certificate> anchors, JwtSignerPolicy policy, Duration clockSkew) {

    public static final int MAX_CHAIN_CERTIFICATES = 3;
    public static final int MAX_CERTIFICATE_DER_BYTES = 2_048;

    /** Copies anchors and rejects empty or mismatched trust. */
    public PkixTrust {
        Objects.requireNonNull(policy, "policy");
        Objects.requireNonNull(clockSkew, "clockSkew");
        if (clockSkew.isNegative() || clockSkew.compareTo(Duration.ofMinutes(1)) > 0) {
            throw new IllegalArgumentException("PKIX clock skew must be between zero and one minute");
        }
        anchors = List.copyOf(Objects.requireNonNull(anchors, "anchors"));
        if (anchors.isEmpty()) {
            throw new IllegalArgumentException("PKIX trust requires a Credential Signing CA");
        }
        anchors.forEach(anchor -> Objects.requireNonNull(anchor, "trust anchor"));
    }
}

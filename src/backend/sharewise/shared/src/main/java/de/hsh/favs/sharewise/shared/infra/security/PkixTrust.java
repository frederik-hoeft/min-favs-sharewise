package de.hsh.favs.sharewise.shared.infra.security;

import java.security.cert.X509Certificate;
import java.util.List;
import java.util.Objects;

/**
 * Credential Signing CA trust and the signer-purpose policy for one JWT profile.
 *
 * <p>Anchors are independent of token-supplied chains. A matching leaf is not a permission.
 * JWT clock skew belongs on the credential profile, not this path-trust object.
 */
public record PkixTrust(List<X509Certificate> anchors, JwtSignerPolicy policy) {

    /** Leaf plus at most two intermediates; the trust root is never taken from the token. */
    public static final int MAX_CHAIN_CERTIFICATES = 3;
    /** Caps attacker-controlled x5c parsing; larger DERs are not needed for P-256 leaves. */
    public static final int MAX_CERTIFICATE_DER_BYTES = 2_048;

    /** Copies anchors and rejects empty or mismatched trust. */
    public PkixTrust {
        Objects.requireNonNull(policy, "policy");
        anchors = List.copyOf(Objects.requireNonNull(anchors, "anchors"));
        if (anchors.isEmpty()) {
            throw new IllegalArgumentException("PKIX trust requires a Credential Signing CA");
        }
        anchors.forEach(anchor -> Objects.requireNonNull(anchor, "trust anchor"));
    }
}

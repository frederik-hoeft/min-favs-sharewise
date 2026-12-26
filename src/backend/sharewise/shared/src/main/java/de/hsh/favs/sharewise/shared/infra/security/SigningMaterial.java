package de.hsh.favs.sharewise.shared.infra.security;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.Signature;
import java.security.cert.X509Certificate;
import java.security.interfaces.ECPrivateKey;
import java.security.interfaces.ECPublicKey;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * Immutable matching private key and certificate chain used to sign one JWT generation.
 *
 * <p>The chain is leaf-first and omits the trust root. The leaf public key must match
 * the private key, and the leaf SAN must equal {@link #signer()}.
 */
public record SigningMaterial(ECPrivateKey privateKey, List<X509Certificate> chain, JwtSignerName signer) {
    /**
     * Fixed non-secret challenge signed and verified to prove key correspondence.
     * These bytes are an internal test message, not credential material.
     */
    private static final byte[] KEY_CORRESPONDENCE_CHALLENGE = "SW-JWT".getBytes(StandardCharsets.US_ASCII);

    /** Copies the chain and checks key correspondence and signer identity. */
    public SigningMaterial {
        Objects.requireNonNull(privateKey, "privateKey");
        Objects.requireNonNull(signer, "signer");
        chain = List.copyOf(Objects.requireNonNull(chain, "chain"));
        if (chain.isEmpty() || chain.size() > PkixTrust.MAX_CHAIN_CERTIFICATES) {
            throw new IllegalArgumentException("Signing chain must contain the leaf and at most two intermediates");
        }
        X509Certificate leaf = chain.getFirst();
        if (!(leaf.getPublicKey() instanceof ECPublicKey publicKey) || !matches(privateKey, publicKey)) {
            throw new IllegalArgumentException("Signing certificate does not match the private key");
        }
        JwtSignerName certified = PkixCertificates.signerName(leaf);
        if (!signer.equals(certified)) {
            throw new IllegalArgumentException("Signing certificate SAN does not match the configured signer");
        }
        PkixPathValidator.requireSigningLeaf(leaf);
    }

    /** Leaf used as the JWS signing certificate. */
    public X509Certificate leaf() {
        return chain.getFirst();
    }

    /** Instant after which this material must not issue or verify as a signer. */
    public Instant notAfter() {
        Instant expiry = leaf().getNotAfter().toInstant();
        for (X509Certificate certificate : chain) {
            Instant candidate = certificate.getNotAfter().toInstant();
            if (candidate.isBefore(expiry)) {
                expiry = candidate;
            }
        }
        return expiry;
    }

    /** Instant at which this material becomes valid. */
    public Instant notBefore() {
        Instant start = leaf().getNotBefore().toInstant();
        for (X509Certificate certificate : chain) {
            Instant candidate = certificate.getNotBefore().toInstant();
            if (candidate.isAfter(start)) {
                start = candidate;
            }
        }
        return start;
    }

    /** Defensive copy of the leaf-first chain for a JWS {@code x5c} header. */
    public List<X509Certificate> x5c() {
        return new ArrayList<>(chain);
    }

    private static boolean matches(ECPrivateKey privateKey, ECPublicKey publicKey) {
        try {
            Signature proof = Signature.getInstance("SHA256withECDSA");
            proof.initSign(privateKey);
            proof.update(KEY_CORRESPONDENCE_CHALLENGE);
            byte[] signed = proof.sign();
            proof.initVerify(publicKey);
            proof.update(KEY_CORRESPONDENCE_CHALLENGE);
            return proof.verify(signed);
        } catch (GeneralSecurityException failure) {
            return false;
        }
    }
}

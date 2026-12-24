package de.hsh.favs.sharewise.shared.infra.security;

import com.nimbusds.jose.jwk.Curve;
import java.security.cert.CertPath;
import java.security.cert.CertPathValidator;
import java.security.cert.CertificateFactory;
import java.security.cert.CertificateParsingException;
import java.security.cert.PKIXCertPathValidatorResult;
import java.security.cert.PKIXParameters;
import java.security.cert.TrustAnchor;
import java.security.cert.X509Certificate;
import java.security.interfaces.ECPublicKey;
import java.time.Instant;
import java.util.Date;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** PKIX path validation and leaf purpose checks for credential-signing certificates. */
final class PkixPathValidator {
    /** TLS serverAuth EKU; a credential-signing leaf must not present it. */
    private static final String SERVER_AUTH = "1.3.6.1.5.5.7.3.1";
    /** TLS clientAuth EKU; a credential-signing leaf must not present it. */
    private static final String CLIENT_AUTH = "1.3.6.1.5.5.7.3.2";

    private PkixPathValidator() {
    }

    static CertificateValidationCache.Validated validate(List<X509Certificate> chain, PkixTrust trust, Instant now) {
        X509Certificate leaf = chain.getFirst();
        requireSigningLeaf(leaf);
        JwtSignerName signer = PkixCertificates.signerName(leaf);
        if (!trust.policy().matches(signer)) {
            throw new JwtCredentialException();
        }
        requireValidity(chain, now);
        X509Certificate usedAnchor;
        try {
            CertificateFactory factory = CertificateFactory.getInstance("X.509");
            CertPath path = factory.generateCertPath(chain);
            Set<TrustAnchor> anchors = new HashSet<>();
            for (X509Certificate anchor : trust.anchors()) {
                anchors.add(new TrustAnchor(anchor, null));
            }
            PKIXParameters parameters = new PKIXParameters(anchors);
            parameters.setRevocationEnabled(false);
            parameters.setDate(Date.from(now));
            PKIXCertPathValidatorResult result = (PKIXCertPathValidatorResult)
                CertPathValidator.getInstance("PKIX").validate(path, parameters);
            usedAnchor = result.getTrustAnchor().getTrustedCert();
        } catch (Exception failure) {
            throw new JwtCredentialException();
        }
        if (usedAnchor == null) {
            throw new JwtCredentialException();
        }
        requireValidity(usedAnchor, now);
        Instant notBefore = latestNotBefore(chain, List.of(usedAnchor));
        Instant notAfter = earliestNotAfter(chain, List.of(usedAnchor));
        if (now.isBefore(notBefore) || !now.isBefore(notAfter)) {
            throw new JwtCredentialException();
        }
        return new CertificateValidationCache.Validated(leaf, signer, notBefore, notAfter);
    }

    static Instant latestNotBefore(List<X509Certificate> chain, List<X509Certificate> anchors) {
        Instant start = chain.getFirst().getNotBefore().toInstant();
        for (X509Certificate certificate : chain) {
            Instant candidate = certificate.getNotBefore().toInstant();
            if (candidate.isAfter(start)) {
                start = candidate;
            }
        }
        for (X509Certificate anchor : anchors) {
            Instant candidate = anchor.getNotBefore().toInstant();
            if (candidate.isAfter(start)) {
                start = candidate;
            }
        }
        return start;
    }

    static Instant earliestNotAfter(List<X509Certificate> chain, List<X509Certificate> anchors) {
        Instant expiry = chain.getFirst().getNotAfter().toInstant();
        for (X509Certificate certificate : chain) {
            Instant candidate = certificate.getNotAfter().toInstant();
            if (candidate.isBefore(expiry)) {
                expiry = candidate;
            }
        }
        for (X509Certificate anchor : anchors) {
            Instant candidate = anchor.getNotAfter().toInstant();
            if (candidate.isBefore(expiry)) {
                expiry = candidate;
            }
        }
        return expiry;
    }

    static void requireSigningLeaf(X509Certificate leaf) {
        try {
            if (leaf.getBasicConstraints() != -1) {
                throw new JwtCredentialException();
            }
            boolean[] usage = leaf.getKeyUsage();
            if (usage == null || usage.length < 1 || !usage[0]) {
                throw new JwtCredentialException();
            }
            List<String> eku = leaf.getExtendedKeyUsage();
            if (eku != null && (eku.contains(SERVER_AUTH) || eku.contains(CLIENT_AUTH))) {
                throw new JwtCredentialException();
            }
            // ES256 signing and verification accept only P-256. Key size is not a curve check.
            if (!(leaf.getPublicKey() instanceof ECPublicKey publicKey)
                || !Curve.P_256.equals(Curve.forECParameterSpec(publicKey.getParams()))) {
                throw new JwtCredentialException();
            }
        } catch (CertificateParsingException failure) {
            throw new JwtCredentialException();
        }
    }

    private static void requireValidity(List<X509Certificate> chain, Instant now) {
        for (X509Certificate certificate : chain) {
            requireValidity(certificate, now);
        }
    }

    private static void requireValidity(X509Certificate certificate, Instant now) {
        Instant notBefore = certificate.getNotBefore().toInstant();
        Instant notAfter = certificate.getNotAfter().toInstant();
        if (now.isBefore(notBefore) || !now.isBefore(notAfter)) {
            throw new JwtCredentialException();
        }
    }
}

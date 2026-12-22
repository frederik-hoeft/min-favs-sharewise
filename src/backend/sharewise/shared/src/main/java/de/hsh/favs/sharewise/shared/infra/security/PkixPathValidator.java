package de.hsh.favs.sharewise.shared.infra.security;

import java.security.cert.CertPath;
import java.security.cert.CertPathValidator;
import java.security.cert.CertificateFactory;
import java.security.cert.PKIXCertPathValidatorResult;
import java.security.cert.PKIXParameters;
import java.security.cert.TrustAnchor;
import java.security.cert.X509Certificate;
import java.time.Instant;
import java.util.Date;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** PKIX path validation and leaf purpose checks for credential-signing certificates. */
final class PkixPathValidator {
    private static final String SERVER_AUTH = "1.3.6.1.5.5.7.3.1";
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
        requireValidity(chain, now, trust.clockSkew());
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
        requireValidity(usedAnchor, now, java.time.Duration.ZERO);
        Instant notAfter = earliestNotAfter(chain, List.of(usedAnchor));
        return new CertificateValidationCache.Validated(leaf, signer, notAfter);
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
        } catch (java.security.cert.CertificateParsingException failure) {
            throw new JwtCredentialException();
        }
    }

    private static void requireValidity(List<X509Certificate> chain, Instant now, java.time.Duration skew) {
        for (X509Certificate certificate : chain) {
            requireValidity(certificate, now, skew);
        }
    }

    private static void requireValidity(X509Certificate certificate, Instant now, java.time.Duration skew) {
        Instant notBefore = certificate.getNotBefore().toInstant();
        Instant notAfter = certificate.getNotAfter().toInstant();
        if (now.plus(skew).isBefore(notBefore) || !now.minus(skew).isBefore(notAfter)) {
            throw new JwtCredentialException();
        }
    }
}

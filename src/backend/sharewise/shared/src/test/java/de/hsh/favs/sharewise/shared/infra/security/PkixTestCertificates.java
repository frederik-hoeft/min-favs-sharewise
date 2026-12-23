package de.hsh.favs.sharewise.shared.infra.security;

import java.math.BigInteger;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.SecureRandom;
import java.security.cert.X509Certificate;
import java.security.interfaces.ECPrivateKey;
import java.security.spec.ECGenParameterSpec;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.Date;
import java.util.List;
import org.bouncycastle.asn1.x500.X500Name;
import org.bouncycastle.asn1.x509.BasicConstraints;
import org.bouncycastle.asn1.x509.Extension;
import org.bouncycastle.asn1.x509.GeneralName;
import org.bouncycastle.asn1.x509.GeneralNames;
import org.bouncycastle.asn1.x509.KeyPurposeId;
import org.bouncycastle.asn1.x509.KeyUsage;
import org.bouncycastle.cert.jcajce.JcaX509CertificateConverter;
import org.bouncycastle.cert.jcajce.JcaX509v3CertificateBuilder;
import org.bouncycastle.operator.jcajce.JcaContentSignerBuilder;

/** Real P-256 credential certificates for shared JWT tests. */
public final class PkixTestCertificates {
    private static final JcaX509CertificateConverter CERTIFICATES = new JcaX509CertificateConverter();

    public static JwtSignerName iamSigner(String deployment) {
        return new JwtSignerName("iam", "access", deployment);
    }

    public static JwtSignerName groupsSigner(String deployment) {
        return new JwtSignerName("groups", "membership", deployment);
    }

    public static JwtSignerPolicy iamPolicy() {
        return new JwtSignerPolicy("iam", "access");
    }

    public static JwtSignerPolicy groupsPolicy() {
        return new JwtSignerPolicy("groups", "membership");
    }

    public record Authority(X509Certificate certificate, KeyPair keyPair) {
        public PkixTrust trust(JwtSignerPolicy policy) {
            return new PkixTrust(List.of(certificate), policy);
        }

        public String pem() {
            return PkixCertificates.toPem(List.of(certificate));
        }
    }

    public record Issued(JwtSignerName signer, List<X509Certificate> chain, KeyPair keyPair) {
        public SigningMaterial material() {
            return new SigningMaterial((ECPrivateKey) keyPair.getPrivate(), chain, signer);
        }

        public PkixJwtSignatureService signing(PkixTrust trust, Clock clock) {
            return new PkixJwtSignatureService(trust, material(), clock);
        }

        public PkixJwtSignatureService verifying(PkixTrust trust, Clock clock) {
            return new PkixJwtSignatureService(trust, clock);
        }

        public String certificatePem() {
            return PkixCertificates.toPem(chain);
        }

        public String privateKeyPem() {
            return "-----BEGIN PRIVATE KEY-----\n"
                + Base64.getMimeEncoder(64, new byte[] {'\n'}).encodeToString(keyPair.getPrivate().getEncoded())
                + "\n-----END PRIVATE KEY-----\n";
        }
    }

    public static Authority ca(Instant notBefore, Instant notAfter) {
        try {
            KeyPair pair = ec();
            X500Name name = new X500Name("CN=ShareWise Test Credential CA");
            JcaX509v3CertificateBuilder builder = new JcaX509v3CertificateBuilder(
                name, serial(), Date.from(notBefore), Date.from(notAfter), name, pair.getPublic());
            builder.addExtension(Extension.basicConstraints, true, new BasicConstraints(true));
            builder.addExtension(Extension.keyUsage, true, new KeyUsage(KeyUsage.keyCertSign | KeyUsage.cRLSign));
            return new Authority(sign(builder, pair), pair);
        } catch (Exception failure) {
            throw new IllegalStateException(failure);
        }
    }

    public static Issued issue(Authority ca, JwtSignerName signer, Instant notBefore, Instant notAfter) {
        return issue(ca, signer, notBefore, notAfter, false, false, true);
    }

    static Issued tls(Authority ca, JwtSignerName signer, Instant notBefore, Instant notAfter) {
        return issue(ca, signer, notBefore, notAfter, false, true, true);
    }

    public static Issued dnsServer(Authority ca, String dnsName, Instant notBefore, Instant notAfter) {
        try {
            KeyPair pair = ec();
            X500Name issuer = new X500Name(ca.certificate().getSubjectX500Principal().getName());
            JcaX509v3CertificateBuilder builder = new JcaX509v3CertificateBuilder(
                issuer, serial(), Date.from(notBefore), Date.from(notAfter),
                new X500Name("CN=" + dnsName), pair.getPublic());
            builder.addExtension(Extension.basicConstraints, true, new BasicConstraints(false));
            builder.addExtension(Extension.keyUsage, true, new KeyUsage(KeyUsage.digitalSignature));
            builder.addExtension(Extension.subjectAlternativeName, true,
                new GeneralNames(new GeneralName(GeneralName.dNSName, dnsName)));
            builder.addExtension(Extension.extendedKeyUsage, true,
                new org.bouncycastle.asn1.x509.ExtendedKeyUsage(KeyPurposeId.id_kp_serverAuth));
            return new Issued(PkixTestCertificates.iamSigner("transport"), List.of(sign(builder, ca.keyPair())), pair);
        } catch (Exception failure) {
            throw new IllegalStateException(failure);
        }
    }

    static Issued asCa(Authority ca, JwtSignerName signer, Instant notBefore, Instant notAfter) {
        return issue(ca, signer, notBefore, notAfter, true, false, true);
    }

    static Issued noSan(Authority ca, Instant notBefore, Instant notAfter) {
        return issue(ca, PkixTestCertificates.iamSigner("iam-main"), notBefore, notAfter, false, false, false);
    }

    static Issued withIntermediate(Authority root, JwtSignerName signer, Instant notBefore, Instant notAfter) {
        try {
            KeyPair intermediateKeys = ec();
            X500Name issuer = new X500Name(root.certificate().getSubjectX500Principal().getName());
            X500Name intermediateName = new X500Name("CN=ShareWise Test Intermediate");
            JcaX509v3CertificateBuilder intermediateBuilder = new JcaX509v3CertificateBuilder(
                issuer, serial(), Date.from(notBefore), Date.from(notAfter), intermediateName, intermediateKeys.getPublic());
            intermediateBuilder.addExtension(Extension.basicConstraints, true, new BasicConstraints(0));
            intermediateBuilder.addExtension(Extension.keyUsage, true, new KeyUsage(KeyUsage.keyCertSign | KeyUsage.cRLSign));
            X509Certificate intermediate = sign(intermediateBuilder, root.keyPair());
            KeyPair leafKeys = ec();
            X509Certificate leaf = leaf(intermediateName, intermediateKeys, signer, leafKeys, notBefore, notAfter, false, false, true);
            return new Issued(signer, List.of(leaf, intermediate), leafKeys);
        } catch (Exception failure) {
            throw new IllegalStateException(failure);
        }
    }

    private static Issued issue(Authority ca, JwtSignerName signer, Instant notBefore, Instant notAfter,
            boolean caLeaf, boolean tls, boolean san) {
        return issue(ca, signer, notBefore, notAfter, caLeaf, tls, san, "secp256r1");
    }

    /** CA-signed leaf with a matching P-384 key; valid purpose/SAN, wrong ES256 curve. */
    static Issued p384(Authority ca, JwtSignerName signer, Instant notBefore, Instant notAfter) {
        return issue(ca, signer, notBefore, notAfter, false, false, true, "secp384r1");
    }

    private static Issued issue(Authority ca, JwtSignerName signer, Instant notBefore, Instant notAfter,
            boolean caLeaf, boolean tls, boolean san, String curve) {
        try {
            KeyPair pair = ec(curve);
            X500Name issuer = new X500Name(ca.certificate().getSubjectX500Principal().getName());
            X509Certificate leaf = leaf(issuer, ca.keyPair(), signer, pair, notBefore, notAfter, caLeaf, tls, san);
            return new Issued(signer, List.of(leaf), pair);
        } catch (Exception failure) {
            throw new IllegalStateException(failure);
        }
    }

    private static X509Certificate leaf(X500Name issuer, KeyPair issuerKeys, JwtSignerName signer, KeyPair pair,
            Instant notBefore, Instant notAfter, boolean caLeaf, boolean tls, boolean san) throws Exception {
        JcaX509v3CertificateBuilder builder = new JcaX509v3CertificateBuilder(
            issuer, serial(), Date.from(notBefore), Date.from(notAfter),
            new X500Name("CN=" + signer.san()), pair.getPublic());
        builder.addExtension(Extension.basicConstraints, true, new BasicConstraints(caLeaf));
        builder.addExtension(Extension.keyUsage, true, new KeyUsage(KeyUsage.digitalSignature));
        if (san) {
            builder.addExtension(Extension.subjectAlternativeName, true,
                new GeneralNames(new GeneralName(GeneralName.uniformResourceIdentifier, signer.san().toString())));
        }
        if (tls) {
            builder.addExtension(Extension.extendedKeyUsage, true,
                new org.bouncycastle.asn1.x509.ExtendedKeyUsage(KeyPurposeId.id_kp_serverAuth));
        }
        return sign(builder, issuerKeys);
    }

    private static X509Certificate sign(JcaX509v3CertificateBuilder builder, KeyPair issuerKeys) throws Exception {
        return CERTIFICATES.getCertificate(builder.build(
            new JcaContentSignerBuilder("SHA256withECDSA").build(issuerKeys.getPrivate())));
    }

    private static KeyPair ec() throws Exception {
        return ec("secp256r1");
    }

    private static KeyPair ec(String curve) throws Exception {
        KeyPairGenerator generator = KeyPairGenerator.getInstance("EC");
        generator.initialize(new ECGenParameterSpec(curve));
        return generator.generateKeyPair();
    }

    private static BigInteger serial() {
        return new BigInteger(64, new SecureRandom()).abs();
    }
}

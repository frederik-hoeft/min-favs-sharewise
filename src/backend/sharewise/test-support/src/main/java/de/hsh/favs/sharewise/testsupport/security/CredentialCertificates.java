package de.hsh.favs.sharewise.testsupport.security;

import de.hsh.favs.sharewise.shared.infra.security.JwtSignerName;
import de.hsh.favs.sharewise.shared.infra.security.JwtSignerPolicy;
import de.hsh.favs.sharewise.shared.infra.security.PkixCertificates;
import de.hsh.favs.sharewise.shared.infra.security.PkixJwtSignatureService;
import de.hsh.favs.sharewise.shared.infra.security.PkixTrust;
import de.hsh.favs.sharewise.shared.infra.security.SigningMaterial;
import java.math.BigInteger;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.cert.X509Certificate;
import java.security.interfaces.ECPrivateKey;
import java.security.spec.ECGenParameterSpec;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Date;
import java.util.List;
import java.util.Objects;
import org.bouncycastle.asn1.x500.X500Name;
import org.bouncycastle.asn1.x509.BasicConstraints;
import org.bouncycastle.asn1.x509.Extension;
import org.bouncycastle.asn1.x509.GeneralName;
import org.bouncycastle.asn1.x509.GeneralNames;
import org.bouncycastle.asn1.x509.KeyPurposeId;
import org.bouncycastle.asn1.x509.KeyUsage;
import org.bouncycastle.cert.X509CertificateHolder;
import org.bouncycastle.cert.jcajce.JcaX509CertificateConverter;
import org.bouncycastle.cert.jcajce.JcaX509v3CertificateBuilder;
import org.bouncycastle.operator.ContentSigner;
import org.bouncycastle.operator.jcajce.JcaContentSignerBuilder;

/**
 * Generates real P-256 credential-signing CAs and purpose-specific leaves for tests.
 *
 * <p>Production never generates certificates. The factory issues leaf-first chains
 * without embedding the trust root in {@code x5c}.
 */
public final class CredentialCertificates {
    private static final JcaX509CertificateConverter CERTIFICATES = new JcaX509CertificateConverter();

    private CredentialCertificates() {
    }

    public static JwtSignerName iamSigner(String deployment) {
        return new JwtSignerName(JwtSignerName.CATEGORY_IAM, JwtSignerName.PURPOSE_ACCESS, deployment);
    }

    public static JwtSignerName groupsSigner(String deployment) {
        return new JwtSignerName(JwtSignerName.CATEGORY_GROUPS, JwtSignerName.PURPOSE_MEMBERSHIP, deployment);
    }

    public static JwtSignerPolicy iamPolicy() {
        return new JwtSignerPolicy(JwtSignerName.CATEGORY_IAM, JwtSignerName.PURPOSE_ACCESS);
    }

    public static JwtSignerPolicy groupsPolicy() {
        return new JwtSignerPolicy(JwtSignerName.CATEGORY_GROUPS, JwtSignerName.PURPOSE_MEMBERSHIP);
    }

    /** A Credential Signing CA and the clock used for its validity window. */
    public record Authority(X509Certificate certificate, KeyPair keyPair, Instant notBefore, Instant notAfter) {
        public PkixTrust trust(JwtSignerPolicy policy) {
            return new PkixTrust(List.of(certificate), policy);
        }

        public String pem() {
            return PkixCertificates.toPem(List.of(certificate));
        }
    }

    /** Issued signing leaf, optional intermediate, and matching private key. */
    public record Issued(JwtSignerName signer, X509Certificate leaf, List<X509Certificate> chain,
            KeyPair keyPair, Instant notBefore, Instant notAfter) {
        public SigningMaterial material() {
            return new SigningMaterial((ECPrivateKey) keyPair.getPrivate(), chain, signer);
        }

        public PkixJwtSignatureService signer(PkixTrust trust, Clock clock) {
            return new PkixJwtSignatureService(trust, material(), clock);
        }

        public PkixJwtSignatureService verifier(PkixTrust trust, Clock clock) {
            return new PkixJwtSignatureService(trust, clock);
        }

        public String certificatePem() {
            return PkixCertificates.toPem(chain);
        }

        public String privateKeyPem() {
            return pem("PRIVATE KEY", keyPair.getPrivate().getEncoded());
        }
    }

    public static Authority credentialCa(Instant notBefore, Instant notAfter) {
        try {
            KeyPair pair = ec();
            X500Name name = new X500Name("CN=ShareWise Credential Signing CA");
            JcaX509v3CertificateBuilder builder = new JcaX509v3CertificateBuilder(
                name, serial(), Date.from(notBefore), Date.from(notAfter), name, pair.getPublic());
            builder.addExtension(Extension.basicConstraints, true, new BasicConstraints(true));
            builder.addExtension(Extension.keyUsage, true, new KeyUsage(KeyUsage.keyCertSign | KeyUsage.cRLSign));
            X509Certificate certificate = sign(builder, pair);
            return new Authority(certificate, pair, notBefore, notAfter);
        } catch (Exception failure) {
            throw new IllegalStateException("Test CA generation failed", failure);
        }
    }

    public static Issued issue(Authority ca, JwtSignerName signer, Instant notBefore, Instant notAfter) {
        return issue(ca, signer, notBefore, notAfter, false, false, false);
    }

    public static Issued tlsLeaf(Authority ca, JwtSignerName signer, Instant notBefore, Instant notAfter) {
        return issue(ca, signer, notBefore, notAfter, false, true, false);
    }

    /** Transport leaf with a DNS SAN for HTTPS fixtures. */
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
            X509Certificate leaf = sign(builder, ca.keyPair());
            return new Issued(CredentialCertificates.iamSigner("transport"), leaf, List.of(leaf), pair, notBefore, notAfter);
        } catch (Exception failure) {
            throw new IllegalStateException("Test DNS server certificate failed", failure);
        }
    }

    public static Issued caAsLeaf(Authority ca, JwtSignerName signer, Instant notBefore, Instant notAfter) {
        return issue(ca, signer, notBefore, notAfter, true, false, false);
    }

    public static Issued withIntermediate(Authority root, JwtSignerName signer, Instant notBefore, Instant notAfter) {
        try {
            KeyPair intermediateKeys = ec();
            X500Name issuer = new X500Name(root.certificate().getSubjectX500Principal().getName());
            X500Name intermediateName = new X500Name("CN=ShareWise Credential Intermediate");
            JcaX509v3CertificateBuilder intermediateBuilder = new JcaX509v3CertificateBuilder(
                issuer, serial(), Date.from(notBefore), Date.from(notAfter), intermediateName, intermediateKeys.getPublic());
            intermediateBuilder.addExtension(Extension.basicConstraints, true, new BasicConstraints(0));
            intermediateBuilder.addExtension(Extension.keyUsage, true, new KeyUsage(KeyUsage.keyCertSign | KeyUsage.cRLSign));
            X509Certificate intermediate = sign(intermediateBuilder, root.keyPair());
            KeyPair leafKeys = ec();
            X509Certificate leaf = leaf(intermediateName, intermediateKeys, signer, leafKeys, notBefore, notAfter, false, false);
            return new Issued(signer, leaf, List.of(leaf, intermediate), leafKeys, notBefore, notAfter);
        } catch (Exception failure) {
            throw new IllegalStateException("Test intermediate issuance failed", failure);
        }
    }

    public static Path writePem(Path directory, String name, String pem) {
        try {
            Path file = directory.resolve(name);
            Files.writeString(file, pem);
            return file;
        } catch (Exception failure) {
            throw new IllegalStateException("Test certificate file write failed", failure);
        }
    }

    public static List<String> trustProperties(Path directory, String prefix, Authority ca, Issued issued,
            boolean signing) {
        Path anchor = writePem(directory, prefix + "-ca.pem", ca.pem());
        List<String> values = new ArrayList<>(List.of(
            prefix + ".enabled=true",
            prefix + ".trust-anchor-file=" + anchor));
        if (signing) {
            Path certificate = writePem(directory, prefix + "-leaf.pem", issued.certificatePem());
            Path key = writePem(directory, prefix + "-key.pem", issued.privateKeyPem());
            values.add(prefix + ".signing-certificate-file=" + certificate);
            values.add(prefix + ".signing-key-file=" + key);
        }
        return List.copyOf(values);
    }

    public static Issued missingSan(Authority ca, Instant notBefore, Instant notAfter) {
        return issue(ca, CredentialCertificates.iamSigner("iam-main"), notBefore, notAfter, false, false, true);
    }

    private static Issued issue(Authority ca, JwtSignerName signer, Instant notBefore, Instant notAfter,
            boolean basicConstraintsCa, boolean tlsEku, boolean missingSan) {
        try {
            KeyPair pair = ec();
            X500Name issuer = new X500Name(ca.certificate().getSubjectX500Principal().getName());
            X509Certificate leaf = leaf(issuer, ca.keyPair(), signer, pair, notBefore, notAfter, basicConstraintsCa, tlsEku,
                missingSan);
            return new Issued(signer, leaf, List.of(leaf), pair, notBefore, notAfter);
        } catch (Exception failure) {
            throw new IllegalStateException("Test leaf issuance failed", failure);
        }
    }

    private static X509Certificate leaf(X500Name issuer, KeyPair issuerKeys, JwtSignerName signer, KeyPair pair,
            Instant notBefore, Instant notAfter, boolean basicConstraintsCa, boolean tlsEku) throws Exception {
        return leaf(issuer, issuerKeys, signer, pair, notBefore, notAfter, basicConstraintsCa, tlsEku, false);
    }

    private static X509Certificate leaf(X500Name issuer, KeyPair issuerKeys, JwtSignerName signer, KeyPair pair,
            Instant notBefore, Instant notAfter, boolean basicConstraintsCa, boolean tlsEku, boolean missingSan)
            throws Exception {
        JcaX509v3CertificateBuilder builder = new JcaX509v3CertificateBuilder(
            issuer, serial(), Date.from(notBefore), Date.from(notAfter),
            new X500Name("CN=" + signer.san()), pair.getPublic());
        builder.addExtension(Extension.basicConstraints, true, new BasicConstraints(basicConstraintsCa));
        builder.addExtension(Extension.keyUsage, true, new KeyUsage(KeyUsage.digitalSignature));
        if (!missingSan) {
            builder.addExtension(Extension.subjectAlternativeName, true,
                new GeneralNames(new GeneralName(GeneralName.uniformResourceIdentifier, signer.san().toString())));
        }
        if (tlsEku) {
            builder.addExtension(Extension.extendedKeyUsage, true,
                new org.bouncycastle.asn1.x509.ExtendedKeyUsage(KeyPurposeId.id_kp_serverAuth));
        }
        return sign(builder, issuerKeys);
    }

    private static X509Certificate sign(JcaX509v3CertificateBuilder builder, KeyPair issuerKeys) throws Exception {
        ContentSigner signer = new JcaContentSignerBuilder("SHA256withECDSA").build(issuerKeys.getPrivate());
        X509CertificateHolder holder = builder.build(signer);
        return CERTIFICATES.getCertificate(holder);
    }

    private static KeyPair ec() throws Exception {
        KeyPairGenerator generator = KeyPairGenerator.getInstance("EC");
        generator.initialize(new ECGenParameterSpec("secp256r1"));
        return generator.generateKeyPair();
    }

    private static BigInteger serial() {
        return new BigInteger(64, new java.security.SecureRandom()).abs();
    }

    private static String pem(String kind, byte[] encoded) {
        return "-----BEGIN " + kind + "-----\n"
            + Base64.getMimeEncoder(64, new byte[] {'\n'}).encodeToString(encoded)
            + "\n-----END " + kind + "-----\n";
    }
}

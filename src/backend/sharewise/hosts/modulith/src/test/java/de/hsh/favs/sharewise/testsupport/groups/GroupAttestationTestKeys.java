package de.hsh.favs.sharewise.testsupport.groups;

import de.hsh.favs.sharewise.shared.infra.security.JwtSignerName;
import de.hsh.favs.sharewise.testsupport.identity.TestAccessTokens;
import de.hsh.favs.sharewise.testsupport.security.CredentialCertificates;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyPair;
import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Test-only signing trust for Group membership attestations. Its settings enable the production
 * issuer and consumer with a generated certificate and trust {@link TestAccessTokens} as primary issuer, so
 * a test can acquire real attestations over HTTP and present them to any route of the application.
 */
public final class GroupAttestationTestKeys {

    public static final String ISSUER = "https://groups.sharewise.test";
    public static final String KEY_ID = "groups-test";
    private static final Instant CERT_NBF = Instant.parse("2026-11-19T12:00:00Z");
    private static final Instant CERT_EXP = Instant.parse("2027-12-20T12:00:00Z");
    public static final CredentialCertificates.Authority CA = CredentialCertificates.credentialCa(CERT_NBF, CERT_EXP);
    public static final CredentialCertificates.Issued ISSUED = CredentialCertificates.issue(CA,
        CredentialCertificates.groupsSigner("groups-main"), CERT_NBF, CERT_EXP);
    public static final KeyPair KEY = ISSUED.keyPair();

    private static final Path CA_FILE = write("group-ca-", CA.pem());
    private static final Path CERT_FILE = write("group-leaf-", ISSUED.certificatePem());
    private static final Path KEY_FILE = write("group-key-", ISSUED.privateKeyPem());

    private GroupAttestationTestKeys() {
    }

    /** Application properties that enable issuance and verification with {@link #ISSUED}. */
    public static Map<String, Object> settings() {
        Map<String, Object> values = new HashMap<>();
        values.put("sharewise.groups.attestation.enabled", "true");
        values.put("sharewise.groups.attestation.issuer", ISSUER);
        values.put("sharewise.groups.attestation.trusted-primary-issuer", TestAccessTokens.PROFILE.issuer());
        values.put("sharewise.groups.attestation.trust-anchor-file", CA_FILE.toString());
        values.put("sharewise.groups.attestation.signing-certificate-file", CERT_FILE.toString());
        values.put("sharewise.groups.attestation.signing-key-file", KEY_FILE.toString());
        return Map.copyOf(values);
    }

    /** A fresh purpose-specific leaf under {@link #CA}. */
    public static KeyPair newKey() {
        return CredentialCertificates.issue(CA, CredentialCertificates.groupsSigner("groups-main"), CERT_NBF, CERT_EXP)
            .keyPair();
    }

    private static Path write(String prefix, String pem) {
        try {
            Path path = Files.createTempFile(prefix, ".pem");
            path.toFile().deleteOnExit();
            Files.writeString(path, pem);
            return path;
        } catch (Exception failure) {
            throw new IllegalStateException("Test certificate fixture failed", failure);
        }
    }
}

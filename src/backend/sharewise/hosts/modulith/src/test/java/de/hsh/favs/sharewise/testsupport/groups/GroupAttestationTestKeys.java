package de.hsh.favs.sharewise.testsupport.groups;

import de.hsh.favs.sharewise.testsupport.identity.TestAccessTokens;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.spec.ECGenParameterSpec;
import java.util.Base64;
import java.util.Map;

/**
 * Test-only signing trust for Group membership attestations. Its settings enable the production
 * issuer and consumer with a generated key and trust {@link TestAccessTokens} as primary issuer, so
 * a test can acquire real attestations over HTTP and present them to any route of the application.
 */
public final class GroupAttestationTestKeys {

    public static final String ISSUER = "https://groups.sharewise.test";
    public static final String KEY_ID = "groups-test";
    public static final KeyPair KEY = newKey();

    private static final Path PUBLIC_KEY = pem(KEY, false);
    private static final Path PRIVATE_KEY = pem(KEY, true);

    private GroupAttestationTestKeys() {
    }

    /** Application properties that enable issuance and verification with {@link #KEY}. */
    public static Map<String, Object> settings() {
        return Map.of("sharewise.groups.attestation.enabled", "true",
            "sharewise.groups.attestation.issuer", ISSUER,
            "sharewise.groups.attestation.trusted-primary-issuer", TestAccessTokens.PROFILE.issuer(),
            "sharewise.groups.attestation.keys[0].id", KEY_ID,
            "sharewise.groups.attestation.keys[0].public-key-file", PUBLIC_KEY.toString(),
            "sharewise.groups.attestation.active-key-id", KEY_ID,
            "sharewise.groups.attestation.keys[0].private-key-file", PRIVATE_KEY.toString());
    }

    /** A fresh P-256 key pair. */
    public static KeyPair newKey() {
        try {
            KeyPairGenerator generator = KeyPairGenerator.getInstance("EC");
            generator.initialize(new ECGenParameterSpec("secp256r1"));
            return generator.generateKeyPair();
        } catch (Exception failure) {
            throw new IllegalStateException("Test key generation failed", failure);
        }
    }

    private static Path pem(KeyPair key, boolean privateKey) {
        try {
            Path path = Files.createTempFile("group-credential-test-", ".pem");
            path.toFile().deleteOnExit();
            String kind = privateKey ? "PRIVATE KEY" : "PUBLIC KEY";
            byte[] encoded = privateKey ? key.getPrivate().getEncoded() : key.getPublic().getEncoded();
            Files.writeString(path, "-----BEGIN " + kind + "-----\n"
                + Base64.getMimeEncoder(64, new byte[] {'\n'}).encodeToString(encoded)
                + "\n-----END " + kind + "-----\n");
            return path;
        } catch (Exception failure) {
            throw new IllegalStateException("Test key fixture failed", failure);
        }
    }
}

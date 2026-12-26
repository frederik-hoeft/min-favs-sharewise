package de.hsh.favs.sharewise.shared.infra.security;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyFactory;
import java.security.PrivateKey;
import java.security.interfaces.ECPrivateKey;
import java.security.spec.PKCS8EncodedKeySpec;
import java.util.Base64;

/** Loads administrator-provisioned unencrypted PKCS#8 EC private keys. */
public final class EcPemKeyLoader {
    private EcPemKeyLoader() { }

    /** Loads an unencrypted PKCS#8 EC private key from a PEM file. */
    public static ECPrivateKey privateKey(Path file) {
        try {
            PrivateKey privateKey = KeyFactory.getInstance("EC").generatePrivate(
                    new PKCS8EncodedKeySpec(pem(file, "PRIVATE KEY")));
            if (!(privateKey instanceof ECPrivateKey ecPrivate)) {
                throw new IllegalArgumentException("Expected an EC signing key");
            }
            return ecPrivate;
        } catch (Exception failure) {
            throw new IllegalStateException("Invalid locally configured JWT signing key");
        }
    }

    private static byte[] pem(Path file, String kind) throws IOException {
        if (Files.size(file) > 16_384L) {
            throw new IllegalArgumentException("JWT key file exceeds size limit");
        }
        String content = Files.readString(file, StandardCharsets.US_ASCII).trim();
        String begin = "-----BEGIN " + kind + "-----";
        String end = "-----END " + kind + "-----";
        if (!content.startsWith(begin) || !content.endsWith(end)) {
            throw new IllegalArgumentException("Unexpected JWT PEM envelope");
        }
        String body = content.substring(begin.length(), content.length() - end.length()).replaceAll("\\s", "");
        return Base64.getDecoder().decode(body);
    }
}

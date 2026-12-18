package de.hsh.favs.sharewise.shared.infra.security;

import java.util.ArrayList;
import java.util.List;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/** Locally provisioned public keys with at most one explicitly active private key. */
public final class JwtPemKeyConfiguration {
    private JwtPemKeyConfiguration() { }

    /** Private-key settings bound separately from the already loaded public trust. */
    public record SigningKey(String id, String privateKeyFile) { }

    public static Es256JwtSignatureService signing(List<JwtEcKey> trustedKeys,
            List<SigningKey> configured, String activeKeyId) {
        Objects.requireNonNull(trustedKeys);
        Objects.requireNonNull(configured);
        if (activeKeyId == null || activeKeyId.isBlank()) {
            throw new IllegalStateException("An active JWT signing key is required");
        }
        Map<String, SigningKey> settings = new HashMap<>();
        for (SigningKey key : configured) {
            if (settings.putIfAbsent(key.id(), key) != null) {
                throw new IllegalStateException("Duplicate JWT signing key configuration");
            }
        }
        List<JwtEcKey> keys = new ArrayList<>();
        boolean active = false;
        for (JwtEcKey trusted : trustedKeys) {
            SigningKey key = settings.remove(trusted.id());
            if (key == null) {
                throw new IllegalStateException("Signing and verification key sets must match");
            }
            if (activeKeyId.equals(trusted.id())) {
                active = true;
                keys.add(EcPemKeyLoader.signing(trusted, key.privateKeyFile()));
            } else {
                if (key.privateKeyFile() != null && !key.privateKeyFile().isBlank()) {
                    throw new IllegalStateException("Only the active JWT signing key may contain private material");
                }
                keys.add(trusted);
            }
        }
        if (!active || !settings.isEmpty()) {
            throw new IllegalStateException("Exactly one active JWT signing key must be configured from trusted keys");
        }
        return new Es256JwtSignatureService(keys, Optional.of(activeKeyId));
    }
}

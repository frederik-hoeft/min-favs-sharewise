package de.hsh.favs.sharewise.groups.internal.authorization;

import java.time.Duration;
import java.util.List;
import org.springframework.boot.context.properties.ConfigurationProperties;

/** Public Groups verification trust; private-key properties are not bound here. */
@ConfigurationProperties(prefix = "sharewise.groups.attestation")
record GroupMembershipVerificationSettings(String issuer, String audience, String trustedPrimaryIssuer,
        Duration clockSkew, List<Key> keys) {
    GroupMembershipVerificationSettings {
        audience = audience == null ? "sw-api-v1" : audience;
        clockSkew = clockSkew == null ? Duration.ofSeconds(15) : clockSkew;
        keys = keys == null ? List.of() : List.copyOf(keys);
    }

    record Key(String id, String publicKeyFile) { }
}

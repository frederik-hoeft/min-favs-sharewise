package de.hsh.favs.sharewise.groups.internal.authorization;

import java.util.List;
import org.springframework.boot.context.properties.ConfigurationProperties;

/** Authority-only optional active signing configuration. */
@ConfigurationProperties(prefix = "sharewise.groups.attestation")
record GroupAttestationSettings(String activeKeyId, List<Key> keys) {
    GroupAttestationSettings {
        keys = keys == null ? List.of() : List.copyOf(keys);
    }

    record Key(String id, String privateKeyFile) { }
}

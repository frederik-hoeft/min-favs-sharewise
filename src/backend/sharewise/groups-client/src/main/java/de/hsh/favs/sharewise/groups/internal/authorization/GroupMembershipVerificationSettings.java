package de.hsh.favs.sharewise.groups.internal.authorization;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;

/** Public Groups verification trust; private-key properties are not bound here. */
@ConfigurationProperties(prefix = "sharewise.groups.attestation")
record GroupMembershipVerificationSettings(String issuer, String audience, String trustedPrimaryIssuer,
        Duration clockSkew, String trustAnchorFile) {
    GroupMembershipVerificationSettings {
        audience = audience == null ? "sw-api-v1" : audience;
        clockSkew = clockSkew == null ? Duration.ofSeconds(15) : clockSkew;
    }
}

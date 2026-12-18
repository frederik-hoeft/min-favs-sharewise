package de.hsh.favs.sharewise.identity.internal;

import java.time.Duration;
import java.util.List;
import org.springframework.boot.context.properties.ConfigurationProperties;

/** Verification-only subset of the IAM deployment properties. */
@ConfigurationProperties(prefix = "sharewise.iam.auth")
public record IamPrimaryTrustSettings(String issuer, String audience, List<Key> keys, Session session) {

    public IamPrimaryTrustSettings {
        session = session == null ? new Session(null) : session;
    }

    public record Key(String id, String publicKeyFile) { }

    public record Session(Duration accessLifetime) {
        public Session {
            accessLifetime = normalizeAccessLifetime(accessLifetime);
        }
    }

    public static Duration normalizeAccessLifetime(Duration configured) {
        Duration lifetime = configured == null ? Duration.ofMinutes(5) : configured;
        if (lifetime.compareTo(Duration.ofSeconds(2)) < 0 || lifetime.compareTo(Duration.ofHours(1)) > 0) {
            throw new IllegalArgumentException("Invalid IAM access lifetime configuration");
        }
        return lifetime;
    }
}

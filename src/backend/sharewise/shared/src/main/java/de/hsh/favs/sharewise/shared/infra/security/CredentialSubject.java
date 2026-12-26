package de.hsh.favs.sharewise.shared.infra.security;

import java.util.Objects;
import java.util.UUID;

/** Certified subject of a verified JWT: an IAM user session or a Service Principal. */
public sealed interface CredentialSubject {

    record User(UUID userId, String sessionId) implements CredentialSubject {
        public User {
            Objects.requireNonNull(userId, "userId");
            Objects.requireNonNull(sessionId, "sessionId");
            if (sessionId.isEmpty()) {
                throw new IllegalArgumentException("sessionId must not be empty");
            }
        }
    }

    record Service(ServiceIdentity identity) implements CredentialSubject {
        public Service {
            Objects.requireNonNull(identity, "identity");
        }
    }
}

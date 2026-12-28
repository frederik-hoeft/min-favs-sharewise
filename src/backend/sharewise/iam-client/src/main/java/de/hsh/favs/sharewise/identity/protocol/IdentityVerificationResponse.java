package de.hsh.favs.sharewise.identity.protocol;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/** Authority observation of the admitted caller's current IAM identity. */
public record IdentityVerificationResponse(UUID userId, UUID sessionId, Instant checkedAt) {
    public IdentityVerificationResponse {
        Objects.requireNonNull(userId, "userId");
        Objects.requireNonNull(sessionId, "sessionId");
        Objects.requireNonNull(checkedAt, "checkedAt");
    }
}

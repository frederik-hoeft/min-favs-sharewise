package de.hsh.favs.sharewise.groups.protocol;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/** Authority observation of the admitted caller's current Group membership. */
public record GroupMembershipVerificationResponse(UUID userId, UUID groupId, String role, Instant verifiedAt) {
    public GroupMembershipVerificationResponse {
        Objects.requireNonNull(userId, "userId");
        Objects.requireNonNull(groupId, "groupId");
        Objects.requireNonNull(role, "role");
        Objects.requireNonNull(verifiedAt, "verifiedAt");
    }
}

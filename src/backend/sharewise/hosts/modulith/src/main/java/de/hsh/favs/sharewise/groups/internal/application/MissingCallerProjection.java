package de.hsh.favs.sharewise.groups.internal.application;

import java.util.Objects;
import java.util.UUID;

/** Internal recovery signal: a conditional membership insertion found no local caller row. */
public record MissingCallerProjection(UUID userId) implements GroupWriteFailure {
    public MissingCallerProjection {
        Objects.requireNonNull(userId, "userId");
    }
}

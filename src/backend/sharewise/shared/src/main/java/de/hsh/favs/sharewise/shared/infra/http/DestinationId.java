package de.hsh.favs.sharewise.shared.infra.http;

import java.util.Objects;

/** Logical HTTP destination, independent of replica or shard. */
public record DestinationId(String name) {
    public DestinationId {
        Objects.requireNonNull(name, "name");
        if (name.isBlank()) {
            throw new IllegalArgumentException("destination must not be blank");
        }
    }
}

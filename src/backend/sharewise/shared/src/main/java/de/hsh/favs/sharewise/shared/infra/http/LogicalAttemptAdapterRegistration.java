package de.hsh.favs.sharewise.shared.infra.http;

import java.util.Objects;

/** Singular logical-to-attempt adapter for one named client. */
public record LogicalAttemptAdapterRegistration(
    InterServiceClientName client,
    String id,
    LogicalAttemptAdapterFactory factory
) {
    public LogicalAttemptAdapterRegistration {
        Objects.requireNonNull(client, "client");
        Objects.requireNonNull(id, "id");
        if (id.isBlank()) {
            throw new IllegalArgumentException("id must not be blank");
        }
        Objects.requireNonNull(factory, "factory");
    }
}

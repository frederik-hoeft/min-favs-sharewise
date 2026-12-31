package de.hsh.favs.sharewise.shared.infra.http;

import java.util.Objects;

/** Associates a logical handler factory with one named client and fold order. */
public record LogicalHandlerRegistration(
    InterServiceClientName client,
    String id,
    int priority,
    LogicalHandlerFactory factory
) {
    public LogicalHandlerRegistration {
        Objects.requireNonNull(client, "client");
        Objects.requireNonNull(id, "id");
        if (id.isBlank()) {
            throw new IllegalArgumentException("id must not be blank");
        }
        Objects.requireNonNull(factory, "factory");
    }
}

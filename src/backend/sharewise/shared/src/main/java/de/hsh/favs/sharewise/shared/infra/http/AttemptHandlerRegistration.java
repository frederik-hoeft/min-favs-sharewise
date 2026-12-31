package de.hsh.favs.sharewise.shared.infra.http;

import java.util.Objects;

/** Associates an attempt handler factory with one named client and fold order. */
public record AttemptHandlerRegistration(
    InterServiceClientName client,
    String id,
    int priority,
    AttemptHandlerFactory factory
) {
    public AttemptHandlerRegistration {
        Objects.requireNonNull(client, "client");
        Objects.requireNonNull(id, "id");
        if (id.isBlank()) {
            throw new IllegalArgumentException("id must not be blank");
        }
        Objects.requireNonNull(factory, "factory");
    }
}

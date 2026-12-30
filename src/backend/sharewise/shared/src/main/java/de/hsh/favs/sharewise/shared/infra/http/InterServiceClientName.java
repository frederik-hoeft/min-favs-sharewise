package de.hsh.favs.sharewise.shared.infra.http;

import java.util.Objects;

/**
 * Local composition key for one {@link InterServiceHttpClient}.
 *
 * <p>A name is not a service principal, credential audience or destination id.
 */
public record InterServiceClientName(String value) {
    public InterServiceClientName {
        Objects.requireNonNull(value, "value");
        if (value.isBlank()) {
            throw new IllegalArgumentException("client name must not be blank");
        }
    }

    public static InterServiceClientName of(String value) {
        return new InterServiceClientName(value);
    }
}

package de.hsh.favs.sharewise.shared.infra.http;

import java.util.Objects;

/**
 * Typed outbound HTTP outcome that is not a successful mapped body.
 *
 * <p>Authoritative denial is distinct from unavailability. Neither value
 * includes compact credentials or signing material.
 */
public sealed interface DestinationHttpFailure {

    DestinationId destination();

    static Denied denied(DestinationId destination, int status) {
        return new Denied(destination, status);
    }

    static Unavailable unavailable(DestinationId destination, String reason) {
        return new Unavailable(destination, reason);
    }

    record Denied(DestinationId destination, int status) implements DestinationHttpFailure {
        public Denied {
            Objects.requireNonNull(destination, "destination");
            if (status != 401 && status != 403) {
                throw new IllegalArgumentException("Denied requires 401 or 403");
            }
        }
    }

    record Unavailable(DestinationId destination, String reason) implements DestinationHttpFailure {
        public Unavailable {
            Objects.requireNonNull(destination, "destination");
            Objects.requireNonNull(reason, "reason");
            if (reason.isBlank()) {
                throw new IllegalArgumentException("reason must not be blank");
            }
        }
    }
}

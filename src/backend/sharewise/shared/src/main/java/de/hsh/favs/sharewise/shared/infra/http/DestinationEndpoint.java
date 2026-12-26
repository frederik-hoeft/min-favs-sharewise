package de.hsh.favs.sharewise.shared.infra.http;

import java.net.URI;
import java.time.Duration;
import java.util.Objects;

/**
 * Configured HTTP destination: logical audience, verified HTTPS base, deadlines
 * and whether direct-user delegation is permitted.
 */
public record DestinationEndpoint(
    DestinationId id,
    URI baseUri,
    String audience,
    Duration connectTimeout,
    Duration responseTimeout,
    Duration callTimeout,
    boolean allowDirectUserDelegation,
    Duration breakerWait
) {
    public DestinationEndpoint {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(baseUri, "baseUri");
        Objects.requireNonNull(audience, "audience");
        Objects.requireNonNull(connectTimeout, "connectTimeout");
        Objects.requireNonNull(responseTimeout, "responseTimeout");
        Objects.requireNonNull(callTimeout, "callTimeout");
        Objects.requireNonNull(breakerWait, "breakerWait");
        if (!"https".equalsIgnoreCase(baseUri.getScheme())) {
            throw new IllegalArgumentException("Destination must use HTTPS");
        }
        if (audience.isBlank()) {
            throw new IllegalArgumentException("audience must not be blank");
        }
        requirePositive(connectTimeout, "connectTimeout");
        requirePositive(responseTimeout, "responseTimeout");
        requirePositive(callTimeout, "callTimeout");
        requirePositive(breakerWait, "breakerWait");
        if (callTimeout.compareTo(connectTimeout.plus(responseTimeout)) < 0) {
            throw new IllegalArgumentException("Call timeout must cover connect and response deadlines");
        }
    }

    private static void requirePositive(Duration duration, String field) {
        if (duration.isNegative() || duration.isZero()) {
            throw new IllegalArgumentException(field + " must be positive");
        }
    }
}

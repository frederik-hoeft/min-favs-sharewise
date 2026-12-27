package de.hsh.favs.sharewise.shared.infra.http;

import java.net.URI;
import java.util.Objects;

/**
 * Configured HTTP destination: logical audience, verified HTTPS base, and
 * whether direct-user delegation is permitted.
 */
public record HttpDestination(
    DestinationId id,
    URI baseUri,
    String audience,
    boolean allowDirectUserDelegation,
    DestinationResiliencePolicy resilience
) {
    public HttpDestination {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(baseUri, "baseUri");
        Objects.requireNonNull(audience, "audience");
        Objects.requireNonNull(resilience, "resilience");
        if (!"https".equalsIgnoreCase(baseUri.getScheme())) {
            throw new IllegalArgumentException("Destination must use HTTPS");
        }
        if (audience.isBlank()) {
            throw new IllegalArgumentException("audience must not be blank");
        }
    }

    public static HttpDestination of(
            DestinationId id, URI baseUri, String audience, boolean allowDirectUserDelegation) {
        return new HttpDestination(id, baseUri, audience, allowDirectUserDelegation,
            DestinationResiliencePolicy.defaults());
    }
}

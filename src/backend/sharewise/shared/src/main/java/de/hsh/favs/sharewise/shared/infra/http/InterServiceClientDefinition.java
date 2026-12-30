package de.hsh.favs.sharewise.shared.infra.http;

import de.hsh.favs.sharewise.shared.infra.security.ServiceIdentity;
import java.nio.file.Path;
import java.time.Clock;
import java.util.List;
import java.util.Objects;

/**
 * Named-client construction inputs. Middleware stays on
 * {@link MiddlewareRegistrations}, not on this definition.
 */
public record InterServiceClientDefinition(
    InterServiceClientName name,
    List<HttpDestination> destinations,
    ServiceIdentity identity,
    Path transportTrustAnchor,
    Clock clock,
    List<PreExecutionGuard> guards,
    boolean captureUserCredentials
) {
    public InterServiceClientDefinition {
        Objects.requireNonNull(name, "name");
        destinations = List.copyOf(Objects.requireNonNull(destinations, "destinations"));
        Objects.requireNonNull(identity, "identity");
        Objects.requireNonNull(transportTrustAnchor, "transportTrustAnchor");
        Objects.requireNonNull(clock, "clock");
        guards = List.copyOf(Objects.requireNonNull(guards, "guards"));
    }

    public InterServiceClientDefinition(
            InterServiceClientName name,
            List<HttpDestination> destinations,
            ServiceIdentity identity,
            Path transportTrustAnchor,
            Clock clock,
            List<PreExecutionGuard> guards) {
        this(name, destinations, identity, transportTrustAnchor, clock, guards, false);
    }
}

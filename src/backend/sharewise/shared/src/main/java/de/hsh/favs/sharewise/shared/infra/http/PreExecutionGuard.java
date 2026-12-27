package de.hsh.favs.sharewise.shared.infra.http;

import java.util.Optional;

/**
 * Host-composed, read-only check run on the caller thread before outbound work.
 *
 * <p>Guards cannot mutate the call or credentials. Rejection is local, not a
 * dependency-health signal, and does not retry.
 */
@FunctionalInterface
public interface PreExecutionGuard {
    Optional<InterServiceHttpFailure> reject(DestinationId destination, InterServiceCall call);
}

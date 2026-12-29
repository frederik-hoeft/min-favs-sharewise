package de.hsh.favs.sharewise.shared.infra.http;

import java.util.Optional;

/**
 * Host-composed, read-only check run on the caller thread before outbound work.
 *
 * <p>Guards cannot mutate the call or credentials. Rejection is a local
 * execution invariant: the HTTP client throws {@link GuardRejection#toException()}
 * and does not treat it as a dependency outcome.
 */
@FunctionalInterface
public interface PreExecutionGuard {
    Optional<GuardRejection> reject(DestinationId destination, InterServiceCall call);
}

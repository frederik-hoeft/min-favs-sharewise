package de.hsh.favs.sharewise.shared.infra.http;

import de.hsh.favs.sharewise.shared.result.Result;
import java.util.Optional;

/**
 * Caller-owned interpretation of a completed HTTP attempt.
 *
 * <p>Shared HTTP classifies transport, timeouts and status families. This
 * contract parses a successful body and may identify an authority-owned
 * denial so those outcomes count as a healthy dependency exchange.
 */
public interface ResponseContract<T> {

    /**
     * Parses a 2xx attempt. An error is a protocol failure: no retry, breaker
     * failure, with the supplied reason and the wire status preserved by the client.
     *
     * <p>The contract owns the exact success status and media type. Shared HTTP
     * only treats the 2xx family as a candidate success. The error string
     * becomes {@link InterServiceHttpFailure.Unavailable#reason()}; use a
     * stable, non-sensitive diagnostic code such as {@code http_error}, never
     * credentials, bodies, identities or exception messages.
     */
    Result<T, String> readSuccess(CompletedHttpResponse response);

    /**
     * Recognized authoritative denial for this capability. Empty means the
     * client applies its generic status classification.
     */
    Optional<InterServiceHttpFailure.Denied> denial(DestinationId destination, int status, Optional<String> problemCode);
}

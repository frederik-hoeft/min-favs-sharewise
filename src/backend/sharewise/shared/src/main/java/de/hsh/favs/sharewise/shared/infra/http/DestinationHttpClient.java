package de.hsh.favs.sharewise.shared.infra.http;

import de.hsh.favs.sharewise.shared.result.Result;

/**
 * Bounded, destination-scoped authenticated HTTP.
 *
 * <p>Callers select a configured destination and a relative path. The client
 * attaches a fresh Service JWT and, when permitted, a direct IAM credential
 * from the current operation. Redirects are not followed. Non-success
 * responses, malformed problem documents and missing evidence are
 * {@link DestinationHttpFailure.Unavailable}.
 */
public interface DestinationHttpClient {

    <T> Result<T, DestinationHttpFailure> execute(DestinationId destination, DestinationCall call, Class<T> type);
}

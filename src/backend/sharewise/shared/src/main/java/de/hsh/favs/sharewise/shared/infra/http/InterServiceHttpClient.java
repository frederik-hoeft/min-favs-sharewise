package de.hsh.favs.sharewise.shared.infra.http;

import de.hsh.favs.sharewise.shared.result.Result;

/**
 * Bounded, destination-scoped authenticated HTTP.
 *
 * <p>Callers select a configured destination and a relative path. The client
 * attaches a fresh Service JWT and, when permitted, a direct IAM credential
 * captured from the current operation. Redirects are not followed. Non-success
 * responses, malformed problem documents and missing evidence are
 * {@link InterServiceHttpFailure.Unavailable} unless a {@link ResponseContract}
 * recognizes an authoritative denial. A {@link PreExecutionGuard} rejection
 * throws {@link GuardRejection#toException()} and is not a {@link Result}.
 */
public interface InterServiceHttpClient extends AutoCloseable {

    <T> Result<T, InterServiceHttpFailure> execute(
        DestinationId destination, InterServiceCall call, Class<T> type);

    <T> Result<T, InterServiceHttpFailure> execute(
        DestinationId destination, InterServiceCall call, ResponseContract<T> contract);

    void requireDestination(DestinationId destination);

    @Override
    void close();
}

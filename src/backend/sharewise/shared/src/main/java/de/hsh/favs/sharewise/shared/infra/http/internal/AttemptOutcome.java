package de.hsh.favs.sharewise.shared.infra.http.internal;

import de.hsh.favs.sharewise.shared.infra.http.DestinationHttpFailure;
import de.hsh.favs.sharewise.shared.result.Result;

/** Classified result of one network attempt. Retry and breaker health are independent. */
record AttemptOutcome<T>(
    Result<T, DestinationHttpFailure> result,
    BreakerClass breaker,
    RetryClass retry,
    boolean halfOpenProbe
) {
    enum BreakerClass { SUCCESS, FAILURE, NEUTRAL }

    enum RetryClass { RETRYABLE, NOT_RETRYABLE }
}

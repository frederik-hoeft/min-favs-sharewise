package de.hsh.favs.sharewise.shared.infra.http.internal;

import de.hsh.favs.sharewise.shared.infra.http.InterServiceHttpFailure;
import de.hsh.favs.sharewise.shared.result.Result;

/** Classified result of one network attempt. Retry and breaker health are independent. */
record AttemptOutcome<T>(
    Result<T, InterServiceHttpFailure> result,
    BreakerClass breaker,
    RetryClass retry,
    boolean halfOpenProbe,
    Throwable cause
) {
    AttemptOutcome(
            Result<T, InterServiceHttpFailure> result,
            BreakerClass breaker,
            RetryClass retry,
            boolean halfOpenProbe) {
        this(result, breaker, retry, halfOpenProbe, null);
    }

    AttemptOutcome<T> withHalfOpenProbe(boolean halfOpenProbe) {
        return new AttemptOutcome<>(result, breaker, retry, halfOpenProbe, cause);
    }

    AttemptOutcome<T> withoutRetry() {
        return new AttemptOutcome<>(result, breaker, RetryClass.NOT_RETRYABLE, halfOpenProbe, cause);
    }

    enum BreakerClass { SUCCESS, FAILURE, NEUTRAL }

    enum RetryClass { RETRYABLE, NOT_RETRYABLE }
}

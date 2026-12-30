package de.hsh.favs.sharewise.shared.infra.http;

import de.hsh.favs.sharewise.shared.result.Result;

/** Classified result of one network attempt. Retry and breaker health are independent. */
public record AttemptOutcome<T>(
    Result<T, InterServiceHttpFailure> result,
    BreakerClass breaker,
    RetryClass retry,
    boolean halfOpenProbe,
    Throwable cause
) {
    public AttemptOutcome(
            Result<T, InterServiceHttpFailure> result,
            BreakerClass breaker,
            RetryClass retry,
            boolean halfOpenProbe) {
        this(result, breaker, retry, halfOpenProbe, null);
    }

    public AttemptOutcome<T> withHalfOpenProbe(boolean halfOpenProbe) {
        return new AttemptOutcome<>(result, breaker, retry, halfOpenProbe, cause);
    }

    public AttemptOutcome<T> withoutRetry() {
        return new AttemptOutcome<>(result, breaker, RetryClass.NOT_RETRYABLE, halfOpenProbe, cause);
    }

    public enum BreakerClass { SUCCESS, FAILURE, NEUTRAL }

    public enum RetryClass { RETRYABLE, NOT_RETRYABLE }
}

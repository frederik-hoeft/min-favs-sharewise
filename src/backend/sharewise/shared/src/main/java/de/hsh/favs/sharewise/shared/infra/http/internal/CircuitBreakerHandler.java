package de.hsh.favs.sharewise.shared.infra.http.internal;

import de.hsh.favs.sharewise.shared.infra.http.DestinationHttpFailure;
import de.hsh.favs.sharewise.shared.infra.http.DestinationId;
import de.hsh.favs.sharewise.shared.result.Result;
import io.github.resilience4j.circuitbreaker.CallNotPermittedException;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import java.util.Objects;
import java.util.concurrent.TimeUnit;

/**
 * Per-attempt circuit permission and classified completion accounting.
 */
final class CircuitBreakerHandler implements AttemptDispatch {
    private final DestinationId destination;
    private final CircuitBreaker breaker;
    private final AttemptDispatch next;

    CircuitBreakerHandler(DestinationId destination, CircuitBreaker breaker, AttemptDispatch next) {
        this.destination = Objects.requireNonNull(destination, "destination");
        this.breaker = Objects.requireNonNull(breaker, "breaker");
        this.next = Objects.requireNonNull(next, "next");
    }

    @Override
    public <T> AttemptOutcome<T> attempt(PreparedCall<T> call) {
        long started = System.nanoTime();
        try {
            breaker.acquirePermission();
        } catch (CallNotPermittedException open) {
            return new AttemptOutcome<>(
                Result.err(DestinationHttpFailure.unavailable(destination, "circuit_open")),
                AttemptOutcome.BreakerClass.NEUTRAL,
                AttemptOutcome.RetryClass.NOT_RETRYABLE,
                false);
        }
        boolean halfOpenProbe = breaker.getState() == CircuitBreaker.State.HALF_OPEN;
        AttemptOutcome<T> outcome;
        try {
            outcome = next.attempt(call).withHalfOpenProbe(halfOpenProbe);
        } catch (RuntimeException unexpected) {
            breaker.releasePermission();
            throw unexpected;
        } catch (Error unexpected) {
            breaker.releasePermission();
            throw unexpected;
        }
        record(outcome.breaker(), started, outcome.cause());
        return outcome;
    }

    private void record(AttemptOutcome.BreakerClass classification, long startedNanos, Throwable failure) {
        long duration = System.nanoTime() - startedNanos;
        switch (classification) {
            case SUCCESS -> breaker.onSuccess(duration, TimeUnit.NANOSECONDS);
            case FAILURE -> breaker.onError(duration, TimeUnit.NANOSECONDS,
                failure == null ? new IllegalStateException("dependency_failure") : failure);
            case NEUTRAL -> breaker.releasePermission();
        }
    }
}

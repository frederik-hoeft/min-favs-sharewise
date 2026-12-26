package de.hsh.favs.sharewise.shared.infra.http.internal;

import de.hsh.favs.sharewise.shared.infra.http.DestinationHttpFailure;
import de.hsh.favs.sharewise.shared.infra.http.DestinationId;
import de.hsh.favs.sharewise.shared.result.Result;
import io.github.resilience4j.circuitbreaker.CallNotPermittedException;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import java.util.Objects;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Per-attempt circuit permission and classified completion accounting.
 *
 * <p>Resilience4j records completion against the current state. A CLOSED-admitted
 * attempt that finishes after OPEN has already moved to HALF_OPEN would otherwise
 * release or decide the trial. New HALF_OPEN probes wait until previously
 * permitted attempts have settled. Callers fail fast with circuit_open.
 */
final class CircuitBreakerHandler implements AttemptDispatch {
    private final DestinationId destination;
    private final CircuitBreaker breaker;
    private final AttemptDispatch next;
    private final AtomicInteger inFlight = new AtomicInteger();

    CircuitBreakerHandler(DestinationId destination, CircuitBreaker breaker, AttemptDispatch next) {
        this.destination = Objects.requireNonNull(destination, "destination");
        this.breaker = Objects.requireNonNull(breaker, "breaker");
        this.next = Objects.requireNonNull(next, "next");
    }

    @Override
    public <T> AttemptOutcome<T> attempt(PreparedCall<T> call) {
        long started = System.nanoTime();
        if (!admit()) {
            return new AttemptOutcome<>(
                Result.err(DestinationHttpFailure.unavailable(destination, "circuit_open")),
                AttemptOutcome.BreakerClass.NEUTRAL,
                AttemptOutcome.RetryClass.NOT_RETRYABLE,
                false);
        }
        try {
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
        } finally {
            inFlight.decrementAndGet();
        }
    }

    private synchronized boolean admit() {
        if (breaker.getState() == CircuitBreaker.State.OPEN && inFlight.get() > 0) {
            return false;
        }
        try {
            breaker.acquirePermission();
        } catch (CallNotPermittedException open) {
            return false;
        }
        inFlight.incrementAndGet();
        return true;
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

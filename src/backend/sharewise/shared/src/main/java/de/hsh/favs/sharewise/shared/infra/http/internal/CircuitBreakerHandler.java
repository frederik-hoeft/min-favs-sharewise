package de.hsh.favs.sharewise.shared.infra.http.internal;

import de.hsh.favs.sharewise.shared.infra.http.AttemptDispatch;
import de.hsh.favs.sharewise.shared.infra.http.AttemptOutcome;
import de.hsh.favs.sharewise.shared.infra.http.InterServiceDispatchCall;
import de.hsh.favs.sharewise.shared.infra.http.InterServiceHttpFailure;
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
 * <p>Resilience4j records completion against the current state. Admission, the
 * HALF_OPEN probe snapshot, completion accounting and the in-flight count share
 * one lock so a CLOSED-admitted attempt cannot release or decide a later trial.
 * Network work stays outside that lock. New HALF_OPEN probes wait until
 * previously permitted attempts have settled. Callers fail fast with circuit_open.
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
    public <T> AttemptOutcome<T> attempt(InterServiceDispatchCall<T> call) {
        long started = System.nanoTime();
        Admission admission = admit();
        if (!admission.permitted()) {
            return new AttemptOutcome<>(
                Result.err(InterServiceHttpFailure.unavailable(destination, "circuit_open")),
                AttemptOutcome.BreakerClass.NEUTRAL,
                AttemptOutcome.RetryClass.NOT_RETRYABLE,
                false);
        }
        AttemptOutcome<T> outcome;
        try {
            outcome = next.attempt(call).withHalfOpenProbe(admission.halfOpenProbe());
            if (admission.halfOpenProbe()) {
                outcome = outcome.withoutRetry();
            }
        } catch (RuntimeException unexpected) {
            complete(AttemptOutcome.BreakerClass.NEUTRAL, started, unexpected);
            throw unexpected;
        } catch (Error unexpected) {
            complete(AttemptOutcome.BreakerClass.NEUTRAL, started, unexpected);
            throw unexpected;
        }
        complete(outcome.breaker(), started, outcome.cause());
        return outcome;
    }

    private synchronized Admission admit() {
        CircuitBreaker.State state = breaker.getState();
        if ((state == CircuitBreaker.State.OPEN || state == CircuitBreaker.State.HALF_OPEN)
                && inFlight.get() > 0) {
            return Admission.denied();
        }
        try {
            breaker.acquirePermission();
        } catch (CallNotPermittedException open) {
            return Admission.denied();
        }
        inFlight.incrementAndGet();
        return Admission.allowed(breaker.getState() == CircuitBreaker.State.HALF_OPEN);
    }

    private synchronized void complete(AttemptOutcome.BreakerClass classification, long startedNanos,
            Throwable failure) {
        try {
            long duration = System.nanoTime() - startedNanos;
            switch (classification) {
                case SUCCESS -> breaker.onSuccess(duration, TimeUnit.NANOSECONDS);
                case FAILURE -> breaker.onError(duration, TimeUnit.NANOSECONDS,
                    failure == null ? new IllegalStateException("dependency_failure") : failure);
                case NEUTRAL -> breaker.releasePermission();
            }
        } finally {
            inFlight.decrementAndGet();
        }
    }

    private record Admission(boolean permitted, boolean halfOpenProbe) {
        private static Admission denied() {
            return new Admission(false, false);
        }

        private static Admission allowed(boolean halfOpenProbe) {
            return new Admission(true, halfOpenProbe);
        }
    }
}

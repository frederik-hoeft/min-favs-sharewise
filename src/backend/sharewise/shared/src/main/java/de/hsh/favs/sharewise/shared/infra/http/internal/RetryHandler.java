package de.hsh.favs.sharewise.shared.infra.http.internal;

import de.hsh.favs.sharewise.shared.infra.http.ReplaySafety;
import de.hsh.favs.sharewise.shared.infra.http.HttpDestination;
import de.hsh.favs.sharewise.shared.infra.http.InterServiceHttpFailure;
import de.hsh.favs.sharewise.shared.infra.http.DestinationResiliencePolicy;
import de.hsh.favs.sharewise.shared.result.Result;
import java.time.Duration;
import java.util.Objects;

/**
 * Replay-safe retry around a fresh inner attempt chain.
 */
final class RetryHandler implements LogicalDispatch {
    @FunctionalInterface
    interface Wait {
        void await(Duration duration) throws InterruptedException;
    }

    private final HttpDestination endpoint;
    private final AttemptDispatch attempts;
    private final Wait wait;

    RetryHandler(HttpDestination endpoint, AttemptDispatch attempts) {
        this(endpoint, attempts, duration -> Thread.sleep(duration.toMillis()));
    }

    RetryHandler(HttpDestination endpoint, AttemptDispatch attempts, Wait wait) {
        this.endpoint = Objects.requireNonNull(endpoint, "endpoint");
        this.attempts = Objects.requireNonNull(attempts, "attempts");
        this.wait = Objects.requireNonNull(wait, "wait");
        if (endpoint.resilience().retry().maxRetries() < 1) {
            throw new IllegalArgumentException("RetryHandler requires maxRetries >= 1");
        }
    }

    @Override
    public <T> Result<T, InterServiceHttpFailure> dispatch(PreparedCall<T> call) {
        DestinationResiliencePolicy resilience = endpoint.resilience();
        int maxAttempts = 1 + (call.call().safety() == ReplaySafety.REPLAY_SAFE
            ? resilience.retry().maxRetries() : 0);
        if (interrupted()) {
            return Result.err(InterServiceHttpFailure.unavailable(endpoint.id(), "interrupted"));
        }
        AttemptOutcome<T> outcome = attempts.attempt(call);
        int completed = 1;
        while (completed < maxAttempts && outcome.retry() == AttemptOutcome.RetryClass.RETRYABLE) {
            Duration backoff = resilience.retry().backoff();
            if (!backoff.isZero() && !sleep(backoff)) {
                return Result.err(InterServiceHttpFailure.unavailable(endpoint.id(), "interrupted"));
            }
            if (interrupted()) {
                return Result.err(InterServiceHttpFailure.unavailable(endpoint.id(), "interrupted"));
            }
            outcome = attempts.attempt(call);
            completed++;
        }
        return outcome.result();
    }

    private boolean sleep(Duration backoff) {
        try {
            wait.await(backoff);
            return true;
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            return false;
        }
    }

    private static boolean interrupted() {
        if (!Thread.interrupted()) {
            return false;
        }
        Thread.currentThread().interrupt();
        return true;
    }
}

package de.hsh.favs.sharewise.shared.infra.http.internal;

import de.hsh.favs.sharewise.shared.infra.http.DestinationCall;
import de.hsh.favs.sharewise.shared.infra.http.DestinationCallSafety;
import de.hsh.favs.sharewise.shared.infra.http.DestinationEndpoint;
import de.hsh.favs.sharewise.shared.infra.http.DestinationHttpFailure;
import de.hsh.favs.sharewise.shared.infra.http.DestinationId;
import de.hsh.favs.sharewise.shared.infra.http.DestinationResiliencePolicy;
import de.hsh.favs.sharewise.shared.infra.http.PreExecutionGuard;
import de.hsh.favs.sharewise.shared.result.Result;
import java.time.Duration;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

/**
 * Replay-safe retry around a fresh inner attempt. The outer bulkhead permit
 * covers backoff as well as each attempt.
 */
final class RetryHandler implements LogicalDispatch {
    @FunctionalInterface
    interface Wait {
        void await(Duration duration) throws InterruptedException;
    }

    private final DestinationEndpoint endpoint;
    private final AttemptDispatch attempts;
    private final Wait wait;
    private final List<PreExecutionGuard> guards;

    RetryHandler(DestinationEndpoint endpoint, AttemptDispatch attempts) {
        this(endpoint, attempts, duration -> Thread.sleep(duration.toMillis()), List.of());
    }

    RetryHandler(DestinationEndpoint endpoint, AttemptDispatch attempts, Wait wait) {
        this(endpoint, attempts, wait, List.of());
    }

    RetryHandler(DestinationEndpoint endpoint, AttemptDispatch attempts, List<PreExecutionGuard> guards) {
        this(endpoint, attempts, duration -> Thread.sleep(duration.toMillis()), guards);
    }

    RetryHandler(DestinationEndpoint endpoint, AttemptDispatch attempts, Wait wait, List<PreExecutionGuard> guards) {
        this.endpoint = Objects.requireNonNull(endpoint, "endpoint");
        this.attempts = Objects.requireNonNull(attempts, "attempts");
        this.wait = Objects.requireNonNull(wait, "wait");
        this.guards = List.copyOf(Objects.requireNonNull(guards, "guards"));
    }

    @Override
    public <T> Result<T, DestinationHttpFailure> dispatch(PreparedCall<T> call) {
        DestinationResiliencePolicy resilience = endpoint.resilience();
        int maxAttempts = 1 + (call.call().safety() == DestinationCallSafety.REPLAY_SAFE
            ? resilience.retry().maxRetries() : 0);
        Optional<DestinationHttpFailure> blocked = reject(call);
        if (blocked.isPresent()) {
            return Result.err(blocked.get());
        }
        AttemptOutcome<T> outcome = attempts.attempt(call);
        int completed = 1;
        while (completed < maxAttempts
                && outcome.retry() == AttemptOutcome.RetryClass.RETRYABLE
                && !outcome.halfOpenProbe()) {
            Duration backoff = resilience.retry().backoff();
            if (!backoff.isZero() && !sleep(backoff, call)) {
                return Result.err(DestinationHttpFailure.unavailable(endpoint.id(), "interrupted"));
            }
            blocked = reject(call);
            if (blocked.isPresent()) {
                return Result.err(blocked.get());
            }
            outcome = attempts.attempt(call);
            completed++;
        }
        return outcome.result();
    }

    private Optional<DestinationHttpFailure> reject(PreparedCall<?> call) {
        DestinationId destination = endpoint.id();
        DestinationCall request = call.call();
        for (PreExecutionGuard guard : guards) {
            Optional<DestinationHttpFailure> rejected =
                    Objects.requireNonNull(guard.reject(destination, request), "reject");
            if (rejected.isPresent()) {
                return rejected;
            }
        }
        return Optional.empty();
    }

    private boolean sleep(Duration backoff, PreparedCall<?> call) {
        try {
            call.clock().instant();
            wait.await(backoff);
            return true;
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            return false;
        }
    }
}

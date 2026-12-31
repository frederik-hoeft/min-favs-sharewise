package de.hsh.favs.sharewise.shared.infra.http.internal;

import de.hsh.favs.sharewise.shared.infra.http.AttemptDispatch;
import de.hsh.favs.sharewise.shared.infra.http.AttemptOutcome;
import de.hsh.favs.sharewise.shared.infra.http.GuardRejection;
import de.hsh.favs.sharewise.shared.infra.http.InterServiceCall;
import de.hsh.favs.sharewise.shared.infra.http.InterServiceDispatchCall;
import de.hsh.favs.sharewise.shared.infra.http.InterServiceHttpFailure;
import de.hsh.favs.sharewise.shared.infra.http.DestinationId;
import de.hsh.favs.sharewise.shared.infra.http.PreExecutionGuard;
import de.hsh.favs.sharewise.shared.result.Result;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

/**
 * Per-attempt interrupt, host guards and attempt counting before {@code next}.
 */
final class AttemptGateHandler implements AttemptDispatch {
    private final DestinationId destination;
    private final List<PreExecutionGuard> guards;
    private final AttemptDispatch next;

    AttemptGateHandler(DestinationId destination, List<PreExecutionGuard> guards, AttemptDispatch next) {
        this.destination = Objects.requireNonNull(destination, "destination");
        this.guards = List.copyOf(Objects.requireNonNull(guards, "guards"));
        this.next = Objects.requireNonNull(next, "next");
    }

    @Override
    public <T> AttemptOutcome<T> attempt(InterServiceDispatchCall<T> call) {
        if (interrupted()) {
            return new AttemptOutcome<>(
                Result.err(InterServiceHttpFailure.unavailable(destination, "interrupted")),
                AttemptOutcome.BreakerClass.NEUTRAL,
                AttemptOutcome.RetryClass.NOT_RETRYABLE,
                false);
        }
        enforceGuards(call);
        PreparedCall.require(call).recordAttempt();
        return next.attempt(call);
    }

    private void enforceGuards(InterServiceDispatchCall<?> call) {
        InterServiceCall request = call.call();
        for (PreExecutionGuard guard : guards) {
            Optional<GuardRejection> rejected =
                    Objects.requireNonNull(guard.reject(destination, request), "reject");
            if (rejected.isPresent()) {
                throw Objects.requireNonNull(rejected.get().toException(), "toException");
            }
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

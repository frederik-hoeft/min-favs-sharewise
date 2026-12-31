package de.hsh.favs.sharewise.shared.infra.http.internal;

import de.hsh.favs.sharewise.shared.infra.http.InterServiceDispatchCall;
import de.hsh.favs.sharewise.shared.infra.http.InterServiceHttpFailure;
import de.hsh.favs.sharewise.shared.infra.http.DestinationId;
import de.hsh.favs.sharewise.shared.infra.http.LogicalDispatch;
import de.hsh.favs.sharewise.shared.result.Result;
import java.util.Objects;
import java.util.concurrent.Semaphore;

/**
 * Fail-fast destination bulkhead held for the whole logical call.
 */
final class BulkheadHandler implements LogicalDispatch {
    private final DestinationId destination;
    private final Semaphore bulkhead;
    private final LogicalDispatch next;

    BulkheadHandler(DestinationId destination, Semaphore bulkhead, LogicalDispatch next) {
        this.destination = Objects.requireNonNull(destination, "destination");
        this.bulkhead = Objects.requireNonNull(bulkhead, "bulkhead");
        this.next = Objects.requireNonNull(next, "next");
    }

    @Override
    public <T> Result<T, InterServiceHttpFailure> dispatch(InterServiceDispatchCall<T> call) {
        if (!bulkhead.tryAcquire()) {
            return Result.err(InterServiceHttpFailure.unavailable(destination, "bulkhead"));
        }
        try {
            return next.dispatch(call);
        } finally {
            bulkhead.release();
        }
    }
}

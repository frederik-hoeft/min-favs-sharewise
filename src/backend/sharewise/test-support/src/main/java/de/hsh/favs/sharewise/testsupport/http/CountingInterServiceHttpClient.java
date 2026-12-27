package de.hsh.favs.sharewise.testsupport.http;

import de.hsh.favs.sharewise.shared.infra.http.DestinationCall;
import de.hsh.favs.sharewise.shared.infra.http.DestinationHttpFailure;
import de.hsh.favs.sharewise.shared.infra.http.DestinationId;
import de.hsh.favs.sharewise.shared.infra.http.InterServiceHttpClient;
import de.hsh.favs.sharewise.shared.infra.http.ResponseContract;
import de.hsh.favs.sharewise.shared.result.Result;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicInteger;

/** Counts facade {@code execute} calls, including local refusals that never reach the peer. */
public final class CountingInterServiceHttpClient implements InterServiceHttpClient {
    private final InterServiceHttpClient delegate;
    private final AtomicInteger dispatches;

    public CountingInterServiceHttpClient(InterServiceHttpClient delegate, AtomicInteger dispatches) {
        this.delegate = Objects.requireNonNull(delegate, "delegate");
        this.dispatches = Objects.requireNonNull(dispatches, "dispatches");
    }

    @Override
    public <T> Result<T, DestinationHttpFailure> execute(
            DestinationId destination, DestinationCall call, Class<T> type) {
        dispatches.incrementAndGet();
        return delegate.execute(destination, call, type);
    }

    @Override
    public <T> Result<T, DestinationHttpFailure> execute(
            DestinationId destination, DestinationCall call, ResponseContract<T> contract) {
        dispatches.incrementAndGet();
        return delegate.execute(destination, call, contract);
    }

    @Override
    public void close() {
        delegate.close();
    }
}

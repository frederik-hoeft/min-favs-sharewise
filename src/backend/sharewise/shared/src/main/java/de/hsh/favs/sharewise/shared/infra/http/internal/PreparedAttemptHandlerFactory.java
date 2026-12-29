package de.hsh.favs.sharewise.shared.infra.http.internal;

import de.hsh.favs.sharewise.shared.infra.http.HttpDestination;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicBoolean;

final class PreparedAttemptHandlerFactory implements AttemptHandlerFactory {
    static final String ID = "prepared";
    static final int PRIORITY = 200;

    private final RequestPreparation preparation;
    private final JdkHttpExchange transport;
    private final ResponseProcessor responses;
    private final AtomicBoolean closed;

    PreparedAttemptHandlerFactory(
            RequestPreparation preparation,
            JdkHttpExchange transport,
            ResponseProcessor responses,
            AtomicBoolean closed) {
        this.preparation = preparation;
        this.transport = transport;
        this.responses = responses;
        this.closed = closed;
    }

    @Override
    public String id() {
        return ID;
    }

    @Override
    public int priority() {
        return PRIORITY;
    }

    @Override
    public AttemptDispatch create(HttpDestination destination, Optional<AttemptDispatch> next) {
        if (next.isPresent()) {
            throw new IllegalStateException("Prepared attempt is terminal");
        }
        return new PreparedAttemptHandler(destination, preparation, transport, responses, closed);
    }
}

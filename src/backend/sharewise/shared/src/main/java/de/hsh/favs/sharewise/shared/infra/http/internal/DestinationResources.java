package de.hsh.favs.sharewise.shared.infra.http.internal;

import de.hsh.favs.sharewise.shared.infra.http.DestinationBinding;
import de.hsh.favs.sharewise.shared.infra.http.InterServiceClientName;
import de.hsh.favs.sharewise.shared.infra.http.PreExecutionGuard;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;

/** Per-destination collaborators for handler factories, including terminal internals. */
final class DestinationResources implements DestinationBinding {
    private final InterServiceClientName client;
    private final List<PreExecutionGuard> guards;
    private final AtomicBoolean closed;
    private final RequestPreparation preparation;
    private final JdkHttpExchange transport;
    private final ResponseProcessor responses;
    private final AtomicReference<Supplier<String>> diagnostics;

    DestinationResources(
            InterServiceClientName client,
            List<PreExecutionGuard> guards,
            AtomicBoolean closed,
            RequestPreparation preparation,
            JdkHttpExchange transport,
            ResponseProcessor responses,
            AtomicReference<Supplier<String>> diagnostics) {
        this.client = Objects.requireNonNull(client, "client");
        this.guards = List.copyOf(Objects.requireNonNull(guards, "guards"));
        this.closed = Objects.requireNonNull(closed, "closed");
        this.preparation = Objects.requireNonNull(preparation, "preparation");
        this.transport = Objects.requireNonNull(transport, "transport");
        this.responses = Objects.requireNonNull(responses, "responses");
        this.diagnostics = Objects.requireNonNull(diagnostics, "diagnostics");
    }

    @Override
    public InterServiceClientName client() {
        return client;
    }

    @Override
    public List<PreExecutionGuard> guards() {
        return guards;
    }

    @Override
    public boolean closed() {
        return closed.get();
    }

    AtomicBoolean closedFlag() {
        return closed;
    }

    RequestPreparation preparation() {
        return preparation;
    }

    JdkHttpExchange transport() {
        return transport;
    }

    ResponseProcessor responses() {
        return responses;
    }

    void recordBreakerDiagnostics(Supplier<String> label) {
        diagnostics.set(Objects.requireNonNull(label, "label"));
    }

    Supplier<String> breakerDiagnostics() {
        return diagnostics.get();
    }
}

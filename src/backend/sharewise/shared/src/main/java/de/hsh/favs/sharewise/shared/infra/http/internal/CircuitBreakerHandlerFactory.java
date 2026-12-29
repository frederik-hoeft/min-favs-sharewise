package de.hsh.favs.sharewise.shared.infra.http.internal;

import de.hsh.favs.sharewise.shared.infra.http.HttpDestination;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Consumer;

final class CircuitBreakerHandlerFactory implements AttemptHandlerFactory {
    static final String ID = "breaker";
    static final int PRIORITY = 100;

    private final Consumer<CircuitBreaker> onCreated;

    CircuitBreakerHandlerFactory() {
        this(breaker -> {
        });
    }

    CircuitBreakerHandlerFactory(Consumer<CircuitBreaker> onCreated) {
        this.onCreated = Objects.requireNonNull(onCreated, "onCreated");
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
        AttemptDispatch inner = next.orElseThrow(() -> new IllegalStateException("Circuit breaker requires next"));
        CircuitBreaker breaker = CircuitBreaker.of(destination.id().name(),
            DestinationRuntime.circuitBreakerConfig(destination.resilience()));
        onCreated.accept(breaker);
        return new CircuitBreakerHandler(destination.id(), breaker, inner);
    }
}

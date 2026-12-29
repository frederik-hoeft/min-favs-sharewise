package de.hsh.favs.sharewise.shared.infra.http.internal;

import de.hsh.favs.sharewise.shared.infra.http.HttpDestination;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import java.util.Optional;

final class CircuitBreakerHandlerFactory implements AttemptHandlerFactory {
    static final String ID = "breaker";
    static final int PRIORITY = 100;

    private CircuitBreaker breaker;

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
        breaker = CircuitBreaker.of(destination.id().name(),
            DestinationRuntime.circuitBreakerConfig(destination.resilience()));
        return new CircuitBreakerHandler(destination.id(), breaker,
            next.orElseThrow(() -> new IllegalStateException("Circuit breaker requires next")));
    }

    Optional<CircuitBreaker> breaker() {
        return Optional.ofNullable(breaker);
    }
}

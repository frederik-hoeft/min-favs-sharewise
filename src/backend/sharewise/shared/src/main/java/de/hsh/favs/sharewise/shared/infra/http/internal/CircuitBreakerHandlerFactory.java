package de.hsh.favs.sharewise.shared.infra.http.internal;

import de.hsh.favs.sharewise.shared.infra.http.DestinationResiliencePolicy;
import de.hsh.favs.sharewise.shared.infra.http.HttpDestination;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerConfig;
import java.time.Duration;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Consumer;
import java.util.function.Supplier;

final class CircuitBreakerHandlerFactory implements AttemptHandlerFactory {
    static final String ID = "breaker";
    static final int PRIORITY = 100;

    private final Consumer<Supplier<String>> onDiagnostics;

    CircuitBreakerHandlerFactory() {
        this(diagnostics -> {
        });
    }

    CircuitBreakerHandlerFactory(Consumer<Supplier<String>> onDiagnostics) {
        this.onDiagnostics = Objects.requireNonNull(onDiagnostics, "onDiagnostics");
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
            circuitBreakerConfig(destination.resilience()));
        onDiagnostics.accept(() -> breaker.getState().toString());
        return new CircuitBreakerHandler(destination.id(), breaker, inner);
    }

    static CircuitBreakerConfig circuitBreakerConfig(DestinationResiliencePolicy resilience) {
        DestinationResiliencePolicy.CircuitBreakerPolicy breaker = resilience.breaker();
        return CircuitBreakerConfig.custom()
            .failureRateThreshold(breaker.failureRateThreshold())
            .slidingWindowSize(breaker.slidingWindowSize())
            .minimumNumberOfCalls(breaker.minimumCalls())
            .waitDurationInOpenState(breaker.openWait())
            .permittedNumberOfCallsInHalfOpenState(breaker.halfOpenCalls())
            .slowCallRateThreshold(100.0f)
            .slowCallDurationThreshold(Duration.ofHours(24))
            .build();
    }
}

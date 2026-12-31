package de.hsh.favs.sharewise.shared.infra.http.internal;

import de.hsh.favs.sharewise.shared.infra.http.AttemptDispatch;
import de.hsh.favs.sharewise.shared.infra.http.AttemptHandlerFactory;
import de.hsh.favs.sharewise.shared.infra.http.DestinationBinding;
import de.hsh.favs.sharewise.shared.infra.http.DestinationResiliencePolicy;
import de.hsh.favs.sharewise.shared.infra.http.HttpDestination;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerConfig;
import java.time.Duration;
import java.util.Optional;

final class CircuitBreakerHandlerFactory implements AttemptHandlerFactory {
    @Override
    public AttemptDispatch create(HttpDestination destination, DestinationBinding binding,
            Optional<AttemptDispatch> next) {
        AttemptDispatch inner = next.orElseThrow(() -> new IllegalStateException("Circuit breaker requires next"));
        if (!(binding instanceof DestinationResources resources)) {
            throw new IllegalStateException("Circuit breaker requires destination resources");
        }
        CircuitBreaker breaker = CircuitBreaker.of(destination.id().name(),
            circuitBreakerConfig(destination.resilience()));
        resources.recordBreakerDiagnostics(() -> breaker.getState().toString());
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

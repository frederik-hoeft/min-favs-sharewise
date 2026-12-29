package de.hsh.favs.sharewise.shared.infra.http.internal;

import de.hsh.favs.sharewise.shared.infra.http.HttpDestination;
import de.hsh.favs.sharewise.shared.infra.http.InterServicePipeline;
import de.hsh.favs.sharewise.shared.infra.http.PreExecutionGuard;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

/** Unpublished factory lists for the published {@link InterServicePipeline} sets. */
final class DispatchRecipes {
    private DispatchRecipes() {
    }

    static LogicalAttemptAdapterFactory adapter(HttpDestination destination, InterServicePipeline factorySet) {
        return switch (factorySet) {
            case SERVICE_DELIVERY -> new OnceAdapterFactory();
            case AUTHORITY -> destination.resilience().retry().maxRetries() >= 1
                ? new RetryAdapterFactory()
                : new OnceAdapterFactory();
        };
    }

    static List<LogicalHandlerFactory> logical() {
        return List.of(new BulkheadHandlerFactory());
    }

    static List<AttemptHandlerFactory> attempts(
            InterServicePipeline factorySet,
            List<PreExecutionGuard> guards,
            RequestPreparation preparation,
            JdkHttpExchange transport,
            ResponseProcessor responses,
            AtomicBoolean closed,
            Consumer<CircuitBreaker> onBreaker) {
        AttemptGateHandlerFactory gate = new AttemptGateHandlerFactory(guards);
        PreparedAttemptHandlerFactory prepared =
            new PreparedAttemptHandlerFactory(preparation, transport, responses, closed);
        return switch (factorySet) {
            case AUTHORITY -> List.of(gate, new CircuitBreakerHandlerFactory(onBreaker), prepared);
            case SERVICE_DELIVERY -> List.of(gate, prepared);
        };
    }
}

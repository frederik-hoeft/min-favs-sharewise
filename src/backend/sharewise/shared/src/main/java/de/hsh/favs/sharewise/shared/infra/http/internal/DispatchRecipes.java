package de.hsh.favs.sharewise.shared.infra.http.internal;

import de.hsh.favs.sharewise.shared.infra.http.HttpDestination;
import de.hsh.favs.sharewise.shared.infra.http.InterServicePipeline;
import de.hsh.favs.sharewise.shared.infra.http.PreExecutionGuard;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import java.util.function.Supplier;

/** Unpublished factory lists for published pipelines. */
final class DispatchRecipes {
    private DispatchRecipes() {
    }

    static LogicalAttemptAdapterFactory adapter(HttpDestination destination, InterServicePipeline pipeline) {
        return switch (pipeline) {
            case SERVICE_DELIVERY -> new OnceAdapterFactory();
            case AUTHORITY -> destination.resilience().retry().maxRetries() >= 1
                ? new RetryAdapterFactory()
                : new OnceAdapterFactory();
        };
    }

    static List<LogicalHandlerFactory> logical() {
        return List.of(new BulkheadHandlerFactory());
    }

    static List<AttemptHandlerFactory> attemptWrappers(
            InterServicePipeline pipeline, Consumer<Supplier<String>> onBreakerDiagnostics) {
        return switch (pipeline) {
            case AUTHORITY -> List.of(new CircuitBreakerHandlerFactory(onBreakerDiagnostics));
            case SERVICE_DELIVERY -> List.of();
        };
    }

    static List<AttemptHandlerFactory> attempts(
            List<PreExecutionGuard> guards,
            RequestPreparation preparation,
            JdkHttpExchange transport,
            ResponseProcessor responses,
            AtomicBoolean closed,
            List<AttemptHandlerFactory> extraAttemptHandlers) {
        AttemptGateHandlerFactory gate = new AttemptGateHandlerFactory(guards);
        PreparedAttemptHandlerFactory prepared =
            new PreparedAttemptHandlerFactory(preparation, transport, responses, closed);
        ArrayList<AttemptHandlerFactory> attempts = new ArrayList<>();
        attempts.add(gate);
        attempts.addAll(extraAttemptHandlers);
        attempts.add(prepared);
        return List.copyOf(attempts);
    }
}

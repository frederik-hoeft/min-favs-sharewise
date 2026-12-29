package de.hsh.favs.sharewise.shared.infra.http.internal;

import de.hsh.favs.sharewise.shared.infra.http.HttpDestination;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

/**
 * Folds priority-ordered factories into one logical dispatch pipeline.
 *
 * <p>Cardinality only: zero or more logical handlers, exactly one adapter,
 * at least one attempt handler. Duplicate identities or priorities in a scope
 * fail at construction.
 */
final class PipelineComposer {
    private PipelineComposer() {
    }

    static LogicalDispatch compose(
            HttpDestination destination,
            List<LogicalHandlerFactory> logical,
            LogicalAttemptAdapterFactory adapter,
            List<AttemptHandlerFactory> attempts) {
        Objects.requireNonNull(destination, "destination");
        Objects.requireNonNull(logical, "logical");
        Objects.requireNonNull(adapter, "adapter");
        Objects.requireNonNull(attempts, "attempts");
        if (attempts.isEmpty()) {
            throw new IllegalStateException("At least one attempt handler is required");
        }
        validateScope("logical", logical.stream().map(factory -> new Identity(factory.id(), factory.priority())).toList());
        validateScope("attempt", attempts.stream().map(factory -> new Identity(factory.id(), factory.priority())).toList());
        AttemptDispatch attemptChain = foldAttempts(destination, attempts);
        LogicalDispatch pipeline = adapter.create(destination, attemptChain);
        Objects.requireNonNull(pipeline, "adapter");
        List<LogicalHandlerFactory> orderedLogical = sortedLogical(logical);
        for (int index = orderedLogical.size() - 1; index >= 0; index--) {
            pipeline = Objects.requireNonNull(
                orderedLogical.get(index).create(destination, pipeline), "logical handler");
        }
        return pipeline;
    }

    private static AttemptDispatch foldAttempts(HttpDestination destination, List<AttemptHandlerFactory> attempts) {
        List<AttemptHandlerFactory> ordered = new ArrayList<>(attempts);
        ordered.sort(Comparator.comparingInt(AttemptHandlerFactory::priority));
        AttemptDispatch chain = null;
        for (int index = ordered.size() - 1; index >= 0; index--) {
            Optional<AttemptDispatch> next = Optional.ofNullable(chain);
            chain = Objects.requireNonNull(ordered.get(index).create(destination, next), "attempt handler");
        }
        return chain;
    }

    private static List<LogicalHandlerFactory> sortedLogical(List<LogicalHandlerFactory> logical) {
        List<LogicalHandlerFactory> ordered = new ArrayList<>(logical);
        ordered.sort(Comparator.comparingInt(LogicalHandlerFactory::priority));
        return ordered;
    }

    private static void validateScope(String scope, List<Identity> identities) {
        Set<String> ids = new HashSet<>();
        Set<Integer> priorities = new HashSet<>();
        for (Identity identity : identities) {
            if (identity.id() == null || identity.id().isBlank()) {
                throw new IllegalStateException("Blank " + scope + " handler id");
            }
            if (!ids.add(identity.id())) {
                throw new IllegalStateException("Duplicate " + scope + " handler id: " + identity.id());
            }
            if (!priorities.add(identity.priority())) {
                throw new IllegalStateException("Duplicate " + scope + " handler priority: " + identity.priority());
            }
        }
    }

    private record Identity(String id, int priority) {
    }
}

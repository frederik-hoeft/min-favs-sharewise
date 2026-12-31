package de.hsh.favs.sharewise.shared.infra.http.internal;

import de.hsh.favs.sharewise.shared.infra.http.AttemptDispatch;
import de.hsh.favs.sharewise.shared.infra.http.AttemptHandlerRegistration;
import de.hsh.favs.sharewise.shared.infra.http.DestinationBinding;
import de.hsh.favs.sharewise.shared.infra.http.HttpDestination;
import de.hsh.favs.sharewise.shared.infra.http.InterServiceClientName;
import de.hsh.favs.sharewise.shared.infra.http.LogicalAttemptAdapterRegistration;
import de.hsh.favs.sharewise.shared.infra.http.LogicalDispatch;
import de.hsh.favs.sharewise.shared.infra.http.LogicalHandlerRegistration;
import de.hsh.favs.sharewise.shared.infra.http.MiddlewareRegistrations;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

/**
 * Folds priority-ordered registrations into one logical dispatch pipeline.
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
            DestinationBinding binding,
            MiddlewareRegistrations registrations) {
        Objects.requireNonNull(registrations, "registrations");
        return compose(
            destination,
            binding,
            registrations.logical(),
            List.of(registrations.adapter()),
            registrations.attempts());
    }

    static LogicalDispatch compose(
            HttpDestination destination,
            DestinationBinding binding,
            List<LogicalHandlerRegistration> logical,
            List<LogicalAttemptAdapterRegistration> adapters,
            List<AttemptHandlerRegistration> attempts) {
        Objects.requireNonNull(destination, "destination");
        Objects.requireNonNull(binding, "binding");
        Objects.requireNonNull(logical, "logical");
        Objects.requireNonNull(adapters, "adapters");
        Objects.requireNonNull(attempts, "attempts");
        if (adapters.size() != 1) {
            throw new IllegalStateException("Exactly one logical-to-attempt adapter is required");
        }
        if (attempts.isEmpty()) {
            throw new IllegalStateException("At least one attempt handler is required");
        }
        validateClient(logical, adapters, attempts);
        validateScope("logical", logical.stream()
            .map(registration -> new Identity(registration.id(), registration.priority()))
            .toList());
        validateScope("attempt", attempts.stream()
            .map(registration -> new Identity(registration.id(), registration.priority()))
            .toList());
        AttemptDispatch attemptChain = foldAttempts(destination, binding, attempts);
        LogicalDispatch pipeline = adapters.getFirst().factory().create(destination, binding, attemptChain);
        Objects.requireNonNull(pipeline, "adapter");
        List<LogicalHandlerRegistration> orderedLogical = sortedLogical(logical);
        for (int index = orderedLogical.size() - 1; index >= 0; index--) {
            pipeline = Objects.requireNonNull(
                orderedLogical.get(index).factory().create(destination, binding, pipeline), "logical handler");
        }
        return pipeline;
    }

    private static AttemptDispatch foldAttempts(
            HttpDestination destination,
            DestinationBinding binding,
            List<AttemptHandlerRegistration> attempts) {
        List<AttemptHandlerRegistration> ordered = new ArrayList<>(attempts);
        ordered.sort(Comparator.comparingInt(AttemptHandlerRegistration::priority));
        AttemptDispatch chain = null;
        for (int index = ordered.size() - 1; index >= 0; index--) {
            Optional<AttemptDispatch> next = Optional.ofNullable(chain);
            chain = Objects.requireNonNull(
                ordered.get(index).factory().create(destination, binding, next), "attempt handler");
        }
        return chain;
    }

    private static List<LogicalHandlerRegistration> sortedLogical(List<LogicalHandlerRegistration> logical) {
        List<LogicalHandlerRegistration> ordered = new ArrayList<>(logical);
        ordered.sort(Comparator.comparingInt(LogicalHandlerRegistration::priority));
        return ordered;
    }

    private static void validateClient(
            List<LogicalHandlerRegistration> logical,
            List<LogicalAttemptAdapterRegistration> adapters,
            List<AttemptHandlerRegistration> attempts) {
        InterServiceClientName client = adapters.getFirst().client();
        for (LogicalHandlerRegistration registration : logical) {
            requireSameClient(client, registration.client());
        }
        for (LogicalAttemptAdapterRegistration registration : adapters) {
            requireSameClient(client, registration.client());
        }
        for (AttemptHandlerRegistration registration : attempts) {
            requireSameClient(client, registration.client());
        }
    }

    private static void requireSameClient(InterServiceClientName expected, InterServiceClientName actual) {
        if (!expected.equals(actual)) {
            throw new IllegalStateException("Mixed client names in one composition");
        }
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

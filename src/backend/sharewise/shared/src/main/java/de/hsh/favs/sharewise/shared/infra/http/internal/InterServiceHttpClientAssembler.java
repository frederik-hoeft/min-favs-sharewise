package de.hsh.favs.sharewise.shared.infra.http.internal;

import de.hsh.favs.sharewise.shared.infra.http.AttemptHandlerRegistration;
import de.hsh.favs.sharewise.shared.infra.http.InterServiceClientDefinition;
import de.hsh.favs.sharewise.shared.infra.http.InterServiceClientName;
import de.hsh.favs.sharewise.shared.infra.http.LogicalAttemptAdapterRegistration;
import de.hsh.favs.sharewise.shared.infra.http.LogicalHandlerRegistration;
import de.hsh.favs.sharewise.shared.infra.http.MiddlewareContribution;
import de.hsh.favs.sharewise.shared.infra.http.MiddlewareRegistrations;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/** Groups standalone or Spring registration beans by named-client definition. */
final class InterServiceHttpClientAssembler {
    private InterServiceHttpClientAssembler() {
    }

    static Map<InterServiceClientName, AssembledClient> assemble(
            List<InterServiceClientDefinition> definitions,
            List<LogicalHandlerRegistration> logical,
            List<LogicalAttemptAdapterRegistration> adapters,
            List<AttemptHandlerRegistration> attempts,
            List<MiddlewareContribution> contributions) {
        Objects.requireNonNull(definitions, "definitions");
        Objects.requireNonNull(logical, "logical");
        Objects.requireNonNull(adapters, "adapters");
        Objects.requireNonNull(attempts, "attempts");
        Objects.requireNonNull(contributions, "contributions");
        Map<InterServiceClientName, InterServiceClientDefinition> byName = new LinkedHashMap<>();
        for (InterServiceClientDefinition definition : definitions) {
            Objects.requireNonNull(definition, "definition");
            if (byName.putIfAbsent(definition.name(), definition) != null) {
                throw new IllegalStateException("Duplicate HTTP client definition: " + definition.name().value());
            }
        }
        if (byName.isEmpty()) {
            throw new IllegalStateException("At least one HTTP client definition is required");
        }
        Map<InterServiceClientName, List<LogicalHandlerRegistration>> logicalByClient = emptyBuckets(byName);
        Map<InterServiceClientName, List<LogicalAttemptAdapterRegistration>> adaptersByClient = emptyBuckets(byName);
        Map<InterServiceClientName, List<AttemptHandlerRegistration>> attemptsByClient = emptyBuckets(byName);
        associateLogical(byName, logicalByClient, logical);
        associateAdapters(byName, adaptersByClient, adapters);
        associateAttempts(byName, attemptsByClient, attempts);
        for (MiddlewareContribution contribution : contributions) {
            Objects.requireNonNull(contribution, "contribution");
            associateLogical(byName, logicalByClient, contribution.logical());
            associateAdapters(byName, adaptersByClient, contribution.adapters());
            associateAttempts(byName, attemptsByClient, contribution.attempts());
        }
        Map<InterServiceClientName, AssembledClient> assembled = new LinkedHashMap<>();
        for (Map.Entry<InterServiceClientName, InterServiceClientDefinition> entry : byName.entrySet()) {
            InterServiceClientName client = entry.getKey();
            List<LogicalAttemptAdapterRegistration> clientAdapters = adaptersByClient.get(client);
            if (clientAdapters.size() != 1) {
                throw new IllegalStateException("Exactly one logical-to-attempt adapter is required");
            }
            assembled.put(client, new AssembledClient(entry.getValue(), new MiddlewareRegistrations(
                logicalByClient.get(client), clientAdapters.getFirst(), attemptsByClient.get(client))));
        }
        return Map.copyOf(assembled);
    }

    private static <T> Map<InterServiceClientName, List<T>> emptyBuckets(
            Map<InterServiceClientName, InterServiceClientDefinition> byName) {
        Map<InterServiceClientName, List<T>> buckets = new LinkedHashMap<>();
        for (InterServiceClientName client : byName.keySet()) {
            buckets.put(client, new ArrayList<>());
        }
        return buckets;
    }

    private static void associateLogical(
            Map<InterServiceClientName, InterServiceClientDefinition> byName,
            Map<InterServiceClientName, List<LogicalHandlerRegistration>> buckets,
            List<LogicalHandlerRegistration> registrations) {
        for (LogicalHandlerRegistration registration : registrations) {
            Objects.requireNonNull(registration, "logical");
            buckets.get(requireKnown(byName, registration.client())).add(registration);
        }
    }

    private static void associateAdapters(
            Map<InterServiceClientName, InterServiceClientDefinition> byName,
            Map<InterServiceClientName, List<LogicalAttemptAdapterRegistration>> buckets,
            List<LogicalAttemptAdapterRegistration> registrations) {
        for (LogicalAttemptAdapterRegistration registration : registrations) {
            Objects.requireNonNull(registration, "adapter");
            buckets.get(requireKnown(byName, registration.client())).add(registration);
        }
    }

    private static void associateAttempts(
            Map<InterServiceClientName, InterServiceClientDefinition> byName,
            Map<InterServiceClientName, List<AttemptHandlerRegistration>> buckets,
            List<AttemptHandlerRegistration> registrations) {
        for (AttemptHandlerRegistration registration : registrations) {
            Objects.requireNonNull(registration, "attempt");
            buckets.get(requireKnown(byName, registration.client())).add(registration);
        }
    }

    private static InterServiceClientName requireKnown(
            Map<InterServiceClientName, InterServiceClientDefinition> byName, InterServiceClientName client) {
        if (!byName.containsKey(client)) {
            throw new IllegalStateException("Unknown HTTP client: " + client.value());
        }
        return client;
    }

    record AssembledClient(InterServiceClientDefinition definition, MiddlewareRegistrations registrations) {
    }
}

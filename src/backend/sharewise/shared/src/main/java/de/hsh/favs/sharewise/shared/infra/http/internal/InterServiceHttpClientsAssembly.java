package de.hsh.favs.sharewise.shared.infra.http.internal;

import de.hsh.favs.sharewise.shared.infra.http.AttemptHandlerRegistration;
import de.hsh.favs.sharewise.shared.infra.http.DirectUserCredentialSource;
import de.hsh.favs.sharewise.shared.infra.http.InterServiceClientDefinition;
import de.hsh.favs.sharewise.shared.infra.http.InterServiceClientName;
import de.hsh.favs.sharewise.shared.infra.http.InterServiceHttpClient;
import de.hsh.favs.sharewise.shared.infra.http.InterServiceHttpClients;
import de.hsh.favs.sharewise.shared.infra.http.LogicalAttemptAdapterRegistration;
import de.hsh.favs.sharewise.shared.infra.http.LogicalHandlerRegistration;
import de.hsh.favs.sharewise.shared.infra.http.MiddlewareContribution;
import de.hsh.favs.sharewise.shared.infra.security.JwtSignatureService;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.springframework.beans.factory.ObjectProvider;

/** Constructor-injected startup assembler for named {@link InterServiceHttpClient}s. */
public final class InterServiceHttpClientsAssembly implements AutoCloseable {
    private final Map<InterServiceClientName, InterServiceHttpClient> clients;

    public InterServiceHttpClientsAssembly(
            List<InterServiceClientDefinition> definitions,
            ObjectProvider<LogicalHandlerRegistration> logical,
            ObjectProvider<LogicalAttemptAdapterRegistration> adapters,
            ObjectProvider<AttemptHandlerRegistration> attempts,
            ObjectProvider<MiddlewareContribution> contributions,
            ObjectProvider<JwtSignatureService> signatures,
            ObjectProvider<DirectUserCredentialSource> credentials) {
        Objects.requireNonNull(definitions, "definitions");
        List<LogicalHandlerRegistration> logicalRegistrations = logical.orderedStream().toList();
        List<LogicalAttemptAdapterRegistration> adapterRegistrations = adapters.orderedStream().toList();
        List<AttemptHandlerRegistration> attemptRegistrations = attempts.orderedStream().toList();
        List<MiddlewareContribution> contributionRegistrations = contributions.orderedStream().toList();
        if (definitions.isEmpty()) {
            if (!logicalRegistrations.isEmpty() || !adapterRegistrations.isEmpty()
                    || !attemptRegistrations.isEmpty() || !contributionRegistrations.isEmpty()) {
                throw new IllegalStateException("Unknown HTTP client on a registration with no client definition");
            }
            this.clients = Map.of();
            return;
        }
        Map<InterServiceClientName, InterServiceHttpClientAssembler.AssembledClient> assembled =
            InterServiceHttpClientAssembler.assemble(
                definitions, logicalRegistrations, adapterRegistrations, attemptRegistrations,
                contributionRegistrations);
        JwtSignatureService signer = Objects.requireNonNull(signatures.getObject(), "signatures");
        Map<InterServiceClientName, InterServiceHttpClient> created = new LinkedHashMap<>();
        try {
            for (InterServiceHttpClientAssembler.AssembledClient client : assembled.values()) {
                created.put(client.definition().name(), InterServiceHttpClients.create(
                    client.definition(), signer, credentials, client.registrations()));
            }
        } catch (RuntimeException | Error failure) {
            closeAll(created);
            throw failure;
        }
        this.clients = Map.copyOf(created);
    }

    public InterServiceHttpClient require(InterServiceClientName name) {
        InterServiceHttpClient client = clients.get(Objects.requireNonNull(name, "name"));
        if (client == null) {
            throw new IllegalStateException("Unknown HTTP client: " + name.value());
        }
        return client;
    }

    Map<InterServiceClientName, InterServiceHttpClient> clients() {
        return clients;
    }

    @Override
    public void close() {
        RuntimeException failure = closeAll(clients);
        if (failure != null) {
            throw failure;
        }
    }

    private static RuntimeException closeAll(Map<InterServiceClientName, InterServiceHttpClient> clients) {
        RuntimeException failure = null;
        for (InterServiceHttpClient client : clients.values()) {
            try {
                client.close();
            } catch (RuntimeException exception) {
                if (failure == null) {
                    failure = exception;
                } else {
                    failure.addSuppressed(exception);
                }
            }
        }
        return failure;
    }
}

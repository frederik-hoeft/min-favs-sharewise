package de.hsh.favs.sharewise.shared.infra.http.internal;

import de.hsh.favs.sharewise.shared.infra.http.AttemptHandlerRegistration;
import de.hsh.favs.sharewise.shared.infra.http.HttpMiddlewareTemplates;
import de.hsh.favs.sharewise.shared.infra.http.InterServiceClientName;
import de.hsh.favs.sharewise.shared.infra.http.LogicalAttemptAdapterRegistration;
import de.hsh.favs.sharewise.shared.infra.http.LogicalHandlerRegistration;
import de.hsh.favs.sharewise.shared.infra.http.MiddlewareRegistrations;
import java.util.List;

/** Registration lists for the authority and service-delivery templates. */
public final class HttpMiddlewareTemplateSupport {
    private HttpMiddlewareTemplateSupport() {
    }

    public static MiddlewareRegistrations authority(InterServiceClientName client) {
        return new MiddlewareRegistrations(
            List.of(new LogicalHandlerRegistration(client, HttpMiddlewareTemplates.BULKHEAD_ID,
                HttpMiddlewareTemplates.BULKHEAD_PRIORITY, new BulkheadHandlerFactory())),
            new LogicalAttemptAdapterRegistration(client, HttpMiddlewareTemplates.ADAPTER_ID,
                new AuthorityAdapterFactory()),
            List.of(
                new AttemptHandlerRegistration(client, HttpMiddlewareTemplates.GATE_ID,
                    HttpMiddlewareTemplates.GATE_PRIORITY, new AttemptGateHandlerFactory()),
                new AttemptHandlerRegistration(client, HttpMiddlewareTemplates.BREAKER_ID,
                    HttpMiddlewareTemplates.BREAKER_PRIORITY, new CircuitBreakerHandlerFactory()),
                new AttemptHandlerRegistration(client, HttpMiddlewareTemplates.PREPARED_ID,
                    HttpMiddlewareTemplates.PREPARED_PRIORITY, new PreparedAttemptHandlerFactory())));
    }

    public static MiddlewareRegistrations delivery(InterServiceClientName client) {
        return new MiddlewareRegistrations(
            List.of(new LogicalHandlerRegistration(client, HttpMiddlewareTemplates.BULKHEAD_ID,
                HttpMiddlewareTemplates.BULKHEAD_PRIORITY, new BulkheadHandlerFactory())),
            new LogicalAttemptAdapterRegistration(client, HttpMiddlewareTemplates.ADAPTER_ID,
                new OnceAdapterFactory()),
            List.of(
                new AttemptHandlerRegistration(client, HttpMiddlewareTemplates.GATE_ID,
                    HttpMiddlewareTemplates.GATE_PRIORITY, new AttemptGateHandlerFactory()),
                new AttemptHandlerRegistration(client, HttpMiddlewareTemplates.PREPARED_ID,
                    HttpMiddlewareTemplates.PREPARED_PRIORITY, new PreparedAttemptHandlerFactory())));
    }

    static MiddlewareRegistrations retryWithoutBreaker(InterServiceClientName client) {
        return new MiddlewareRegistrations(
            List.of(new LogicalHandlerRegistration(client, HttpMiddlewareTemplates.BULKHEAD_ID,
                HttpMiddlewareTemplates.BULKHEAD_PRIORITY, new BulkheadHandlerFactory())),
            new LogicalAttemptAdapterRegistration(client, HttpMiddlewareTemplates.ADAPTER_ID,
                new RetryAdapterFactory()),
            List.of(
                new AttemptHandlerRegistration(client, HttpMiddlewareTemplates.GATE_ID,
                    HttpMiddlewareTemplates.GATE_PRIORITY, new AttemptGateHandlerFactory()),
                new AttemptHandlerRegistration(client, HttpMiddlewareTemplates.PREPARED_ID,
                    HttpMiddlewareTemplates.PREPARED_PRIORITY, new PreparedAttemptHandlerFactory())));
    }
}

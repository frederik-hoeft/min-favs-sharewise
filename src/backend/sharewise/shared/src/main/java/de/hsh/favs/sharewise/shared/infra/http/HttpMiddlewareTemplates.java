package de.hsh.favs.sharewise.shared.infra.http;

import de.hsh.favs.sharewise.shared.infra.http.internal.HttpMiddlewareTemplateSupport;
import java.util.List;

/**
 * Reusable authority and service-delivery registration templates.
 *
 * <p>Each helper emits ordinary registrations for a supplied client name.
 * Independent contributions must use distinct identities and priorities.
 */
public final class HttpMiddlewareTemplates {
    public static final InterServiceClientName STANDALONE = InterServiceClientName.of("standalone");

    public static final String BULKHEAD_ID = "bulkhead";
    public static final String ADAPTER_ID = "adapter";
    public static final String GATE_ID = "gate";
    public static final String BREAKER_ID = "breaker";
    public static final String PREPARED_ID = "prepared";

    public static final int BULKHEAD_PRIORITY = 0;
    public static final int GATE_PRIORITY = 0;
    public static final int BREAKER_PRIORITY = 100;
    public static final int PREPARED_PRIORITY = 200;

    private HttpMiddlewareTemplates() {
    }

    public static MiddlewareRegistrations authority() {
        return authority(STANDALONE);
    }

    public static MiddlewareRegistrations authority(InterServiceClientName client) {
        return HttpMiddlewareTemplateSupport.authority(client);
    }

    public static MiddlewareRegistrations delivery() {
        return delivery(STANDALONE);
    }

    public static MiddlewareRegistrations delivery(InterServiceClientName client) {
        return HttpMiddlewareTemplateSupport.delivery(client);
    }

    public static MiddlewareContribution contribution(MiddlewareRegistrations registrations) {
        return new MiddlewareContribution(
            registrations.logical(), List.of(registrations.adapter()), registrations.attempts());
    }
}

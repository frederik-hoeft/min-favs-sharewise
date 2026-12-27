package de.hsh.favs.sharewise.brokerpublication.internal;

import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import org.springframework.modulith.events.EventExternalizationConfiguration;
import org.springframework.modulith.events.core.ConditionalEventListener;
import org.springframework.modulith.events.support.EventExternalizationTransport;
import org.springframework.transaction.event.TransactionalEventListener;

/**
 * Registry-backed broker publication listener for the four V1 facts (P9.3a, D1).
 *
 * <p>Spring Modulith records one obligation per selected fact for {@link #LISTENER_ID} in the
 * producer's transaction. After commit the listener only hands the fact to the transport and
 * returns its future; the registry's completion interceptor completes the publication when the
 * future succeeds and marks it failed otherwise. No application or request thread waits for a
 * broker: sending and confirm handling run on the transport's own bounded executors.
 */
public class BrokerFactExternalizer implements ConditionalEventListener {

    /** Stable listener identifier persisted in {@code messaging.event_publication}. */
    public static final String LISTENER_ID = "sharewise.broker-fact-publication.v1";

    private final EventExternalizationConfiguration configuration;
    private final EventExternalizationTransport transport;

    BrokerFactExternalizer(EventExternalizationConfiguration configuration, EventExternalizationTransport transport) {
        this.configuration = Objects.requireNonNull(configuration, "configuration");
        this.transport = Objects.requireNonNull(transport, "transport");
    }

    @Override
    public boolean supports(Object event) {
        return configuration.supports(event);
    }

    @TransactionalEventListener(id = LISTENER_ID)
    public CompletableFuture<?> externalize(Object event) {
        try {
            return transport.externalize(configuration.map(event), configuration.determineTarget(event));
        } catch (RuntimeException e) {
            return CompletableFuture.failedFuture(e);
        }
    }
}

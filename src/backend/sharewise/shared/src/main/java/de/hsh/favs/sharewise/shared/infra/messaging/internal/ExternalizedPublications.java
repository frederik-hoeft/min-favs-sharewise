package de.hsh.favs.sharewise.shared.infra.messaging.internal;

import org.springframework.modulith.events.EventPublication;
import org.springframework.modulith.events.core.TargetEventPublication;

/**
 * Recognizes publications owned by Spring Modulith's broker externalizer (P9.3a, D1).
 *
 * <p>The identifier is the host's broker publication listener
 * ({@code BrokerFactExternalizer.LISTENER_ID}); shared infrastructure cannot depend on the host,
 * so the persisted value is repeated here. A publication whose identifier is unknown is treated as
 * local, so it is never left without a resubmitter.
 */
final class ExternalizedPublications {

    static final String LISTENER_ID = "sharewise.broker-fact-publication.v1";

    private ExternalizedPublications() {
    }

    static boolean isExternalized(EventPublication publication) {
        return publication instanceof TargetEventPublication target
            && LISTENER_ID.equals(target.getTargetIdentifier().getValue());
    }
}

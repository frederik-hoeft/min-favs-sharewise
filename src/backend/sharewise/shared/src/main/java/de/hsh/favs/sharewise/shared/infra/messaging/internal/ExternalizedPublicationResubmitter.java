package de.hsh.favs.sharewise.shared.infra.messaging.internal;

import java.time.Clock;
import java.time.Instant;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Predicate;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.modulith.events.EventPublication;
import org.springframework.modulith.events.IncompleteEventPublications;
import org.springframework.scheduling.annotation.Scheduled;

/**
 * Resubmits failed broker-externalized publications with their own budget (P9.3a, D1).
 *
 * <p>Same backoff rule as {@link FailedPublicationResubmitter}, which in turn skips these
 * publications. It considers every incomplete publication rather than a window of the oldest
 * failures, so old local failures can never starve broker publication; only {@code FAILED}
 * publications are selected, never in-flight ones. Publications are never abandoned.
 */
class ExternalizedPublicationResubmitter {

    private static final Logger LOG = LoggerFactory.getLogger(ExternalizedPublicationResubmitter.class);

    private final ObjectProvider<IncompleteEventPublications> incompletePublications;
    private final ExternalizedResubmissionSettings settings;
    private final Clock clock;

    ExternalizedPublicationResubmitter(ObjectProvider<IncompleteEventPublications> incompletePublications,
            ExternalizedResubmissionSettings settings, Clock clock) {
        this.incompletePublications = Objects.requireNonNull(incompletePublications, "incompletePublications");
        this.settings = Objects.requireNonNull(settings, "settings");
        this.clock = Objects.requireNonNull(clock, "clock");
    }

    @Scheduled(fixedDelayString = "${sharewise.events.externalized-resubmission.interval:PT10S}",
            initialDelayString = "${sharewise.events.externalized-resubmission.interval:PT10S}")
    void resubmitDueFailures() {
        IncompleteEventPublications incomplete = incompletePublications.getIfAvailable();
        if (incomplete == null) {
            return;
        }
        incomplete.resubmitIncompletePublications(filter(settings, clock.instant()));
    }

    static Predicate<EventPublication> filter(ExternalizedResubmissionSettings settings, Instant now) {
        AtomicInteger accepted = new AtomicInteger();
        return publication -> select(publication, now, settings, accepted);
    }

    private static boolean select(EventPublication publication, Instant now,
            ExternalizedResubmissionSettings settings, AtomicInteger accepted) {
        if (!ExternalizedPublications.isExternalized(publication)
                || publication.getStatus() != EventPublication.Status.FAILED
                || accepted.get() >= settings.maxInFlight()) {
            return false;
        }
        Instant lastAttempt = publication.getLastResubmissionDate() == null
                ? publication.getPublicationDate()
                : publication.getLastResubmissionDate();
        if (!FailedPublicationResubmitter.isDue(publication.getCompletionAttempts(), lastAttempt, now,
                settings.initialBackoff(), settings.maxBackoff())) {
            return false;
        }
        accepted.incrementAndGet();
        LOG.debug("Resubmitting externalized event publication {} after {} attempt(s)",
                publication.getIdentifier(), publication.getCompletionAttempts());
        return true;
    }
}

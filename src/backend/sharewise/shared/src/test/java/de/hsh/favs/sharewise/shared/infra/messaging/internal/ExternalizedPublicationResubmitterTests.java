package de.hsh.favs.sharewise.shared.infra.messaging.internal;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.time.Duration;
import java.time.Instant;
import java.util.function.Predicate;
import org.junit.jupiter.api.Test;
import org.springframework.modulith.events.EventPublication;
import org.springframework.modulith.events.core.PublicationTargetIdentifier;
import org.springframework.modulith.events.core.TargetEventPublication;

/** P9.3a D1: broker-externalized publications get their own resubmission budget. */
class ExternalizedPublicationResubmitterTests {

    private static final Instant NOW = Instant.parse("2026-12-27T10:00:00Z");
    private static final String EXTERNALIZER = "sharewise.broker-fact-publication.v1";

    @Test
    void recognizesOnlyThePublicationsOfTheExternalizer() {
        assertTrue(ExternalizedPublications.isExternalized(failed(EXTERNALIZER, 1)));
        assertFalse(ExternalizedPublications.isExternalized(failed("groups.iam-user-projection.v1", 1)));
        assertFalse(ExternalizedPublications.isExternalized(mock(EventPublication.class)),
            "an unknown identifier stays with the local resubmitter");
    }

    @Test
    void eachResubmitterSelectsOnlyItsOwnPublications() {
        ExternalizedResubmissionSettings externalized = new ExternalizedResubmissionSettings(null, null, null, null, null);
        EventResubmissionSettings local = new EventResubmissionSettings(null, null, null, null, null);
        Predicate<EventPublication> brokerFilter = ExternalizedPublicationResubmitter.filter(externalized, NOW);
        Predicate<EventPublication> localFilter = FailedPublicationResubmitter.options(local, NOW).getFilter();

        assertTrue(brokerFilter.test(failed(EXTERNALIZER, 1)));
        assertFalse(localFilter.test(failed(EXTERNALIZER, 1)));
        assertFalse(brokerFilter.test(failed("groups.iam-user-projection.v1", 1)));
        TargetEventPublication inFlight = failed(EXTERNALIZER, 1);
        when(inFlight.getStatus()).thenReturn(EventPublication.Status.PROCESSING);
        assertFalse(brokerFilter.test(inFlight), "in-flight publications are never resubmitted");
        assertTrue(localFilter.test(failed("groups.iam-user-projection.v1", 1)));
    }

    @Test
    void defaultsDrainAThousandOutstandingPublicationsWithinMinutes() {
        ExternalizedResubmissionSettings settings = new ExternalizedResubmissionSettings(null, null, null, null, null);
        Predicate<EventPublication> filter = ExternalizedPublicationResubmitter.filter(settings, NOW);

        int accepted = 0;
        for (int i = 0; i < 1000; i++) {
            if (filter.test(failed(EXTERNALIZER, 1))) {
                accepted++;
            }
        }

        assertEquals(100, accepted, "per run of every ten seconds");
        assertEquals(Duration.ofSeconds(10), settings.interval());
        assertEquals(Duration.ofMinutes(1), settings.maxBackoff());
        assertThrows(IllegalArgumentException.class,
            () -> new ExternalizedResubmissionSettings(Duration.ZERO, null, null, null, null));
    }

    private static TargetEventPublication failed(String listenerId, int attempts) {
        TargetEventPublication publication = mock(TargetEventPublication.class);
        when(publication.getTargetIdentifier()).thenReturn(PublicationTargetIdentifier.of(listenerId));
        when(publication.getPublicationDate()).thenReturn(NOW.minus(Duration.ofMinutes(5)));
        when(publication.getCompletionAttempts()).thenReturn(attempts);
        when(publication.getStatus()).thenReturn(EventPublication.Status.FAILED);
        return publication;
    }
}

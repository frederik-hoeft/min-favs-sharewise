package de.hsh.favs.sharewise.shared.infra.messaging.internal;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Resubmission budget for broker-externalized publications (P9.3a, D1).
 *
 * <p>Separate from local listeners: a broker outage, a closed publication gate or a topology
 * change can leave many publications outstanding, which must drain within minutes afterwards.
 */
@ConfigurationProperties(prefix = "sharewise.events.externalized-resubmission")
public record ExternalizedResubmissionSettings(Duration interval, Duration initialBackoff, Duration maxBackoff,
        Integer batchSize, Integer maxInFlight) {

    public ExternalizedResubmissionSettings {
        interval = interval == null ? Duration.ofSeconds(10) : interval;
        initialBackoff = initialBackoff == null ? Duration.ofSeconds(10) : initialBackoff;
        maxBackoff = maxBackoff == null ? Duration.ofMinutes(1) : maxBackoff;
        batchSize = batchSize == null ? 200 : batchSize;
        maxInFlight = maxInFlight == null ? 100 : maxInFlight;
        if (interval.isNegative() || interval.isZero() || initialBackoff.isNegative()
                || maxBackoff.compareTo(initialBackoff) < 0 || batchSize < 1 || maxInFlight < 1) {
            throw new IllegalArgumentException("Invalid externalized event resubmission configuration");
        }
    }
}

package de.hsh.favs.sharewise.shared.infra.http;

import java.time.Duration;
import java.util.Objects;

/**
 * Destination-scoped timeouts, retry, bulkhead and circuit-breaker settings.
 *
 * <p>Defaults are conservative for a small number of authority destinations.
 * {@code maxRetries} is additional attempts after the first; zero disables retry.
 */
public record DestinationResilience(
    Duration connectTimeout,
    Duration requestTimeout,
    int maxRetries,
    Duration retryBackoff,
    int bulkheadPermits,
    int breakerSlidingWindowSize,
    int breakerMinimumCalls,
    float breakerFailureRateThreshold,
    Duration breakerWait,
    int breakerHalfOpenCalls
) {
    public static DestinationResilience defaults() {
        return new DestinationResilience(
            Duration.ofSeconds(2),
            Duration.ofSeconds(5),
            1,
            Duration.ofMillis(50),
            32,
            8,
            4,
            50.0f,
            Duration.ofSeconds(5),
            1);
    }

    public DestinationResilience {
        Objects.requireNonNull(connectTimeout, "connectTimeout");
        Objects.requireNonNull(requestTimeout, "requestTimeout");
        Objects.requireNonNull(retryBackoff, "retryBackoff");
        Objects.requireNonNull(breakerWait, "breakerWait");
        requirePositive(connectTimeout, "connectTimeout");
        requirePositive(requestTimeout, "requestTimeout");
        if (maxRetries < 0 || maxRetries > 8) {
            throw new IllegalArgumentException("maxRetries must be between 0 and 8");
        }
        if (retryBackoff.isNegative() || retryBackoff.compareTo(Duration.ofSeconds(5)) > 0) {
            throw new IllegalArgumentException("retryBackoff must be between zero and five seconds");
        }
        if (bulkheadPermits < 1 || bulkheadPermits > 256) {
            throw new IllegalArgumentException("bulkheadPermits must be between 1 and 256");
        }
        if (breakerSlidingWindowSize < 1 || breakerSlidingWindowSize > 100) {
            throw new IllegalArgumentException("breakerSlidingWindowSize is out of range");
        }
        if (breakerMinimumCalls < 1 || breakerMinimumCalls > breakerSlidingWindowSize) {
            throw new IllegalArgumentException("breakerMinimumCalls must be within the sliding window");
        }
        if (breakerFailureRateThreshold <= 0 || breakerFailureRateThreshold > 100) {
            throw new IllegalArgumentException("breakerFailureRateThreshold must be in (0, 100]");
        }
        requirePositive(breakerWait, "breakerWait");
        if (breakerHalfOpenCalls < 1 || breakerHalfOpenCalls > 8) {
            throw new IllegalArgumentException("breakerHalfOpenCalls must be between 1 and 8");
        }
    }

    public DestinationResilience withRequestTimeout(Duration requestTimeout) {
        return new DestinationResilience(connectTimeout, requestTimeout, maxRetries, retryBackoff, bulkheadPermits,
            breakerSlidingWindowSize, breakerMinimumCalls, breakerFailureRateThreshold, breakerWait, breakerHalfOpenCalls);
    }

    public DestinationResilience withRetryBackoff(Duration retryBackoff) {
        return new DestinationResilience(connectTimeout, requestTimeout, maxRetries, retryBackoff, bulkheadPermits,
            breakerSlidingWindowSize, breakerMinimumCalls, breakerFailureRateThreshold, breakerWait, breakerHalfOpenCalls);
    }

    public DestinationResilience withBulkheadPermits(int bulkheadPermits) {
        return new DestinationResilience(connectTimeout, requestTimeout, maxRetries, retryBackoff, bulkheadPermits,
            breakerSlidingWindowSize, breakerMinimumCalls, breakerFailureRateThreshold, breakerWait, breakerHalfOpenCalls);
    }

    public DestinationResilience withBreakerWait(Duration breakerWait) {
        return new DestinationResilience(connectTimeout, requestTimeout, maxRetries, retryBackoff, bulkheadPermits,
            breakerSlidingWindowSize, breakerMinimumCalls, breakerFailureRateThreshold, breakerWait, breakerHalfOpenCalls);
    }

    public DestinationResilience withConnectTimeout(Duration connectTimeout) {
        return new DestinationResilience(connectTimeout, requestTimeout, maxRetries, retryBackoff, bulkheadPermits,
            breakerSlidingWindowSize, breakerMinimumCalls, breakerFailureRateThreshold, breakerWait, breakerHalfOpenCalls);
    }

    public DestinationResilience withMaxRetries(int maxRetries) {
        return new DestinationResilience(connectTimeout, requestTimeout, maxRetries, retryBackoff, bulkheadPermits,
            breakerSlidingWindowSize, breakerMinimumCalls, breakerFailureRateThreshold, breakerWait, breakerHalfOpenCalls);
    }

    private static void requirePositive(Duration duration, String field) {
        if (duration.isNegative() || duration.isZero()) {
            throw new IllegalArgumentException(field + " must be positive");
        }
    }
}

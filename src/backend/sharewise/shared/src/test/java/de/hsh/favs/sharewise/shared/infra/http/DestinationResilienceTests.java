package de.hsh.favs.sharewise.shared.infra.http;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import org.junit.jupiter.api.Test;

class DestinationResilienceTests {
    @Test
    void defaultsAreRepresentableAndConservative() {
        DestinationResilience defaults = DestinationResilience.defaults();
        assertEquals(Duration.ofSeconds(2), defaults.connectTimeout());
        assertEquals(Duration.ofSeconds(5), defaults.requestTimeout());
        assertEquals(1, defaults.maxRetries());
        assertEquals(Duration.ofMillis(50), defaults.retryBackoff());
        assertEquals(32, defaults.bulkheadPermits());
        assertEquals(8, defaults.breakerSlidingWindowSize());
        assertEquals(4, defaults.breakerMinimumCalls());
        assertEquals(50.0f, defaults.breakerFailureRateThreshold());
        assertEquals(Duration.ofSeconds(5), defaults.breakerWait());
        assertEquals(1, defaults.breakerHalfOpenCalls());
    }

    @Test
    void nonFiniteFailureRateIsRejected() {
        IllegalArgumentException nan = assertThrows(IllegalArgumentException.class,
            () -> DestinationResilience.defaults().withFailureRate(Float.NaN));
        assertTrue(nan.getMessage().contains("breakerFailureRateThreshold"));
        IllegalArgumentException infinity = assertThrows(IllegalArgumentException.class,
            () -> DestinationResilience.defaults().withFailureRate(Float.POSITIVE_INFINITY));
        assertTrue(infinity.getMessage().contains("breakerFailureRateThreshold"));
    }

    @Test
    void subMillisecondTimeoutsAndWaitsAreRejected() {
        assertThrows(IllegalArgumentException.class,
            () -> DestinationResilience.defaults().withRequestTimeout(Duration.ofNanos(500)));
        assertThrows(IllegalArgumentException.class,
            () -> DestinationResilience.defaults().withConnectTimeout(Duration.ofNanos(500)));
        assertThrows(IllegalArgumentException.class,
            () -> DestinationResilience.defaults().withBreakerWait(Duration.ofNanos(500)));
    }

    @Test
    void overflowDurationsAreRejectedBeforeDispatch() {
        Duration overflow = Duration.ofSeconds(Long.MAX_VALUE / 1_000L + 1L);
        assertThrows(IllegalArgumentException.class,
            () -> DestinationResilience.defaults().withRequestTimeout(overflow));
        assertThrows(IllegalArgumentException.class,
            () -> DestinationResilience.defaults().withConnectTimeout(overflow));
        assertThrows(IllegalArgumentException.class,
            () -> DestinationResilience.defaults().withBreakerWait(overflow));
    }

    @Test
    void zeroRetryBackoffRemainsAllowed() {
        DestinationResilience zero = DestinationResilience.defaults().withRetryBackoff(Duration.ZERO);
        assertEquals(Duration.ZERO, zero.retryBackoff());
        assertThrows(IllegalArgumentException.class,
            () -> DestinationResilience.defaults().withRetryBackoff(Duration.ofNanos(500)));
    }
}

package de.hsh.favs.sharewise.shared.infra.http;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import org.junit.jupiter.api.Test;

class DestinationResiliencePolicyTests {
    @Test
    void defaultsAreRepresentableAndConservative() {
        DestinationResiliencePolicy defaults = DestinationResiliencePolicy.defaults();
        assertEquals(Duration.ofSeconds(2), defaults.timeouts().connect());
        assertEquals(Duration.ofSeconds(5), defaults.timeouts().request());
        assertEquals(1, defaults.retry().maxRetries());
        assertEquals(Duration.ofMillis(50), defaults.retry().backoff());
        assertEquals(32, defaults.bulkhead().permits());
        assertEquals(8, defaults.breaker().slidingWindowSize());
        assertEquals(4, defaults.breaker().minimumCalls());
        assertEquals(50.0f, defaults.breaker().failureRateThreshold());
        assertEquals(Duration.ofSeconds(5), defaults.breaker().openWait());
        assertEquals(1, defaults.breaker().halfOpenCalls());
    }

    @Test
    void nonFiniteFailureRateIsRejected() {
        IllegalArgumentException nan = assertThrows(IllegalArgumentException.class,
            () -> DestinationResiliencePolicy.defaults().withFailureRate(Float.NaN));
        assertTrue(nan.getMessage().contains("breakerFailureRateThreshold"));
        IllegalArgumentException infinity = assertThrows(IllegalArgumentException.class,
            () -> DestinationResiliencePolicy.defaults().withFailureRate(Float.POSITIVE_INFINITY));
        assertTrue(infinity.getMessage().contains("breakerFailureRateThreshold"));
    }

    @Test
    void subMillisecondTimeoutsAndWaitsAreRejected() {
        assertThrows(IllegalArgumentException.class,
            () -> DestinationResiliencePolicy.defaults().withRequestTimeout(Duration.ofNanos(500)));
        assertThrows(IllegalArgumentException.class,
            () -> DestinationResiliencePolicy.defaults().withConnectTimeout(Duration.ofNanos(500)));
        assertThrows(IllegalArgumentException.class,
            () -> DestinationResiliencePolicy.defaults().withBreakerWait(Duration.ofNanos(500)));
    }

    @Test
    void overflowDurationsAreRejectedBeforeDispatch() {
        Duration overflow = Duration.ofSeconds(Long.MAX_VALUE / 1_000L + 1L);
        assertThrows(IllegalArgumentException.class,
            () -> DestinationResiliencePolicy.defaults().withRequestTimeout(overflow));
        assertThrows(IllegalArgumentException.class,
            () -> DestinationResiliencePolicy.defaults().withConnectTimeout(overflow));
        assertThrows(IllegalArgumentException.class,
            () -> DestinationResiliencePolicy.defaults().withBreakerWait(overflow));
    }

    @Test
    void zeroRetryBackoffRemainsAllowed() {
        DestinationResiliencePolicy zero = DestinationResiliencePolicy.defaults().withRetryBackoff(Duration.ZERO);
        assertEquals(Duration.ZERO, zero.retry().backoff());
        assertThrows(IllegalArgumentException.class,
            () -> DestinationResiliencePolicy.defaults().withRetryBackoff(Duration.ofNanos(500)));
    }
}

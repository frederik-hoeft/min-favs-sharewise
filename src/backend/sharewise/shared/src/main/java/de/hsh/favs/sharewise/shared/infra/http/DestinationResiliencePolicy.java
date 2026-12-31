package de.hsh.favs.sharewise.shared.infra.http;

import java.time.Duration;
import java.util.Objects;

/**
 * Destination-scoped timeout, retry, bulkhead, worker-pool and circuit-breaker
 * policies.
 *
 * <p>Defaults are conservative starting values for a small number of authority
 * destinations, not empirically tuned: 2s connect and 5s request for fast
 * unreachable-peer detection, one extra retry with 50ms backoff, 32 logical-call
 * permits, 32 JDK worker threads, a sliding window of 8 (minimum 4) at 50%
 * failure, 5s open wait and one half-open trial. Worker-pool size and bulkhead
 * permits are independent; factory sets choose values that make sense together.
 * {@code RetryPolicy.maxRetries} is additional attempts after the first; zero
 * selects a single-attempt adapter in the authority factory set.
 */
public record DestinationResiliencePolicy(
    TimeoutPolicy timeouts,
    RetryPolicy retry,
    BulkheadPolicy bulkhead,
    CircuitBreakerPolicy breaker,
    int workers
) {
    public DestinationResiliencePolicy {
        Objects.requireNonNull(timeouts, "timeouts");
        Objects.requireNonNull(retry, "retry");
        Objects.requireNonNull(bulkhead, "bulkhead");
        Objects.requireNonNull(breaker, "breaker");
        if (workers < 1 || workers > 256) {
            throw new IllegalArgumentException("workers must be between 1 and 256");
        }
    }

    public static DestinationResiliencePolicy defaults() {
        return new DestinationResiliencePolicy(
            TimeoutPolicy.conservative(),
            RetryPolicy.conservative(),
            BulkheadPolicy.conservative(),
            CircuitBreakerPolicy.conservative(),
            32);
    }

    public DestinationResiliencePolicy withRequestTimeout(Duration requestTimeout) {
        return new DestinationResiliencePolicy(
            new TimeoutPolicy(timeouts.connect(), requestTimeout), retry, bulkhead, breaker, workers);
    }

    public DestinationResiliencePolicy withConnectTimeout(Duration connectTimeout) {
        return new DestinationResiliencePolicy(
            new TimeoutPolicy(connectTimeout, timeouts.request()), retry, bulkhead, breaker, workers);
    }

    public DestinationResiliencePolicy withRetryBackoff(Duration retryBackoff) {
        return new DestinationResiliencePolicy(
            timeouts, new RetryPolicy(retry.maxRetries(), retryBackoff), bulkhead, breaker, workers);
    }

    public DestinationResiliencePolicy withMaxRetries(int maxRetries) {
        return new DestinationResiliencePolicy(
            timeouts, new RetryPolicy(maxRetries, retry.backoff()), bulkhead, breaker, workers);
    }

    public DestinationResiliencePolicy withBulkheadPermits(int bulkheadPermits) {
        return new DestinationResiliencePolicy(
            timeouts, retry, new BulkheadPolicy(bulkheadPermits), breaker, workers);
    }

    public DestinationResiliencePolicy withWorkers(int workers) {
        return new DestinationResiliencePolicy(timeouts, retry, bulkhead, breaker, workers);
    }

    public DestinationResiliencePolicy withBreakerWait(Duration breakerWait) {
        return new DestinationResiliencePolicy(timeouts, retry, bulkhead,
            new CircuitBreakerPolicy(breaker.slidingWindowSize(), breaker.minimumCalls(),
                breaker.failureRateThreshold(), breakerWait, breaker.halfOpenCalls()),
            workers);
    }

    public DestinationResiliencePolicy withFailureRate(float failureRateThreshold) {
        return new DestinationResiliencePolicy(timeouts, retry, bulkhead,
            new CircuitBreakerPolicy(breaker.slidingWindowSize(), breaker.minimumCalls(),
                failureRateThreshold, breaker.openWait(), breaker.halfOpenCalls()),
            workers);
    }

    public DestinationResiliencePolicy withBreaker(
            int slidingWindowSize, int minimumCalls, float failureRateThreshold) {
        return new DestinationResiliencePolicy(timeouts, retry, bulkhead,
            new CircuitBreakerPolicy(slidingWindowSize, minimumCalls, failureRateThreshold,
                breaker.openWait(), breaker.halfOpenCalls()),
            workers);
    }

    public record TimeoutPolicy(Duration connect, Duration request) {
        public TimeoutPolicy {
            Objects.requireNonNull(connect, "connectTimeout");
            Objects.requireNonNull(request, "requestTimeout");
            requireMillis(connect, "connectTimeout", 1, 30_000);
            requireMillis(request, "requestTimeout", 1, 60_000);
        }

        static TimeoutPolicy conservative() {
            return new TimeoutPolicy(Duration.ofSeconds(2), Duration.ofSeconds(5));
        }
    }

    public record RetryPolicy(int maxRetries, Duration backoff) {
        public RetryPolicy {
            Objects.requireNonNull(backoff, "retryBackoff");
            if (maxRetries < 0 || maxRetries > 8) {
                throw new IllegalArgumentException("maxRetries must be between 0 and 8");
            }
            if (backoff.isNegative()) {
                throw new IllegalArgumentException("retryBackoff must not be negative");
            }
            if (!backoff.isZero()) {
                requireMillis(backoff, "retryBackoff", 1, 5_000);
            }
        }

        static RetryPolicy conservative() {
            return new RetryPolicy(1, Duration.ofMillis(50));
        }
    }

    public record BulkheadPolicy(int permits) {
        public BulkheadPolicy {
            if (permits < 1 || permits > 256) {
                throw new IllegalArgumentException("bulkheadPermits must be between 1 and 256");
            }
        }

        static BulkheadPolicy conservative() {
            return new BulkheadPolicy(32);
        }
    }

    public record CircuitBreakerPolicy(
        int slidingWindowSize,
        int minimumCalls,
        float failureRateThreshold,
        Duration openWait,
        int halfOpenCalls
    ) {
        public CircuitBreakerPolicy {
            Objects.requireNonNull(openWait, "breakerWait");
            if (slidingWindowSize < 1 || slidingWindowSize > 100) {
                throw new IllegalArgumentException("breakerSlidingWindowSize is out of range");
            }
            if (minimumCalls < 1 || minimumCalls > slidingWindowSize) {
                throw new IllegalArgumentException("breakerMinimumCalls must be within the sliding window");
            }
            if (!Float.isFinite(failureRateThreshold)
                    || failureRateThreshold <= 0 || failureRateThreshold > 100) {
                throw new IllegalArgumentException("breakerFailureRateThreshold must be in (0, 100]");
            }
            requireMillis(openWait, "breakerWait", 1, 60_000);
            if (halfOpenCalls < 1 || halfOpenCalls > 8) {
                throw new IllegalArgumentException("breakerHalfOpenCalls must be between 1 and 8");
            }
        }

        static CircuitBreakerPolicy conservative() {
            return new CircuitBreakerPolicy(8, 4, 50.0f, Duration.ofSeconds(5), 1);
        }
    }

    private static void requireMillis(Duration duration, String field, long minimumMillis, long maximumMillis) {
        long millis;
        try {
            millis = duration.toMillis();
        } catch (ArithmeticException overflow) {
            throw new IllegalArgumentException(field + " exceeds representable milliseconds");
        }
        if (millis < minimumMillis || millis > maximumMillis) {
            throw new IllegalArgumentException(field + " must be between " + minimumMillis
                + " and " + maximumMillis + " milliseconds");
        }
    }
}

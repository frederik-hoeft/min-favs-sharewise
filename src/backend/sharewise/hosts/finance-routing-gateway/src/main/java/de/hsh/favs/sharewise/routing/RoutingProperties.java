package de.hsh.favs.sharewise.routing;

import de.hsh.favs.sharewise.routing.PartitionMap.PartitionRule;
import de.hsh.favs.sharewise.routing.PartitionMap.ShardConfig;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Immutable routing configuration bound from {@code sharewise.routing.*}.
 * Covers the three distinct listener ports (public, internal, management), the plaintext upstream flag,
 * optional TLS SSL bundle names, allowlisted shards, partition rules and per-shard resilience defaults.
 * Validation is enforced fail-closed at startup.
 */
@ConfigurationProperties("sharewise.routing")
public record RoutingProperties(
        int publicPort,
        int internalPort,
        int managementPort,
        boolean allowPlaintextUpstreams,
        Map<String, ShardConfig> shards,
        List<PartitionRule> partitions,
        ResilienceConfig resilience,
        TlsConfig tls) {

    public RoutingProperties {
        validatePort("publicPort", publicPort);
        validatePort("internalPort", internalPort);
        validatePort("managementPort", managementPort);
        if (publicPort == internalPort || publicPort == managementPort || internalPort == managementPort) {
            throw new IllegalArgumentException(
                    "publicPort, internalPort and managementPort must be pairwise distinct: "
                            + "publicPort=" + publicPort
                            + ", internalPort=" + internalPort
                            + ", managementPort=" + managementPort);
        }
        shards = shards == null ? Map.of() : Map.copyOf(shards);
        partitions = partitions == null ? List.of() : List.copyOf(partitions);
        resilience = resilience == null ? ResilienceConfig.defaults() : resilience;
        tls = tls == null ? TlsConfig.empty() : tls;
    }

    private static void validatePort(String name, int port) {
        if (port <= 0 || port > 65535) {
            throw new IllegalArgumentException(name + " must be between 1 and 65535: " + port);
        }
    }

    /**
     * Per-shard timeout, semaphore bulkhead ({@code maxWaitDuration=0}) and circuit breaker settings (OQ-5).
     */
    public record ResilienceConfig(
            Duration connectTimeout,
            Duration readTimeout,
            Integer bulkheadMaxConcurrentCalls,
            Float circuitBreakerFailureRateThreshold,
            Integer circuitBreakerMinimumNumberOfCalls,
            Integer circuitBreakerSlidingWindowSize,
            Duration circuitBreakerWaitDurationInOpenState,
            Integer circuitBreakerPermittedNumberOfCallsInHalfOpenState) {

        private static final Duration DEFAULT_CONNECT_TIMEOUT = Duration.ofSeconds(2);
        private static final Duration DEFAULT_READ_TIMEOUT = Duration.ofSeconds(10);
        private static final int DEFAULT_BULKHEAD_MAX_CONCURRENT_CALLS = 50;
        private static final float DEFAULT_FAILURE_RATE_THRESHOLD = 50.0f;
        private static final int DEFAULT_MINIMUM_CALLS = 10;
        private static final int DEFAULT_SLIDING_WINDOW_SIZE = 20;
        private static final Duration DEFAULT_WAIT_OPEN = Duration.ofSeconds(10);
        private static final int DEFAULT_HALF_OPEN_CALLS = 3;

        public ResilienceConfig {
            connectTimeout = connectTimeout == null ? DEFAULT_CONNECT_TIMEOUT : connectTimeout;
            readTimeout = readTimeout == null ? DEFAULT_READ_TIMEOUT : readTimeout;
            bulkheadMaxConcurrentCalls = bulkheadMaxConcurrentCalls == null
                    ? DEFAULT_BULKHEAD_MAX_CONCURRENT_CALLS
                    : bulkheadMaxConcurrentCalls;
            circuitBreakerFailureRateThreshold = circuitBreakerFailureRateThreshold == null
                    ? DEFAULT_FAILURE_RATE_THRESHOLD
                    : circuitBreakerFailureRateThreshold;
            circuitBreakerMinimumNumberOfCalls = circuitBreakerMinimumNumberOfCalls == null
                    ? DEFAULT_MINIMUM_CALLS
                    : circuitBreakerMinimumNumberOfCalls;
            circuitBreakerSlidingWindowSize = circuitBreakerSlidingWindowSize == null
                    ? DEFAULT_SLIDING_WINDOW_SIZE
                    : circuitBreakerSlidingWindowSize;
            circuitBreakerWaitDurationInOpenState = circuitBreakerWaitDurationInOpenState == null
                    ? DEFAULT_WAIT_OPEN
                    : circuitBreakerWaitDurationInOpenState;
            circuitBreakerPermittedNumberOfCallsInHalfOpenState = circuitBreakerPermittedNumberOfCallsInHalfOpenState == null
                    ? DEFAULT_HALF_OPEN_CALLS
                    : circuitBreakerPermittedNumberOfCallsInHalfOpenState;

            requirePositiveDuration("connectTimeout", connectTimeout);
            requirePositiveDuration("readTimeout", readTimeout);
            requirePositiveInt("bulkheadMaxConcurrentCalls", bulkheadMaxConcurrentCalls);
            if (!(circuitBreakerFailureRateThreshold > 0.0f && circuitBreakerFailureRateThreshold <= 100.0f)) {
                throw new IllegalArgumentException(
                        "circuitBreakerFailureRateThreshold must be in (0, 100]: " + circuitBreakerFailureRateThreshold);
            }
            requirePositiveInt("circuitBreakerMinimumNumberOfCalls", circuitBreakerMinimumNumberOfCalls);
            requirePositiveInt("circuitBreakerSlidingWindowSize", circuitBreakerSlidingWindowSize);
            if (circuitBreakerSlidingWindowSize < circuitBreakerMinimumNumberOfCalls) {
                throw new IllegalArgumentException(
                        "circuitBreakerSlidingWindowSize (" + circuitBreakerSlidingWindowSize
                                + ") must be >= circuitBreakerMinimumNumberOfCalls ("
                                + circuitBreakerMinimumNumberOfCalls + ")");
            }
            requirePositiveDuration("circuitBreakerWaitDurationInOpenState", circuitBreakerWaitDurationInOpenState);
            requirePositiveInt(
                    "circuitBreakerPermittedNumberOfCallsInHalfOpenState",
                    circuitBreakerPermittedNumberOfCallsInHalfOpenState);
        }

        public static ResilienceConfig defaults() {
            return new ResilienceConfig(null, null, null, null, null, null, null, null);
        }

        private static void requirePositiveDuration(String name, Duration value) {
            if (value.isZero() || value.isNegative()) {
                throw new IllegalArgumentException(name + " must be positive: " + value);
            }
        }

        private static void requirePositiveInt(String name, int value) {
            if (value <= 0) {
                throw new IllegalArgumentException(name + " must be positive: " + value);
            }
        }
    }

    /**
     * Spring Boot SSL bundle names for outbound shard HTTPS and the internal application connector (D7).
     * When {@code allowPlaintextUpstreams} is {@code false}, {@code outboundSslBundle} is required and must
     * resolve to a bundle containing trust anchors.
     */
    public record TlsConfig(String outboundSslBundle, String internalSslBundle) {

        public TlsConfig {
            outboundSslBundle = normalizeBlank(outboundSslBundle);
            internalSslBundle = normalizeBlank(internalSslBundle);
        }

        public static TlsConfig empty() {
            return new TlsConfig(null, null);
        }

        private static String normalizeBlank(String value) {
            return value == null || value.isBlank() ? null : value.trim();
        }
    }
}

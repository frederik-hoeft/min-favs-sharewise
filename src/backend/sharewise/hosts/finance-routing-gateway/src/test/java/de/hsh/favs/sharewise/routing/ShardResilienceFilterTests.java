package de.hsh.favs.sharewise.routing;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.github.resilience4j.bulkhead.Bulkhead;
import io.github.resilience4j.bulkhead.BulkheadConfig;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerConfig;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.net.ConnectException;
import java.net.http.HttpTimeoutException;
import java.time.Duration;
import java.util.List;
import javax.net.ssl.SSLHandshakeException;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.servlet.function.ServerRequest;
import org.springframework.web.servlet.function.ServerResponse;

/** Unit tests covering D6 error mapping and breaker-permit release in {@link ShardResilienceFilter}. */
class ShardResilienceFilterTests {

    @Test
    void mapsConnectAndTlsFailuresTo502AndRecordsBreakerFailure() throws Exception {
        CircuitBreaker breaker = newBreaker(2);
        Bulkhead bulkhead = newBulkhead(2);
        ShardResilienceFilter filter = new ShardResilienceFilter("shard-a", breaker, bulkhead, new SimpleMeterRegistry());

        ServerResponse connectResponse = filter.filter(sampleRequest(), request -> {
            throw new ResourceAccessException("refused", new ConnectException("Connection refused"));
        });
        assertEquals(502, connectResponse.statusCode().value());
        assertEquals(1, breaker.getMetrics().getNumberOfFailedCalls());

        ServerResponse tlsResponse = filter.filter(sampleRequest(), request -> {
            throw new ResourceAccessException("tls", new SSLHandshakeException("untrusted cert"));
        });
        assertEquals(502, tlsResponse.statusCode().value());
        assertEquals(2, breaker.getMetrics().getNumberOfFailedCalls());
        assertEquals(CircuitBreaker.State.OPEN, breaker.getState());
    }

    @Test
    void mapsTimeoutsTo504AndRecordsBreakerFailure() throws Exception {
        CircuitBreaker breaker = newBreaker(2);
        Bulkhead bulkhead = newBulkhead(2);
        ShardResilienceFilter filter = new ShardResilienceFilter("shard-a", breaker, bulkhead, new SimpleMeterRegistry());

        ServerResponse response = filter.filter(sampleRequest(), request -> {
            throw new ResourceAccessException("timeout", new HttpTimeoutException("request timed out"));
        });
        assertEquals(504, response.statusCode().value());
        assertEquals(1, breaker.getMetrics().getNumberOfFailedCalls());
    }

    @Test
    void releasesBreakerPermitWhenBulkheadIsFull() throws Exception {
        CircuitBreaker breaker = newBreaker(2);
        Bulkhead bulkhead = newBulkhead(1);
        assertTrue(bulkhead.tryAcquirePermission());
        ShardResilienceFilter filter = new ShardResilienceFilter("shard-a", breaker, bulkhead, new SimpleMeterRegistry());

        ServerResponse response = filter.filter(sampleRequest(), request -> ServerResponse.ok().build());
        assertEquals(503, response.statusCode().value());
        assertEquals(0, breaker.getMetrics().getNumberOfFailedCalls());
        assertEquals(0, breaker.getMetrics().getNumberOfSuccessfulCalls());
        assertEquals(CircuitBreaker.State.CLOSED, breaker.getState());
        bulkhead.releasePermission();
    }

    private static CircuitBreaker newBreaker(int minCalls) {
        CircuitBreakerConfig config = CircuitBreakerConfig.custom()
                .failureRateThreshold(50.0f)
                .minimumNumberOfCalls(minCalls)
                .slidingWindowType(CircuitBreakerConfig.SlidingWindowType.COUNT_BASED)
                .slidingWindowSize(minCalls)
                .waitDurationInOpenState(Duration.ofSeconds(10))
                .recordResult(result -> result instanceof Integer status
                        && ShardResilienceFilter.isUpstreamFailureStatus(status))
                .build();
        return CircuitBreaker.of("test", config);
    }

    private static Bulkhead newBulkhead(int maxConcurrent) {
        return Bulkhead.of("test", BulkheadConfig.custom()
                .maxConcurrentCalls(maxConcurrent)
                .maxWaitDuration(Duration.ZERO)
                .build());
    }

    private static ServerRequest sampleRequest() {
        MockHttpServletRequest servletRequest = new MockHttpServletRequest(
                HttpMethod.POST.name(), "/api/finance/v1/groups/01900000-0000-7000-8000-000000000002/expenses");
        return ServerRequest.create(servletRequest, List.of());
    }
}

package de.hsh.favs.sharewise.routing;

import io.github.resilience4j.bulkhead.Bulkhead;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import java.io.IOException;
import java.net.SocketTimeoutException;
import java.net.http.HttpTimeoutException;
import java.util.Objects;
import java.util.concurrent.TimeUnit;
import javax.net.ssl.SSLException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.servlet.function.HandlerFilterFunction;
import org.springframework.web.servlet.function.HandlerFunction;
import org.springframework.web.servlet.function.ServerRequest;
import org.springframework.web.servlet.function.ServerResponse;

/**
 * Per-shard resilience filter implementing P9.6a D5 and D6.
 * Checks the shard circuit breaker first and semaphore bulkhead ({@code maxWaitDuration=0}) second,
 * with no cross-shard fallback and no retry. Logs bounded diagnostic metadata only (no URIs, headers or bodies).
 */
public final class ShardResilienceFilter implements HandlerFilterFunction<ServerResponse, ServerResponse> {

    private static final Logger LOG = LoggerFactory.getLogger(ShardResilienceFilter.class);
    private static final String REQUEST_COUNTER_NAME = "sharewise.gateway.requests";
    private static final String REQUEST_DURATION_NAME = "sharewise.gateway.request.duration";

    private final String shardId;
    private final CircuitBreaker circuitBreaker;
    private final Bulkhead bulkhead;
    private final MeterRegistry meterRegistry;

    public ShardResilienceFilter(
            String shardId,
            CircuitBreaker circuitBreaker,
            Bulkhead bulkhead,
            MeterRegistry meterRegistry) {
        this.shardId = Objects.requireNonNull(shardId, "shardId");
        this.circuitBreaker = Objects.requireNonNull(circuitBreaker, "circuitBreaker");
        this.bulkhead = Objects.requireNonNull(bulkhead, "bulkhead");
        this.meterRegistry = Objects.requireNonNull(meterRegistry, "meterRegistry");
    }

    @Override
    public ServerResponse filter(ServerRequest request, HandlerFunction<ServerResponse> next) throws Exception {
        long startNanos = System.nanoTime();
        String routeClass = routeClassLabel(request);
        String method = request.method().name();

        if (!circuitBreaker.tryAcquirePermission()) {
            logOutcome(routeClass, method, 503, "circuit_open", startNanos);
            return GatewayProblem.shardUnavailable().toServerResponse();
        }
        if (!bulkhead.tryAcquirePermission()) {
            // Release the breaker permit so bulkhead rejection is never recorded as an upstream failure.
            circuitBreaker.releasePermission();
            logOutcome(routeClass, method, 503, "bulkhead_full", startNanos);
            return GatewayProblem.shardOverloaded().toServerResponse();
        }

        boolean completed = false;
        try {
            ServerResponse response = next.handle(request);
            int status = response.statusCode().value();
            long elapsedNanos = System.nanoTime() - startNanos;
            circuitBreaker.onResult(elapsedNanos, TimeUnit.NANOSECONDS, status);
            completed = true;
            logOutcome(routeClass, method, status, isUpstreamFailureStatus(status) ? "upstream_failure" : "upstream_ok", startNanos);
            return response;
        } catch (Exception ex) {
            long elapsedNanos = System.nanoTime() - startNanos;
            if (isTimeoutFailure(ex)) {
                circuitBreaker.onError(elapsedNanos, TimeUnit.NANOSECONDS, ex);
                completed = true;
                logOutcome(routeClass, method, 504, "timeout", startNanos);
                return GatewayProblem.shardTimeout().toServerResponse();
            }
            if (isTransportFailure(ex)) {
                circuitBreaker.onError(elapsedNanos, TimeUnit.NANOSECONDS, ex);
                completed = true;
                logOutcome(routeClass, method, 502, "bad_gateway", startNanos);
                return GatewayProblem.shardBadGateway().toServerResponse();
            }
            throw ex;
        } finally {
            if (!completed) {
                circuitBreaker.releasePermission();
            }
            bulkhead.releasePermission();
        }
    }

    static boolean isUpstreamFailureStatus(int status) {
        return status == 502 || status == 503 || status == 504;
    }

    private static boolean isTimeoutFailure(Throwable error) {
        Throwable current = error;
        while (current != null) {
            if (current instanceof HttpTimeoutException || current instanceof SocketTimeoutException) {
                return true;
            }
            current = current.getCause();
        }
        return false;
    }

    private static boolean isTransportFailure(Throwable error) {
        Throwable current = error;
        while (current != null) {
            if (current instanceof ResourceAccessException
                    || current instanceof IOException
                    || current instanceof SSLException) {
                return true;
            }
            current = current.getCause();
        }
        return false;
    }

    private static String routeClassLabel(ServerRequest request) {
        Object attribute = request.servletRequest().getAttribute(RouteClassificationFilter.CLASSIFICATION_ATTRIBUTE);
        if (attribute instanceof RouteClassification.Accepted accepted) {
            return accepted.routeClass().name();
        }
        return "UNKNOWN";
    }

    private void logOutcome(String routeClass, String method, int status, String outcome, long startNanos) {
        long elapsedNanos = System.nanoTime() - startNanos;
        String statusClass = statusClassLabel(status);
        Counter.builder(REQUEST_COUNTER_NAME)
                .tag("shard", shardId)
                .tag("route_class", routeClass)
                .tag("method", method)
                .tag("status_class", statusClass)
                .tag("outcome", outcome)
                .register(meterRegistry)
                .increment();
        Timer.builder(REQUEST_DURATION_NAME)
                .tag("shard", shardId)
                .tag("route_class", routeClass)
                .tag("method", method)
                .tag("status_class", statusClass)
                .tag("outcome", outcome)
                .register(meterRegistry)
                .record(elapsedNanos, TimeUnit.NANOSECONDS);

        long latencyMs = TimeUnit.NANOSECONDS.toMillis(elapsedNanos);
        if (status >= 502) {
            LOG.warn("route_class={} shard={} method={} status={} outcome={} latency_ms={}",
                    routeClass, shardId, method, status, outcome, latencyMs);
        } else {
            LOG.debug("route_class={} shard={} method={} status={} outcome={} latency_ms={}",
                    routeClass, shardId, method, status, outcome, latencyMs);
        }
    }

    private static String statusClassLabel(int status) {
        int hundreds = status / 100;
        if (hundreds >= 1 && hundreds <= 5) {
            return hundreds + "xx";
        }
        return "other";
    }
}

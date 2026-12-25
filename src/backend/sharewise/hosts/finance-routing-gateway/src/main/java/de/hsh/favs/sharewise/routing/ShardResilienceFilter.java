package de.hsh.favs.sharewise.routing;

import io.github.resilience4j.bulkhead.Bulkhead;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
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

    private final String shardId;
    private final CircuitBreaker circuitBreaker;
    private final Bulkhead bulkhead;

    public ShardResilienceFilter(String shardId, CircuitBreaker circuitBreaker, Bulkhead bulkhead) {
        this.shardId = Objects.requireNonNull(shardId, "shardId");
        this.circuitBreaker = Objects.requireNonNull(circuitBreaker, "circuitBreaker");
        this.bulkhead = Objects.requireNonNull(bulkhead, "bulkhead");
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
        long latencyMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNanos);
        if (status >= 502) {
            LOG.warn("route_class={} shard={} method={} status={} outcome={} latency_ms={}",
                    routeClass, shardId, method, status, outcome, latencyMs);
        } else {
            LOG.debug("route_class={} shard={} method={} status={} outcome={} latency_ms={}",
                    routeClass, shardId, method, status, outcome, latencyMs);
        }
    }
}

package de.hsh.favs.sharewise.shared.infra.http.internal;

import de.hsh.favs.sharewise.shared.infra.http.DestinationCallSafety;
import de.hsh.favs.sharewise.shared.infra.http.DestinationEndpoint;
import de.hsh.favs.sharewise.shared.infra.http.DestinationHttpFailure;
import de.hsh.favs.sharewise.shared.infra.http.DestinationId;
import de.hsh.favs.sharewise.shared.infra.http.DestinationResilience;
import de.hsh.favs.sharewise.shared.infra.web.ApiProblems;
import de.hsh.favs.sharewise.shared.infra.web.internal.StrictJson;
import de.hsh.favs.sharewise.shared.result.Result;
import io.github.resilience4j.circuitbreaker.CallNotPermittedException;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerConfig;
import java.net.http.HttpClient;
import java.time.Duration;
import java.util.Optional;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Semaphore;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import javax.net.ssl.SSLContext;
import org.springframework.http.MediaType;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Per-destination JDK client, bulkhead, breaker and dispatch pipeline.
 *
 * <p>One logical-call permit is held across retries. Breaker permission is
 * acquired per attempt and recorded according to the classified outcome.
 */
final class DestinationRuntime {
    private static final JsonMapper JSON = StrictJson.mapper();

    private final DestinationEndpoint endpoint;
    private final HttpClient http;
    private final ExecutorService workers;
    private final CircuitBreaker breaker;
    private final Semaphore bulkhead;
    private final ServiceAudienceSigner signer;

    DestinationRuntime(DestinationEndpoint endpoint, SSLContext trust, ServiceAudienceSigner signer) {
        this.endpoint = endpoint;
        this.signer = signer;
        DestinationResilience resilience = endpoint.resilience();
        AtomicInteger workerIndex = new AtomicInteger();
        ThreadFactory threads = runnable -> {
            Thread thread = new Thread(runnable, "inter-service-" + endpoint.id().name() + "-" + workerIndex.incrementAndGet());
            thread.setDaemon(true);
            return thread;
        };
        int permits = resilience.bulkheadPermits();
        this.workers = new ThreadPoolExecutor(
            permits,
            permits,
            0L,
            TimeUnit.MILLISECONDS,
            new ArrayBlockingQueue<>(permits),
            threads,
            new ThreadPoolExecutor.AbortPolicy());
        this.http = HttpClient.newBuilder()
            .connectTimeout(resilience.connectTimeout())
            .followRedirects(HttpClient.Redirect.NEVER)
            .proxy(HttpClient.Builder.NO_PROXY)
            .executor(workers)
            .sslContext(trust)
            .version(HttpClient.Version.HTTP_1_1)
            .build();
        CircuitBreakerConfig breakerConfig = CircuitBreakerConfig.custom()
            .failureRateThreshold(resilience.breakerFailureRateThreshold())
            .slidingWindowSize(resilience.breakerSlidingWindowSize())
            .minimumNumberOfCalls(resilience.breakerMinimumCalls())
            .waitDurationInOpenState(resilience.breakerWait())
            .permittedNumberOfCallsInHalfOpenState(resilience.breakerHalfOpenCalls())
            .build();
        this.breaker = CircuitBreaker.of(endpoint.id().name(), breakerConfig);
        this.bulkhead = new Semaphore(resilience.bulkheadPermits(), true);
    }

    DestinationEndpoint endpoint() {
        return endpoint;
    }

    <T> Result<T, DestinationHttpFailure> dispatch(PreparedCall<T> call) {
        if (!bulkhead.tryAcquire()) {
            return Result.err(DestinationHttpFailure.unavailable(endpoint.id(), "bulkhead"));
        }
        try {
            return retry(call);
        } finally {
            bulkhead.release();
        }
    }

    void close() {
        http.close();
        workers.shutdownNow();
    }

    private <T> Result<T, DestinationHttpFailure> retry(PreparedCall<T> call) {
        DestinationResilience resilience = endpoint.resilience();
        int maxAttempts = 1 + (call.call().safety() == DestinationCallSafety.REPLAY_SAFE ? resilience.maxRetries() : 0);
        AttemptOutcome<T> outcome = attempt(call);
        int completed = 1;
        while (completed < maxAttempts
                && outcome.retry() == AttemptOutcome.RetryClass.RETRYABLE
                && !outcome.halfOpenProbe()) {
            Duration backoff = resilience.retryBackoff();
            if (!backoff.isZero() && !sleep(backoff, call)) {
                return interrupted(endpoint.id());
            }
            outcome = attempt(call);
            completed++;
        }
        return outcome.result();
    }

    private boolean sleep(Duration backoff, PreparedCall<?> call) {
        try {
            call.clock().instant();
            Thread.sleep(backoff.toMillis());
            return true;
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            return false;
        }
    }

    private <T> AttemptOutcome<T> attempt(PreparedCall<T> call) {
        long started = System.nanoTime();
        try {
            breaker.acquirePermission();
        } catch (CallNotPermittedException open) {
            return new AttemptOutcome<>(
                Result.err(DestinationHttpFailure.unavailable(endpoint.id(), "circuit_open")),
                AttemptOutcome.BreakerClass.NEUTRAL,
                AttemptOutcome.RetryClass.NOT_RETRYABLE,
                false);
        }
        boolean halfOpenProbe = breaker.getState() == CircuitBreaker.State.HALF_OPEN;
        try {
            String serviceToken;
            try {
                serviceToken = signer.sign(endpoint.audience());
            } catch (RuntimeException signing) {
                record(AttemptOutcome.BreakerClass.NEUTRAL, started, signing);
                return new AttemptOutcome<>(
                    Result.err(DestinationHttpFailure.unavailable(endpoint.id(), "signing")),
                    AttemptOutcome.BreakerClass.NEUTRAL,
                    AttemptOutcome.RetryClass.NOT_RETRYABLE,
                    halfOpenProbe);
            }
            JdkHttpExchange.WireResponse wire = JdkHttpExchange.send(
                http, call, serviceToken, endpoint.resilience().requestTimeout());
            try {
                AttemptOutcome<T> classified = classify(call, wire, halfOpenProbe);
                record(classified.breaker(), started, null);
                return classified;
            } catch (RuntimeException invalid) {
                record(AttemptOutcome.BreakerClass.FAILURE, started, invalid);
                return new AttemptOutcome<>(
                    Result.err(DestinationHttpFailure.unavailable(endpoint.id(), "http_error", wire.status())),
                    AttemptOutcome.BreakerClass.FAILURE,
                    AttemptOutcome.RetryClass.NOT_RETRYABLE,
                    halfOpenProbe);
            }
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            record(AttemptOutcome.BreakerClass.NEUTRAL, started, interrupted);
            return new AttemptOutcome<>(interrupted(endpoint.id()), AttemptOutcome.BreakerClass.NEUTRAL,
                AttemptOutcome.RetryClass.NOT_RETRYABLE, halfOpenProbe);
        } catch (Exception failure) {
            String kind = JdkHttpExchange.transportKind(failure);
            AttemptOutcome.BreakerClass breakerClass = "timeout".equals(kind) || "tls".equals(kind)
                || "transport".equals(kind)
                ? AttemptOutcome.BreakerClass.FAILURE
                : AttemptOutcome.BreakerClass.NEUTRAL;
            AttemptOutcome.RetryClass retry = ("timeout".equals(kind) || "transport".equals(kind))
                ? AttemptOutcome.RetryClass.RETRYABLE
                : AttemptOutcome.RetryClass.NOT_RETRYABLE;
            record(breakerClass, started, failure);
            return new AttemptOutcome<>(
                Result.err(DestinationHttpFailure.unavailable(endpoint.id(), kind)),
                breakerClass,
                retry,
                halfOpenProbe);
        }
    }

    private void record(AttemptOutcome.BreakerClass classification, long startedNanos, Throwable failure) {
        long duration = System.nanoTime() - startedNanos;
        switch (classification) {
            case SUCCESS -> breaker.onSuccess(duration, TimeUnit.NANOSECONDS);
            case FAILURE -> breaker.onError(duration, TimeUnit.NANOSECONDS,
                failure == null ? new IllegalStateException("dependency_failure") : failure);
            case NEUTRAL -> breaker.releasePermission();
        }
    }

    private <T> AttemptOutcome<T> classify(
            PreparedCall<T> call, JdkHttpExchange.WireResponse wire, boolean halfOpenProbe) {
        DestinationId destination = endpoint.id();
        int status = wire.status();
        Optional<String> problemCode = problemCode(wire);
        if (wire.overflow()) {
            return protocol(destination, status, problemCode, halfOpenProbe);
        }
        if (status >= 200 && status < 300) {
            Result<T, String> parsed = call.contract().readSuccess(wire.body() == null ? new byte[0] : wire.body());
            return switch (parsed) {
                case Result.Ok<T, String>(T value) -> new AttemptOutcome<>(
                    Result.ok(value), AttemptOutcome.BreakerClass.SUCCESS,
                    AttemptOutcome.RetryClass.NOT_RETRYABLE, halfOpenProbe);
                case Result.Err<T, String>(String reason) -> new AttemptOutcome<>(
                    Result.err(DestinationHttpFailure.unavailable(destination, reason, status)),
                    AttemptOutcome.BreakerClass.FAILURE,
                    AttemptOutcome.RetryClass.NOT_RETRYABLE, halfOpenProbe);
            };
        }
        if (status >= 300 && status < 400) {
            return new AttemptOutcome<>(
                Result.err(statusFailure(destination, "redirect", status, problemCode)),
                AttemptOutcome.BreakerClass.FAILURE,
                AttemptOutcome.RetryClass.NOT_RETRYABLE, halfOpenProbe);
        }
        Optional<DestinationHttpFailure.Denied> denied = call.contract().denial(destination, status, problemCode);
        if (denied.isPresent()) {
            return new AttemptOutcome<>(
                Result.err(denied.get()), AttemptOutcome.BreakerClass.SUCCESS,
                AttemptOutcome.RetryClass.NOT_RETRYABLE, halfOpenProbe);
        }
        if (malformedProblem(wire)) {
            return protocol(destination, status, Optional.empty(), halfOpenProbe);
        }
        if (status == 502 || status == 503 || status == 504) {
            return new AttemptOutcome<>(
                Result.err(statusFailure(destination, "http_error", status, problemCode)),
                AttemptOutcome.BreakerClass.FAILURE,
                AttemptOutcome.RetryClass.RETRYABLE, halfOpenProbe);
        }
        if (status == 401) {
            return new AttemptOutcome<>(
                Result.err(statusFailure(destination, "unauthorized", status, problemCode)),
                AttemptOutcome.BreakerClass.NEUTRAL,
                AttemptOutcome.RetryClass.NOT_RETRYABLE, halfOpenProbe);
        }
        if (status >= 400 && status < 500) {
            return new AttemptOutcome<>(
                Result.err(statusFailure(destination, "http_error", status, problemCode)),
                AttemptOutcome.BreakerClass.NEUTRAL,
                AttemptOutcome.RetryClass.NOT_RETRYABLE, halfOpenProbe);
        }
        return new AttemptOutcome<>(
            Result.err(statusFailure(destination, "http_error", status, problemCode)),
            AttemptOutcome.BreakerClass.FAILURE,
            AttemptOutcome.RetryClass.NOT_RETRYABLE, halfOpenProbe);
    }

    private static <T> AttemptOutcome<T> protocol(
            DestinationId destination, int status, Optional<String> problemCode, boolean halfOpenProbe) {
        DestinationHttpFailure.Unavailable failure = problemCode.isPresent()
            ? DestinationHttpFailure.unavailable(destination, "http_error", status, problemCode.get())
            : DestinationHttpFailure.unavailable(destination, "http_error", status);
        return new AttemptOutcome<>(Result.err(failure), AttemptOutcome.BreakerClass.FAILURE,
            AttemptOutcome.RetryClass.NOT_RETRYABLE, halfOpenProbe);
    }

    private static DestinationHttpFailure.Unavailable statusFailure(
            DestinationId destination, String reason, int status, Optional<String> problemCode) {
        if (problemCode.isPresent()) {
            return DestinationHttpFailure.unavailable(destination, reason, status, problemCode.get());
        }
        return DestinationHttpFailure.unavailable(destination, reason, status);
    }

    private static boolean malformedProblem(JdkHttpExchange.WireResponse wire) {
        Optional<String> contentType = wire.contentType();
        if (contentType.isEmpty() || !contentType.get().toLowerCase().contains(MediaType.APPLICATION_PROBLEM_JSON_VALUE)) {
            return false;
        }
        byte[] body = wire.body();
        if (body == null || body.length == 0) {
            return false;
        }
        try {
            JsonNode root = JSON.readTree(body);
            return root == null || !root.isObject();
        } catch (RuntimeException invalid) {
            return true;
        }
    }

    private static Optional<String> problemCode(JdkHttpExchange.WireResponse wire) {
        byte[] body = wire.body();
        if (body == null || body.length == 0) {
            return Optional.empty();
        }
        try {
            JsonNode root = JSON.readTree(body);
            if (root == null || !root.isObject()) {
                return Optional.empty();
            }
            JsonNode code = root.get(ApiProblems.CODE_PROPERTY);
            if (code == null || !code.isString()) {
                return Optional.empty();
            }
            String value = code.asString();
            if (value == null || value.isBlank()) {
                return Optional.empty();
            }
            return Optional.of(value);
        } catch (RuntimeException invalid) {
            return Optional.empty();
        }
    }

    private static <T> Result<T, DestinationHttpFailure> interrupted(DestinationId destination) {
        return Result.err(DestinationHttpFailure.unavailable(destination, "interrupted"));
    }
}

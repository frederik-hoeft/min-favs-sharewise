package de.hsh.favs.sharewise.shared.infra.http.internal;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import de.hsh.favs.sharewise.shared.infra.http.DestinationCall;
import de.hsh.favs.sharewise.shared.infra.http.DestinationEndpoint;
import de.hsh.favs.sharewise.shared.infra.http.DestinationHttpFailure;
import de.hsh.favs.sharewise.shared.infra.http.DestinationId;
import de.hsh.favs.sharewise.shared.infra.http.DestinationResilience;
import de.hsh.favs.sharewise.shared.infra.http.ResponseContract;
import de.hsh.favs.sharewise.shared.result.Result;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerConfig;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

class DispatchHandlerTests {
    private static final DestinationId GROUPS = new DestinationId("groups");
    private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-11-20T12:00:00Z"), ZoneOffset.UTC);
    private static final DestinationEndpoint ENDPOINT = new DestinationEndpoint(
        GROUPS, URI.create("https://groups.test"), "urn:sharewise:api:groups", false,
        DestinationResilience.defaults().withBulkheadPermits(1).withRetryBackoff(Duration.ofSeconds(5)));
    private static final ResponseContract<String> BODY = new ResponseContract<>() {
        @Override
        public Result<String, String> readSuccess(byte[] body) {
            return Result.ok(new String(body, StandardCharsets.UTF_8));
        }

        @Override
        public Optional<DestinationHttpFailure.Denied> denial(
                DestinationId destination, int status, Optional<String> problemCode) {
            if (status == 404 && problemCode.filter("group_not_found"::equals).isPresent()) {
                return Optional.of(DestinationHttpFailure.denied(destination, status, "group_not_found"));
            }
            return Optional.empty();
        }
    };

    @Test
    void bulkheadPermitIsHeldDuringLatchedBackoff() throws Exception {
        AtomicInteger attempts = new AtomicInteger();
        CountDownLatch enteredBackoff = new CountDownLatch(1);
        CountDownLatch finishBackoff = new CountDownLatch(1);
        AttemptDispatch inner = new AttemptDispatch() {
            @Override
            public <T> AttemptOutcome<T> attempt(PreparedCall<T> call) {
                int n = attempts.incrementAndGet();
                if (n == 1) {
                    return retryable();
                }
                return recovered();
            }
        };
        RetryHandler retry = new RetryHandler(ENDPOINT, inner, duration -> {
            enteredBackoff.countDown();
            if (!finishBackoff.await(2, TimeUnit.SECONDS)) {
                throw new InterruptedException("backoff not released");
            }
        });
        BulkheadHandler pipeline = new BulkheadHandler(GROUPS, new Semaphore(1, true), retry);
        ExecutorService pool = Executors.newSingleThreadExecutor();
        try {
            Future<Result<String, DestinationHttpFailure>> logical = pool.submit(
                () -> pipeline.dispatch(prepared(DestinationCall.get("/v1/flaky"))));
            assertTrue(enteredBackoff.await(2, TimeUnit.SECONDS));
            assertEquals(1, attempts.get());
            assertFalse(logical.isDone());
            Result<String, DestinationHttpFailure> shed = pipeline.dispatch(prepared(DestinationCall.get("/v1/echo")));
            DestinationHttpFailure.Unavailable unavailable = assertInstanceOf(
                DestinationHttpFailure.Unavailable.class,
                shed.fold(value -> { throw new AssertionError(value); }, error -> error));
            assertEquals("bulkhead", unavailable.reason());
            finishBackoff.countDown();
            assertEquals("ok", logical.get(2, TimeUnit.SECONDS)
                .fold(value -> value, error -> { throw new AssertionError(error); }));
            assertEquals(2, attempts.get());
        } finally {
            finishBackoff.countDown();
            pool.shutdownNow();
        }
    }

    @Test
    void replaySafeRetryInvokesAFreshInnerAttempt() {
        AtomicInteger attempts = new AtomicInteger();
        RetryHandler retry = new RetryHandler(ENDPOINT, new AttemptDispatch() {
            @Override
            public <T> AttemptOutcome<T> attempt(PreparedCall<T> call) {
                if (attempts.incrementAndGet() == 1) {
                    return retryable();
                }
                return recovered();
            }
        }, duration -> { });
        Result<String, DestinationHttpFailure> recovered = retry.dispatch(prepared(DestinationCall.get("/v1/flaky")));
        assertEquals("ok", recovered.fold(value -> value, error -> { throw new AssertionError(error); }));
        assertEquals(2, attempts.get());
    }

    @Test
    void halfOpenProbeDoesNotRetry() {
        AtomicInteger attempts = new AtomicInteger();
        RetryHandler retry = new RetryHandler(ENDPOINT, new AttemptDispatch() {
            @Override
            public <T> AttemptOutcome<T> attempt(PreparedCall<T> call) {
                attempts.incrementAndGet();
                return new AttemptOutcome<>(
                    Result.err(DestinationHttpFailure.unavailable(GROUPS, "http_error", 503)),
                    AttemptOutcome.BreakerClass.FAILURE,
                    AttemptOutcome.RetryClass.RETRYABLE,
                    true);
            }
        }, duration -> { throw new AssertionError("backoff"); });
        Result<String, DestinationHttpFailure> probe = retry.dispatch(prepared(DestinationCall.get("/v1/flaky")));
        DestinationHttpFailure.Unavailable unavailable = assertInstanceOf(DestinationHttpFailure.Unavailable.class,
            probe.fold(value -> { throw new AssertionError(value); }, error -> error));
        assertEquals(Optional.of(503), unavailable.status());
        assertEquals(1, attempts.get());
    }

    @Test
    void interruptDuringBackoffDoesNotStartAnotherAttempt() {
        Thread.interrupted();
        AtomicInteger attempts = new AtomicInteger();
        RetryHandler retry = new RetryHandler(ENDPOINT, new AttemptDispatch() {
            @Override
            public <T> AttemptOutcome<T> attempt(PreparedCall<T> call) {
                attempts.incrementAndGet();
                return retryable();
            }
        }, duration -> { throw new InterruptedException("stopped"); });
        Result<String, DestinationHttpFailure> interrupted = retry.dispatch(prepared(DestinationCall.get("/v1/flaky")));
        DestinationHttpFailure.Unavailable unavailable = assertInstanceOf(DestinationHttpFailure.Unavailable.class,
            interrupted.fold(value -> { throw new AssertionError(value); }, error -> error));
        assertEquals("interrupted", unavailable.reason());
        assertEquals(1, attempts.get());
        assertTrue(Thread.currentThread().isInterrupted());
        Thread.interrupted();
    }

    @Test
    void openCircuitDoesNotInvokeTheInnerAttempt() {
        CircuitBreakerConfig config = CircuitBreakerConfig.custom()
            .failureRateThreshold(50.0f)
            .slidingWindowSize(2)
            .minimumNumberOfCalls(2)
            .waitDurationInOpenState(Duration.ofSeconds(30))
            .permittedNumberOfCallsInHalfOpenState(1)
            .build();
        CircuitBreaker breaker = CircuitBreaker.of("groups", config);
        AtomicInteger inner = new AtomicInteger();
        CircuitBreakerHandler handler = new CircuitBreakerHandler(GROUPS, breaker, new AttemptDispatch() {
            @Override
            public <T> AttemptOutcome<T> attempt(PreparedCall<T> call) {
                inner.incrementAndGet();
                return new AttemptOutcome<>(
                    Result.err(DestinationHttpFailure.unavailable(GROUPS, "http_error", 503)),
                    AttemptOutcome.BreakerClass.FAILURE,
                    AttemptOutcome.RetryClass.RETRYABLE,
                    false,
                    new IllegalStateException("upstream"));
            }
        });
        handler.attempt(prepared(DestinationCall.get("/v1/a")));
        handler.attempt(prepared(DestinationCall.get("/v1/b")));
        AttemptOutcome<String> open = handler.attempt(prepared(DestinationCall.get("/v1/c")));
        DestinationHttpFailure.Unavailable unavailable = assertInstanceOf(DestinationHttpFailure.Unavailable.class,
            open.result().fold(value -> { throw new AssertionError(value); }, error -> error));
        assertEquals("circuit_open", unavailable.reason());
        assertEquals(2, inner.get());
        assertEquals(AttemptOutcome.BreakerClass.NEUTRAL, open.breaker());
    }

    @Test
    void responseProcessorClassifiesSuccessDenialAndTransientFailure() {
        ResponseProcessor processor = new ResponseProcessor();
        AttemptOutcome<String> ok = processor.classify(GROUPS, BODY,
            new JdkHttpExchange.WireResponse(200, "ok".getBytes(StandardCharsets.UTF_8), false,
                Optional.of("application/json")));
        assertEquals("ok", ok.result().fold(value -> value, error -> { throw new AssertionError(error); }));
        assertEquals(AttemptOutcome.BreakerClass.SUCCESS, ok.breaker());
        assertEquals(AttemptOutcome.RetryClass.NOT_RETRYABLE, ok.retry());

        AttemptOutcome<String> denied = processor.classify(GROUPS, BODY,
            new JdkHttpExchange.WireResponse(404, "{\"code\":\"group_not_found\"}".getBytes(StandardCharsets.UTF_8),
                false, Optional.of("application/problem+json")));
        assertInstanceOf(DestinationHttpFailure.Denied.class,
            denied.result().fold(value -> { throw new AssertionError(value); }, error -> error));
        assertEquals(AttemptOutcome.BreakerClass.SUCCESS, denied.breaker());

        AttemptOutcome<String> transientFailure = processor.classify(GROUPS, BODY,
            new JdkHttpExchange.WireResponse(503, new byte[0], false, Optional.empty()));
        assertEquals(AttemptOutcome.BreakerClass.FAILURE, transientFailure.breaker());
        assertEquals(AttemptOutcome.RetryClass.RETRYABLE, transientFailure.retry());

        AttemptOutcome<String> unauthorized = processor.classify(GROUPS, BODY,
            new JdkHttpExchange.WireResponse(401, new byte[0], false, Optional.empty()));
        assertEquals(AttemptOutcome.BreakerClass.NEUTRAL, unauthorized.breaker());
        assertEquals(AttemptOutcome.RetryClass.NOT_RETRYABLE, unauthorized.retry());

        AttemptOutcome<String> overflow = processor.classify(GROUPS, BODY,
            new JdkHttpExchange.WireResponse(200, null, true, Optional.of("application/json")));
        assertEquals(AttemptOutcome.BreakerClass.FAILURE, overflow.breaker());
        assertEquals(AttemptOutcome.RetryClass.NOT_RETRYABLE, overflow.retry());
    }

    private static PreparedCall<String> prepared(DestinationCall call) {
        return new PreparedCall<>(ENDPOINT, call, URI.create("https://groups.test" + call.path()),
            Optional.empty(), Optional.empty(), BODY, CLOCK);
    }

    private static <T> AttemptOutcome<T> retryable() {
        return new AttemptOutcome<>(
            Result.err(DestinationHttpFailure.unavailable(GROUPS, "http_error", 503)),
            AttemptOutcome.BreakerClass.FAILURE,
            AttemptOutcome.RetryClass.RETRYABLE,
            false);
    }

    @SuppressWarnings("unchecked")
    private static <T> AttemptOutcome<T> recovered() {
        return (AttemptOutcome<T>) new AttemptOutcome<String>(Result.ok("ok"), AttemptOutcome.BreakerClass.SUCCESS,
            AttemptOutcome.RetryClass.NOT_RETRYABLE, false);
    }
}

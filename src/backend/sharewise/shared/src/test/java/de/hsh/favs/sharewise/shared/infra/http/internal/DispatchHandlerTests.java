package de.hsh.favs.sharewise.shared.infra.http.internal;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import de.hsh.favs.sharewise.shared.infra.http.AttemptDispatch;
import de.hsh.favs.sharewise.shared.infra.http.AttemptOutcome;
import de.hsh.favs.sharewise.shared.infra.http.CompletedHttpResponse;
import de.hsh.favs.sharewise.shared.infra.http.InterServiceDispatchCall;
import de.hsh.favs.sharewise.shared.infra.http.GuardRejection;
import de.hsh.favs.sharewise.shared.infra.http.InterServiceCall;
import de.hsh.favs.sharewise.shared.infra.http.InterServiceCallAuth;
import de.hsh.favs.sharewise.shared.infra.http.HttpDestination;
import de.hsh.favs.sharewise.shared.infra.http.InterServiceHttpFailure;
import de.hsh.favs.sharewise.shared.infra.http.DestinationId;
import de.hsh.favs.sharewise.shared.infra.http.DestinationResiliencePolicy;
import de.hsh.favs.sharewise.shared.infra.http.JsonResponseContract;
import de.hsh.favs.sharewise.shared.infra.http.PreExecutionGuard;
import de.hsh.favs.sharewise.shared.infra.http.ResponseContract;
import de.hsh.favs.sharewise.shared.infra.security.JwtSignatureService;
import de.hsh.favs.sharewise.shared.infra.security.ServiceIdentity;
import de.hsh.favs.sharewise.shared.result.Result;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerConfig;
import java.io.IOException;
import java.net.ConnectException;
import java.net.URI;
import java.nio.channels.ClosedChannelException;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtClaimsSet;

class DispatchHandlerTests {
    private static final DestinationId GROUPS = new DestinationId("groups");
    private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-11-20T12:00:00Z"), ZoneOffset.UTC);
    private static final HttpDestination ENDPOINT = new HttpDestination(
        GROUPS, URI.create("https://groups.test"), "urn:sharewise:api:groups", false,
        DestinationResiliencePolicy.defaults().withBulkheadPermits(1).withRetryBackoff(Duration.ofSeconds(5)));
    private static final ResponseContract<String> BODY = new ResponseContract<>() {
        @Override
        public Result<String, String> readSuccess(CompletedHttpResponse response) {
            return Result.ok(new String(response.body(), StandardCharsets.UTF_8));
        }

        @Override
        public Optional<InterServiceHttpFailure.Denied> denial(
                DestinationId destination, int status, Optional<String> problemCode) {
            if (status == 404 && problemCode.filter("group_not_found"::equals).isPresent()) {
                return Optional.of(InterServiceHttpFailure.denied(destination, status, "group_not_found"));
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
            public <T> AttemptOutcome<T> attempt(InterServiceDispatchCall<T> call) {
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
            Future<Result<String, InterServiceHttpFailure>> logical = pool.submit(
                () -> pipeline.dispatch(prepared(InterServiceCall.get("/v1/flaky"))));
            assertTrue(enteredBackoff.await(2, TimeUnit.SECONDS));
            assertEquals(1, attempts.get());
            assertFalse(logical.isDone());
            Result<String, InterServiceHttpFailure> shed = pipeline.dispatch(prepared(InterServiceCall.get("/v1/echo")));
            InterServiceHttpFailure.Unavailable unavailable = assertInstanceOf(
                InterServiceHttpFailure.Unavailable.class,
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
    void uncertainTimeoutDoesNotRetry() {
        AtomicInteger attempts = new AtomicInteger();
        RetryHandler retry = new RetryHandler(ENDPOINT, new AttemptDispatch() {
            @Override
            public <T> AttemptOutcome<T> attempt(InterServiceDispatchCall<T> call) {
                attempts.incrementAndGet();
                return timeoutOutcome();
            }
        }, duration -> { throw new AssertionError("backoff"); });
        Result<String, InterServiceHttpFailure> timedOut =
            retry.dispatch(prepared(InterServiceCall.uncertain(HttpMethod.POST, "/v1/write")));
        InterServiceHttpFailure.Unavailable unavailable = assertInstanceOf(InterServiceHttpFailure.Unavailable.class,
            timedOut.fold(value -> { throw new AssertionError(value); }, error -> error));
        assertEquals("timeout", unavailable.reason());
        assertEquals(1, attempts.get());
    }

    @Test
    void replaySafeTimeoutRetriesAFreshAttempt() {
        AtomicInteger attempts = new AtomicInteger();
        RetryHandler retry = new RetryHandler(ENDPOINT, new AttemptDispatch() {
            @Override
            public <T> AttemptOutcome<T> attempt(InterServiceDispatchCall<T> call) {
                if (attempts.incrementAndGet() == 1) {
                    return timeoutOutcome();
                }
                return recovered();
            }
        }, duration -> { });
        Result<String, InterServiceHttpFailure> recovered =
            retry.dispatch(prepared(InterServiceCall.get("/v1/verify")));
        assertEquals("ok", recovered.fold(value -> value, error -> { throw new AssertionError(error); }));
        assertEquals(2, attempts.get());
    }

    @Test
    void timeoutFailuresOpenTheBreakerWithoutFurtherDispatch() {
        CircuitBreakerConfig config = CircuitBreakerConfig.custom()
            .failureRateThreshold(50.0f)
            .slidingWindowSize(2)
            .minimumNumberOfCalls(2)
            .waitDurationInOpenState(Duration.ofSeconds(5))
            .permittedNumberOfCallsInHalfOpenState(1)
            .build();
        CircuitBreaker breaker = CircuitBreaker.of("timeout-open", config);
        AtomicInteger inner = new AtomicInteger();
        CircuitBreakerHandler handler = new CircuitBreakerHandler(GROUPS, breaker, new AttemptDispatch() {
            @Override
            public <T> AttemptOutcome<T> attempt(InterServiceDispatchCall<T> call) {
                inner.incrementAndGet();
                return timeoutOutcome();
            }
        });
        handler.attempt(prepared(InterServiceCall.get("/v1/a")));
        handler.attempt(prepared(InterServiceCall.get("/v1/b")));
        AttemptOutcome<String> open = handler.attempt(prepared(InterServiceCall.get("/v1/c")));
        InterServiceHttpFailure.Unavailable unavailable = assertInstanceOf(InterServiceHttpFailure.Unavailable.class,
            open.result().fold(value -> { throw new AssertionError(value); }, error -> error));
        assertEquals("circuit_open", unavailable.reason());
        assertEquals(2, inner.get());
        assertEquals(AttemptOutcome.BreakerClass.NEUTRAL, open.breaker());
    }

    @Test
    void signingCompletesBeforeTransportSend() throws Exception {
        AtomicInteger order = new AtomicInteger();
        AtomicInteger signedAt = new AtomicInteger();
        AtomicInteger sentAt = new AtomicInteger();
        RequestPreparation preparation = new RequestPreparation(unusedSigner(), ENDPOINT) {
            @Override
            String serviceToken() {
                signedAt.set(order.incrementAndGet());
                return "token";
            }

            @Override
            HttpRequest httpRequest(PreparedCall<?> call, String serviceToken) {
                return HttpRequest.newBuilder(call.target()).GET().build();
            }
        };
        JdkHttpExchange transport = new JdkHttpExchange(STUB_HTTP, Duration.ofMillis(1)) {
            @Override
            WireResponse send(HttpRequest request) {
                sentAt.set(order.incrementAndGet());
                return new WireResponse(200, "ok".getBytes(StandardCharsets.UTF_8), false,
                    Optional.of("application/json"));
            }
        };
        Result<String, InterServiceHttpFailure> ok =
            new RetryHandler(ENDPOINT, preparedAttempt(preparation, transport), duration -> { })
                .dispatch(prepared(InterServiceCall.get("/v1/verify")));
        assertEquals("ok", ok.fold(value -> value, error -> { throw new AssertionError(error); }));
        assertEquals(1, signedAt.get());
        assertEquals(2, sentAt.get());
    }

    @Test
    void timeoutReleasesTheBulkhead() {
        Semaphore bulkhead = new Semaphore(1);
        OnceHandler once = new OnceHandler(new AttemptDispatch() {
            @Override
            public <T> AttemptOutcome<T> attempt(InterServiceDispatchCall<T> call) {
                return timeoutOutcome();
            }
        });
        BulkheadHandler pipeline = new BulkheadHandler(GROUPS, bulkhead, once);
        InterServiceHttpFailure.Unavailable unavailable = assertInstanceOf(InterServiceHttpFailure.Unavailable.class,
            pipeline.dispatch(prepared(InterServiceCall.get("/v1/verify")))
                .fold(value -> { throw new AssertionError(value); }, error -> error));
        assertEquals("timeout", unavailable.reason());
        assertEquals(1, bulkhead.availablePermits());
    }

    @Test
    void replaySafeRetryInvokesAFreshInnerAttempt() {
        AtomicInteger attempts = new AtomicInteger();
        RetryHandler retry = new RetryHandler(ENDPOINT, new AttemptDispatch() {
            @Override
            public <T> AttemptOutcome<T> attempt(InterServiceDispatchCall<T> call) {
                if (attempts.incrementAndGet() == 1) {
                    return retryable();
                }
                return recovered();
            }
        }, duration -> { });
        Result<String, InterServiceHttpFailure> recovered = retry.dispatch(prepared(InterServiceCall.get("/v1/flaky")));
        assertEquals("ok", recovered.fold(value -> value, error -> { throw new AssertionError(error); }));
        assertEquals(2, attempts.get());
    }

    @Test
    void preExecutionGuardBlocksRetryWithoutAnotherInnerAttempt() {
        AtomicInteger attempts = new AtomicInteger();
        AtomicInteger checks = new AtomicInteger();
        PreExecutionGuard secondCall = (destination, call) -> {
            if (checks.incrementAndGet() > 1) {
                return Optional.of(rejection("blocked"));
            }
            return Optional.empty();
        };
        RetryHandler retry = new RetryHandler(ENDPOINT, new AttemptGateHandler(GROUPS, List.of(secondCall),
            new AttemptDispatch() {
                @Override
                public <T> AttemptOutcome<T> attempt(InterServiceDispatchCall<T> call) {
                    attempts.incrementAndGet();
                    return retryable();
                }
            }), duration -> { });
        IllegalStateException blocked = assertThrows(IllegalStateException.class,
            () -> retry.dispatch(prepared(InterServiceCall.get("/v1/flaky"))));
        assertEquals("blocked", blocked.getMessage());
        assertEquals(1, attempts.get());
        assertEquals(2, checks.get());
    }

    @Test
    void guardRejectionOnRetryReleasesTheBulkhead() {
        Semaphore bulkhead = new Semaphore(1);
        AtomicInteger checks = new AtomicInteger();
        PreExecutionGuard secondCall = (destination, call) -> {
            if (checks.incrementAndGet() > 1) {
                return Optional.of(rejection("blocked"));
            }
            return Optional.empty();
        };
        RetryHandler retry = new RetryHandler(ENDPOINT, new AttemptGateHandler(GROUPS, List.of(secondCall),
            new AttemptDispatch() {
                @Override
                public <T> AttemptOutcome<T> attempt(InterServiceDispatchCall<T> call) {
                    return retryable();
                }
            }), duration -> { });
        BulkheadHandler pipeline = new BulkheadHandler(GROUPS, bulkhead, retry);
        assertThrows(IllegalStateException.class,
            () -> pipeline.dispatch(prepared(InterServiceCall.get("/v1/flaky"))));
        assertEquals(1, bulkhead.availablePermits());
    }

    @Test
    void halfOpenProbeDoesNotRetry() {
        CircuitBreakerConfig config = CircuitBreakerConfig.custom()
            .failureRateThreshold(50.0f)
            .slidingWindowSize(2)
            .minimumNumberOfCalls(2)
            .waitDurationInOpenState(Duration.ofSeconds(5))
            .permittedNumberOfCallsInHalfOpenState(1)
            .build();
        CircuitBreaker breaker = CircuitBreaker.of("half-open-no-retry", config);
        AtomicInteger attempts = new AtomicInteger();
        CircuitBreakerHandler handler = new CircuitBreakerHandler(GROUPS, breaker, new AttemptDispatch() {
            @Override
            public <T> AttemptOutcome<T> attempt(InterServiceDispatchCall<T> call) {
                attempts.incrementAndGet();
                return retryable();
            }
        });
        handler.attempt(prepared(InterServiceCall.get("/v1/a")));
        handler.attempt(prepared(InterServiceCall.get("/v1/b")));
        enterHalfOpen(breaker);
        RetryHandler retry = new RetryHandler(ENDPOINT, handler, duration -> {
            throw new AssertionError("backoff");
        });
        Result<String, InterServiceHttpFailure> probe = retry.dispatch(prepared(InterServiceCall.get("/v1/flaky")));
        InterServiceHttpFailure.Unavailable unavailable = assertInstanceOf(InterServiceHttpFailure.Unavailable.class,
            probe.fold(value -> { throw new AssertionError(value); }, error -> error));
        assertEquals(Optional.of(503), unavailable.status());
        assertEquals(3, attempts.get());
    }

    @Test
    void retryHandlerRetriesHalfOpenFlagFromANonBreakerContinuation() {
        AtomicInteger attempts = new AtomicInteger();
        RetryHandler retry = new RetryHandler(ENDPOINT, new AttemptDispatch() {
            @Override
            public <T> AttemptOutcome<T> attempt(InterServiceDispatchCall<T> call) {
                if (attempts.incrementAndGet() == 1) {
                    return new AttemptOutcome<>(
                        Result.err(InterServiceHttpFailure.unavailable(GROUPS, "http_error", 503)),
                        AttemptOutcome.BreakerClass.FAILURE,
                        AttemptOutcome.RetryClass.RETRYABLE,
                        true);
                }
                return recovered();
            }
        }, duration -> { });
        Result<String, InterServiceHttpFailure> recovered =
            retry.dispatch(prepared(InterServiceCall.get("/v1/flaky")));
        assertEquals("ok", recovered.fold(value -> value, error -> { throw new AssertionError(error); }));
        assertEquals(2, attempts.get());
    }

    @Test
    void interruptDuringBackoffDoesNotStartAnotherAttempt() {
        Thread.interrupted();
        AtomicInteger attempts = new AtomicInteger();
        RetryHandler retry = new RetryHandler(ENDPOINT, new AttemptDispatch() {
            @Override
            public <T> AttemptOutcome<T> attempt(InterServiceDispatchCall<T> call) {
                attempts.incrementAndGet();
                return retryable();
            }
        }, duration -> { throw new InterruptedException("stopped"); });
        Result<String, InterServiceHttpFailure> interrupted = retry.dispatch(prepared(InterServiceCall.get("/v1/flaky")));
        InterServiceHttpFailure.Unavailable unavailable = assertInstanceOf(InterServiceHttpFailure.Unavailable.class,
            interrupted.fold(value -> { throw new AssertionError(value); }, error -> error));
        assertEquals("interrupted", unavailable.reason());
        assertEquals(1, attempts.get());
        assertTrue(Thread.currentThread().isInterrupted());
        Thread.interrupted();
    }

    @Test
    void preInterruptedThreadDoesNotDispatch() {
        Thread.currentThread().interrupt();
        AtomicInteger attempts = new AtomicInteger();
        RetryHandler retry = new RetryHandler(ENDPOINT, new AttemptGateHandler(GROUPS, List.of(),
            new AttemptDispatch() {
                @Override
                public <T> AttemptOutcome<T> attempt(InterServiceDispatchCall<T> call) {
                    attempts.incrementAndGet();
                    return recovered();
                }
            }), duration -> { throw new AssertionError("backoff"); });
        try {
            Result<String, InterServiceHttpFailure> interrupted =
                retry.dispatch(prepared(InterServiceCall.get("/v1/verify")));
            InterServiceHttpFailure.Unavailable unavailable = assertInstanceOf(
                InterServiceHttpFailure.Unavailable.class,
                interrupted.fold(value -> { throw new AssertionError(value); }, error -> error));
            assertEquals("interrupted", unavailable.reason());
            assertEquals(0, attempts.get());
            assertTrue(Thread.currentThread().isInterrupted());
        } finally {
            Thread.interrupted();
        }
    }

    @Test
    void interruptAfterTransientResultWithZeroBackoffDoesNotDispatchAgain() {
        Thread.interrupted();
        AtomicInteger attempts = new AtomicInteger();
        HttpDestination zeroBackoff = new HttpDestination(
            GROUPS, URI.create("https://groups.test"), "urn:sharewise:api:groups", false,
            DestinationResiliencePolicy.defaults().withRetryBackoff(Duration.ZERO));
        RetryHandler retry = new RetryHandler(zeroBackoff, new AttemptGateHandler(GROUPS, List.of(),
            new AttemptDispatch() {
                @Override
                public <T> AttemptOutcome<T> attempt(InterServiceDispatchCall<T> call) {
                    int n = attempts.incrementAndGet();
                    if (n == 1) {
                        Thread.currentThread().interrupt();
                        return retryable();
                    }
                    return recovered();
                }
            }), duration -> { throw new AssertionError("zero backoff must not wait"); });
        try {
            Result<String, InterServiceHttpFailure> interrupted =
                retry.dispatch(prepared(InterServiceCall.get("/v1/flaky")));
            InterServiceHttpFailure.Unavailable unavailable = assertInstanceOf(
                InterServiceHttpFailure.Unavailable.class,
                interrupted.fold(value -> { throw new AssertionError(value); }, error -> error));
            assertEquals("interrupted", unavailable.reason());
            assertEquals(1, attempts.get());
            assertTrue(Thread.currentThread().isInterrupted());
        } finally {
            Thread.interrupted();
        }
    }

    @Test
    void retryHandlerRejectsZeroExtraAttempts() {
        HttpDestination once = new HttpDestination(
            GROUPS, URI.create("https://groups.test"), "urn:sharewise:api:groups", false,
            DestinationResiliencePolicy.defaults().withMaxRetries(0));
        assertThrows(IllegalArgumentException.class, () -> new RetryHandler(once, new AttemptDispatch() {
            @Override
            public <T> AttemptOutcome<T> attempt(InterServiceDispatchCall<T> call) {
                return recovered();
            }
        }));
    }

    @Test
    void slowSuccessfulCallsDoNotOpenTheBreaker() {
        CircuitBreaker breaker = CircuitBreaker.of("slow-success",
            CircuitBreakerHandlerFactory.circuitBreakerConfig(DestinationResiliencePolicy.defaults()));
        for (int i = 0; i < 8; i++) {
            breaker.onSuccess(Duration.ofMinutes(30).toNanos(), TimeUnit.NANOSECONDS);
        }
        assertEquals(CircuitBreaker.State.CLOSED, breaker.getState());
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
            public <T> AttemptOutcome<T> attempt(InterServiceDispatchCall<T> call) {
                inner.incrementAndGet();
                return new AttemptOutcome<>(
                    Result.err(InterServiceHttpFailure.unavailable(GROUPS, "http_error", 503)),
                    AttemptOutcome.BreakerClass.FAILURE,
                    AttemptOutcome.RetryClass.RETRYABLE,
                    false,
                    new IllegalStateException("upstream"));
            }
        });
        handler.attempt(prepared(InterServiceCall.get("/v1/a")));
        handler.attempt(prepared(InterServiceCall.get("/v1/b")));
        AttemptOutcome<String> open = handler.attempt(prepared(InterServiceCall.get("/v1/c")));
        InterServiceHttpFailure.Unavailable unavailable = assertInstanceOf(InterServiceHttpFailure.Unavailable.class,
            open.result().fold(value -> { throw new AssertionError(value); }, error -> error));
        assertEquals("circuit_open", unavailable.reason());
        assertEquals(2, inner.get());
        assertEquals(AttemptOutcome.BreakerClass.NEUTRAL, open.breaker());
    }

    @Test
    void halfOpenProbeWaitsForClosedAdmittedAttemptsIncludingNeutral() throws Exception {
        CircuitBreakerConfig config = CircuitBreakerConfig.custom()
            .failureRateThreshold(50.0f)
            .slidingWindowSize(2)
            .minimumNumberOfCalls(2)
            .waitDurationInOpenState(Duration.ofMillis(50))
            .permittedNumberOfCallsInHalfOpenState(1)
            .build();
        CircuitBreaker breaker = CircuitBreaker.of("half-open-settle", config);
        AtomicInteger inner = new AtomicInteger();
        CountDownLatch firstAcquired = new CountDownLatch(1);
        CountDownLatch finishFirst = new CountDownLatch(1);
        CircuitBreakerHandler handler = new CircuitBreakerHandler(GROUPS, breaker, new AttemptDispatch() {
            @Override
            public <T> AttemptOutcome<T> attempt(InterServiceDispatchCall<T> call) {
                int n = inner.incrementAndGet();
                if (n == 1) {
                    firstAcquired.countDown();
                    try {
                        if (!finishFirst.await(2, TimeUnit.SECONDS)) {
                            throw new IllegalStateException("first attempt was not released");
                        }
                    } catch (InterruptedException interrupted) {
                        Thread.currentThread().interrupt();
                        throw new IllegalStateException(interrupted);
                    }
                    return new AttemptOutcome<>(
                        Result.err(InterServiceHttpFailure.unavailable(GROUPS, "signing")),
                        AttemptOutcome.BreakerClass.NEUTRAL,
                        AttemptOutcome.RetryClass.NOT_RETRYABLE,
                        false);
                }
                return new AttemptOutcome<>(
                    Result.err(InterServiceHttpFailure.unavailable(GROUPS, "http_error", 503)),
                    AttemptOutcome.BreakerClass.FAILURE,
                    AttemptOutcome.RetryClass.RETRYABLE,
                    false,
                    new IllegalStateException("upstream"));
            }
        });
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            Future<AttemptOutcome<String>> first = pool.submit(
                () -> handler.attempt(prepared(InterServiceCall.get("/v1/held"))));
            assertTrue(firstAcquired.await(2, TimeUnit.SECONDS));
            handler.attempt(prepared(InterServiceCall.get("/v1/fail-a")));
            handler.attempt(prepared(InterServiceCall.get("/v1/fail-b")));
            assertEquals(CircuitBreaker.State.OPEN, breaker.getState());
            enterHalfOpen(breaker);
            AttemptOutcome<String> duringInFlight = handler.attempt(prepared(InterServiceCall.get("/v1/premature")));
            InterServiceHttpFailure.Unavailable premature = assertInstanceOf(InterServiceHttpFailure.Unavailable.class,
                duringInFlight.result().fold(value -> { throw new AssertionError(value); }, error -> error));
            assertEquals("circuit_open", premature.reason());
            assertEquals(CircuitBreaker.State.HALF_OPEN, breaker.getState());
            assertEquals(3, inner.get());
            finishFirst.countDown();
            AttemptOutcome<String> held = first.get(2, TimeUnit.SECONDS);
            InterServiceHttpFailure.Unavailable signing = assertInstanceOf(InterServiceHttpFailure.Unavailable.class,
                held.result().fold(value -> { throw new AssertionError(value); }, error -> error));
            assertEquals("signing", signing.reason());
            AttemptOutcome<String> probe = handler.attempt(prepared(InterServiceCall.get("/v1/probe")));
            InterServiceHttpFailure.Unavailable probed = assertInstanceOf(InterServiceHttpFailure.Unavailable.class,
                probe.result().fold(value -> { throw new AssertionError(value); }, error -> error));
            assertEquals("http_error", probed.reason());
            assertTrue(probe.halfOpenProbe());
            assertEquals(AttemptOutcome.RetryClass.NOT_RETRYABLE, probe.retry());
            assertEquals(4, inner.get());
            AttemptOutcome<String> secondProbe = handler.attempt(prepared(InterServiceCall.get("/v1/second-probe")));
            InterServiceHttpFailure.Unavailable denied = assertInstanceOf(InterServiceHttpFailure.Unavailable.class,
                secondProbe.result().fold(value -> { throw new AssertionError(value); }, error -> error));
            assertEquals("circuit_open", denied.reason());
            assertEquals(4, inner.get());
        } finally {
            finishFirst.countDown();
            pool.shutdownNow();
        }
    }

    @Test
    void closedSuccessAfterOpenDoesNotCloseTheBreaker() throws Exception {
        CircuitBreakerConfig config = CircuitBreakerConfig.custom()
            .failureRateThreshold(50.0f)
            .slidingWindowSize(2)
            .minimumNumberOfCalls(2)
            .waitDurationInOpenState(Duration.ofMillis(50))
            .permittedNumberOfCallsInHalfOpenState(1)
            .build();
        CircuitBreaker breaker = CircuitBreaker.of("closed-success-after-open", config);
        AtomicInteger inner = new AtomicInteger();
        CountDownLatch firstAcquired = new CountDownLatch(1);
        CountDownLatch finishFirst = new CountDownLatch(1);
        CircuitBreakerHandler handler = new CircuitBreakerHandler(GROUPS, breaker, new AttemptDispatch() {
            @Override
            public <T> AttemptOutcome<T> attempt(InterServiceDispatchCall<T> call) {
                int n = inner.incrementAndGet();
                if (n == 1) {
                    firstAcquired.countDown();
                    try {
                        if (!finishFirst.await(2, TimeUnit.SECONDS)) {
                            throw new IllegalStateException("first attempt was not released");
                        }
                    } catch (InterruptedException interrupted) {
                        Thread.currentThread().interrupt();
                        throw new IllegalStateException(interrupted);
                    }
                    return success("stale");
                }
                return new AttemptOutcome<>(
                    Result.err(InterServiceHttpFailure.unavailable(GROUPS, "http_error", 503)),
                    AttemptOutcome.BreakerClass.FAILURE,
                    AttemptOutcome.RetryClass.RETRYABLE,
                    false,
                    new IllegalStateException("upstream"));
            }
        });
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            Future<AttemptOutcome<String>> first = pool.submit(
                () -> handler.attempt(prepared(InterServiceCall.get("/v1/held"))));
            assertTrue(firstAcquired.await(2, TimeUnit.SECONDS));
            handler.attempt(prepared(InterServiceCall.get("/v1/fail-a")));
            handler.attempt(prepared(InterServiceCall.get("/v1/fail-b")));
            assertEquals(CircuitBreaker.State.OPEN, breaker.getState());
            AttemptOutcome<String> duringInFlight = handler.attempt(prepared(InterServiceCall.get("/v1/premature")));
            InterServiceHttpFailure.Unavailable premature = assertInstanceOf(InterServiceHttpFailure.Unavailable.class,
                duringInFlight.result().fold(value -> { throw new AssertionError(value); }, error -> error));
            assertEquals("circuit_open", premature.reason());
            finishFirst.countDown();
            AttemptOutcome<String> held = first.get(2, TimeUnit.SECONDS);
            assertEquals("stale", held.result().fold(value -> value, error -> { throw new AssertionError(error); }));
            assertEquals(CircuitBreaker.State.OPEN, breaker.getState());
            enterHalfOpen(breaker);
            AttemptOutcome<String> probe = handler.attempt(prepared(InterServiceCall.get("/v1/probe")));
            assertTrue(probe.halfOpenProbe());
            assertEquals(AttemptOutcome.RetryClass.NOT_RETRYABLE, probe.retry());
            assertEquals(CircuitBreaker.State.OPEN, breaker.getState());
            AttemptOutcome<String> secondProbe = handler.attempt(prepared(InterServiceCall.get("/v1/second-probe")));
            InterServiceHttpFailure.Unavailable denied = assertInstanceOf(InterServiceHttpFailure.Unavailable.class,
                secondProbe.result().fold(value -> { throw new AssertionError(value); }, error -> error));
            assertEquals("circuit_open", denied.reason());
        } finally {
            finishFirst.countDown();
            pool.shutdownNow();
        }
    }

    @Test
    void unexpectedProbeFailureReleasesInFlightForTheNextTrial() throws Exception {
        CircuitBreakerConfig config = CircuitBreakerConfig.custom()
            .failureRateThreshold(50.0f)
            .slidingWindowSize(2)
            .minimumNumberOfCalls(2)
            .waitDurationInOpenState(Duration.ofMillis(50))
            .permittedNumberOfCallsInHalfOpenState(1)
            .build();
        CircuitBreaker breaker = CircuitBreaker.of("probe-throw", config);
        AtomicInteger inner = new AtomicInteger();
        CircuitBreakerHandler handler = new CircuitBreakerHandler(GROUPS, breaker, new AttemptDispatch() {
            @Override
            public <T> AttemptOutcome<T> attempt(InterServiceDispatchCall<T> call) {
                int n = inner.incrementAndGet();
                if (n <= 2) {
                    return new AttemptOutcome<>(
                        Result.err(InterServiceHttpFailure.unavailable(GROUPS, "http_error", 503)),
                        AttemptOutcome.BreakerClass.FAILURE,
                        AttemptOutcome.RetryClass.RETRYABLE,
                        false,
                        new IllegalStateException("upstream"));
                }
                if (n == 3) {
                    throw new IllegalStateException("probe exploded");
                }
                return new AttemptOutcome<>(
                    Result.err(InterServiceHttpFailure.unavailable(GROUPS, "http_error", 503)),
                    AttemptOutcome.BreakerClass.FAILURE,
                    AttemptOutcome.RetryClass.RETRYABLE,
                    false,
                    new IllegalStateException("upstream"));
            }
        });
        handler.attempt(prepared(InterServiceCall.get("/v1/fail-a")));
        handler.attempt(prepared(InterServiceCall.get("/v1/fail-b")));
        assertEquals(CircuitBreaker.State.OPEN, breaker.getState());
        enterHalfOpen(breaker);
        IllegalStateException thrown = assertThrows(IllegalStateException.class,
            () -> handler.attempt(prepared(InterServiceCall.get("/v1/probe"))));
        assertEquals("probe exploded", thrown.getMessage());
        AttemptOutcome<String> nextTrial = handler.attempt(prepared(InterServiceCall.get("/v1/retry-probe")));
        InterServiceHttpFailure.Unavailable probed = assertInstanceOf(InterServiceHttpFailure.Unavailable.class,
            nextTrial.result().fold(value -> { throw new AssertionError(value); }, error -> error));
        assertEquals("http_error", probed.reason());
        assertEquals(4, inner.get());
    }

    @Test
    void concurrentHalfOpenAllowsOnlyOneInnerAttempt() throws Exception {
        CircuitBreakerConfig config = CircuitBreakerConfig.custom()
            .failureRateThreshold(50.0f)
            .slidingWindowSize(2)
            .minimumNumberOfCalls(2)
            .waitDurationInOpenState(Duration.ofMillis(50))
            .permittedNumberOfCallsInHalfOpenState(1)
            .build();
        CircuitBreaker breaker = CircuitBreaker.of("concurrent-half-open", config);
        AtomicInteger inner = new AtomicInteger();
        CountDownLatch probeStarted = new CountDownLatch(1);
        CountDownLatch finishProbe = new CountDownLatch(1);
        CircuitBreakerHandler handler = new CircuitBreakerHandler(GROUPS, breaker, new AttemptDispatch() {
            @Override
            public <T> AttemptOutcome<T> attempt(InterServiceDispatchCall<T> call) {
                inner.incrementAndGet();
                if (breaker.getState() == CircuitBreaker.State.HALF_OPEN) {
                    probeStarted.countDown();
                    try {
                        if (!finishProbe.await(2, TimeUnit.SECONDS)) {
                            throw new IllegalStateException("probe not released");
                        }
                    } catch (InterruptedException interrupted) {
                        Thread.currentThread().interrupt();
                        throw new IllegalStateException(interrupted);
                    }
                }
                return new AttemptOutcome<>(
                    Result.err(InterServiceHttpFailure.unavailable(GROUPS, "http_error", 503)),
                    AttemptOutcome.BreakerClass.FAILURE,
                    AttemptOutcome.RetryClass.RETRYABLE,
                    false,
                    new IllegalStateException("upstream"));
            }
        });
        handler.attempt(prepared(InterServiceCall.get("/v1/fail-a")));
        handler.attempt(prepared(InterServiceCall.get("/v1/fail-b")));
        assertEquals(CircuitBreaker.State.OPEN, breaker.getState());
        enterHalfOpen(breaker);
        ExecutorService pool = Executors.newSingleThreadExecutor();
        try {
            Future<AttemptOutcome<String>> probe = pool.submit(
                () -> handler.attempt(prepared(InterServiceCall.get("/v1/probe"))));
            assertTrue(probeStarted.await(2, TimeUnit.SECONDS));
            AttemptOutcome<String> concurrent = handler.attempt(prepared(InterServiceCall.get("/v1/other")));
            InterServiceHttpFailure.Unavailable denied = assertInstanceOf(InterServiceHttpFailure.Unavailable.class,
                concurrent.result().fold(value -> { throw new AssertionError(value); }, error -> error));
            assertEquals("circuit_open", denied.reason());
            assertEquals(3, inner.get());
            finishProbe.countDown();
            probe.get(2, TimeUnit.SECONDS);
        } finally {
            finishProbe.countDown();
            pool.shutdownNow();
        }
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
        assertInstanceOf(InterServiceHttpFailure.Denied.class,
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

        JsonResponseContract<OkBody> json = JsonResponseContract.of(OkBody.class);
        byte[] jsonBody = "{\"ok\":\"true\"}".getBytes(StandardCharsets.UTF_8);
        AttemptOutcome<OkBody> accepted = processor.classify(GROUPS, json,
            new JdkHttpExchange.WireResponse(200, jsonBody, false, Optional.of("application/json;charset=utf-8")));
        assertEquals("true", accepted.result().fold(OkBody::ok, error -> { throw new AssertionError(error); }));
        assertEquals(AttemptOutcome.BreakerClass.SUCCESS, accepted.breaker());

        AttemptOutcome<OkBody> accepted202 = processor.classify(GROUPS, json,
            new JdkHttpExchange.WireResponse(202, jsonBody, false, Optional.of("application/json")));
        assertEquals(AttemptOutcome.BreakerClass.FAILURE, accepted202.breaker());
        assertEquals(AttemptOutcome.RetryClass.NOT_RETRYABLE, accepted202.retry());
        assertInstanceOf(InterServiceHttpFailure.Unavailable.class,
            accepted202.result().fold(value -> { throw new AssertionError(value); }, error -> error));

        AttemptOutcome<OkBody> plain = processor.classify(GROUPS, json,
            new JdkHttpExchange.WireResponse(200, jsonBody, false, Optional.of("text/plain")));
        assertEquals(AttemptOutcome.BreakerClass.FAILURE, plain.breaker());
        assertEquals(AttemptOutcome.RetryClass.NOT_RETRYABLE, plain.retry());
    }

    @Test
    void problemDocumentsRequireProblemJsonAndValidCode() {
        ResponseProcessor processor = new ResponseProcessor();
        byte[] denial = "{\"code\":\"group_not_found\"}".getBytes(StandardCharsets.UTF_8);
        AttemptOutcome<String> textPlain = processor.classify(GROUPS, BODY,
            new JdkHttpExchange.WireResponse(404, denial, false, Optional.of("text/plain")));
        assertInstanceOf(InterServiceHttpFailure.Unavailable.class,
            textPlain.result().fold(value -> { throw new AssertionError(value); }, error -> error));
        assertEquals(AttemptOutcome.BreakerClass.NEUTRAL, textPlain.breaker());
        assertEquals(AttemptOutcome.RetryClass.NOT_RETRYABLE, textPlain.retry());

        AttemptOutcome<String> problemJson = processor.classify(GROUPS, BODY,
            new JdkHttpExchange.WireResponse(404, denial, false,
                Optional.of("application/problem+json;charset=utf-8")));
        assertInstanceOf(InterServiceHttpFailure.Denied.class,
            problemJson.result().fold(value -> { throw new AssertionError(value); }, error -> error));
        assertEquals(AttemptOutcome.BreakerClass.SUCCESS, problemJson.breaker());

        byte[] numeric = "{\"code\":123}".getBytes(StandardCharsets.UTF_8);
        AttemptOutcome<String> malformed503 = processor.classify(GROUPS, BODY,
            new JdkHttpExchange.WireResponse(503, numeric, false, Optional.of("application/problem+json")));
        assertEquals(AttemptOutcome.BreakerClass.FAILURE, malformed503.breaker());
        assertEquals(AttemptOutcome.RetryClass.NOT_RETRYABLE, malformed503.retry());

        byte[] blank = "{\"code\":\"  \"}".getBytes(StandardCharsets.UTF_8);
        AttemptOutcome<String> blank503 = processor.classify(GROUPS, BODY,
            new JdkHttpExchange.WireResponse(503, blank, false, Optional.of("application/problem+json")));
        assertEquals(AttemptOutcome.RetryClass.NOT_RETRYABLE, blank503.retry());

        byte[] unknown = "{\"code\":\"proxy_timeout\"}".getBytes(StandardCharsets.UTF_8);
        AttemptOutcome<String> transientProblem = processor.classify(GROUPS, BODY,
            new JdkHttpExchange.WireResponse(503, unknown, false, Optional.of("application/problem+json")));
        assertEquals(AttemptOutcome.BreakerClass.FAILURE, transientProblem.breaker());
        assertEquals(AttemptOutcome.RetryClass.RETRYABLE, transientProblem.retry());
        InterServiceHttpFailure.Unavailable unavailable = assertInstanceOf(InterServiceHttpFailure.Unavailable.class,
            transientProblem.result().fold(value -> { throw new AssertionError(value); }, error -> error));
        assertEquals(Optional.of("proxy_timeout"), unavailable.problemCode());

        AttemptOutcome<String> emptyTransient = processor.classify(GROUPS, BODY,
            new JdkHttpExchange.WireResponse(503, new byte[0], false, Optional.of("text/html")));
        assertEquals(AttemptOutcome.RetryClass.RETRYABLE, emptyTransient.retry());

        byte[] matchingStatus = "{\"status\":404,\"title\":\"Missing\",\"code\":\"group_not_found\"}"
            .getBytes(StandardCharsets.UTF_8);
        AttemptOutcome<String> matching = processor.classify(GROUPS, BODY,
            new JdkHttpExchange.WireResponse(404, matchingStatus, false,
                Optional.of("application/problem+json")));
        assertInstanceOf(InterServiceHttpFailure.Denied.class,
            matching.result().fold(value -> { throw new AssertionError(value); }, error -> error));
        assertEquals(AttemptOutcome.BreakerClass.SUCCESS, matching.breaker());

        byte[] contradictory = "{\"status\":503,\"title\":42,\"code\":\"group_not_found\"}"
            .getBytes(StandardCharsets.UTF_8);
        AttemptOutcome<String> invalidMembers = processor.classify(GROUPS, BODY,
            new JdkHttpExchange.WireResponse(404, contradictory, false,
                Optional.of("application/problem+json")));
        assertInstanceOf(InterServiceHttpFailure.Unavailable.class,
            invalidMembers.result().fold(value -> { throw new AssertionError(value); }, error -> error));
        assertEquals(AttemptOutcome.BreakerClass.FAILURE, invalidMembers.breaker());
        assertEquals(AttemptOutcome.RetryClass.NOT_RETRYABLE, invalidMembers.retry());

        AttemptOutcome<String> ambiguous = processor.classify(GROUPS, BODY,
            new JdkHttpExchange.WireResponse(404, denial, false, Optional.of("application/problem+json"), true));
        assertInstanceOf(InterServiceHttpFailure.Unavailable.class,
            ambiguous.result().fold(value -> { throw new AssertionError(value); }, error -> error));
        assertEquals(AttemptOutcome.BreakerClass.FAILURE, ambiguous.breaker());
        assertEquals(AttemptOutcome.RetryClass.NOT_RETRYABLE, ambiguous.retry());
    }

    @Test
    void preparationFailureDoesNotSendRetryOrOpenTheBreaker() {
        AtomicInteger sends = new AtomicInteger();
        AtomicInteger prepared = new AtomicInteger();
        RequestPreparation preparation = new RequestPreparation(unusedSigner(), ENDPOINT) {
            @Override
            String serviceToken() {
                return "token";
            }

            @Override
            HttpRequest httpRequest(PreparedCall<?> call, String serviceToken) {
                prepared.incrementAndGet();
                throw new IllegalArgumentException("invalid request");
            }
        };
        PreparedAttemptHandler attempts = preparedAttempt(preparation, countingExchange(sends));
        HttpDestination retrying = new HttpDestination(
            GROUPS, URI.create("https://groups.test"), "urn:sharewise:api:groups", false,
            DestinationResiliencePolicy.defaults().withRetryBackoff(Duration.ZERO));
        PreparedCall<String> call = new PreparedCall<>(retrying,
            InterServiceCall.replaySafePost("/v1/verify", Map.of("kind", "identity"), InterServiceCallAuth.SERVICE_ONLY),
            URI.create("https://groups.test/v1/verify"), Optional.of("{}".getBytes(StandardCharsets.UTF_8)),
            Optional.empty(), BODY);
        InterServiceHttpFailure.Unavailable unavailable = assertInstanceOf(InterServiceHttpFailure.Unavailable.class,
            new RetryHandler(retrying, attempts).dispatch(call)
                .fold(value -> { throw new AssertionError(value); }, error -> error));
        assertEquals("preparation", unavailable.reason());
        assertEquals(1, prepared.get());
        assertEquals(0, sends.get());

        CircuitBreakerConfig config = CircuitBreakerConfig.custom()
            .failureRateThreshold(50.0f)
            .slidingWindowSize(4)
            .minimumNumberOfCalls(4)
            .waitDurationInOpenState(Duration.ofSeconds(5))
            .permittedNumberOfCallsInHalfOpenState(1)
            .build();
        CircuitBreaker breaker = CircuitBreaker.of("local-prep", config);
        CircuitBreakerHandler handler = new CircuitBreakerHandler(GROUPS, breaker, attempts);
        for (int i = 0; i < 4; i++) {
            AttemptOutcome<String> recorded = handler.attempt(call);
            assertEquals(AttemptOutcome.BreakerClass.NEUTRAL, recorded.breaker());
            assertEquals(AttemptOutcome.RetryClass.NOT_RETRYABLE, recorded.retry());
        }
        assertEquals(0, sends.get());
        assertEquals(CircuitBreaker.State.CLOSED, breaker.getState());
    }

    @Test
    void closedDuringSendIsLocalAndChannelAbortStillRetries() throws Exception {
        AtomicInteger sends = new AtomicInteger();
        AtomicBoolean closed = new AtomicBoolean();
        HttpDestination retrying = new HttpDestination(
            GROUPS, URI.create("https://groups.test"), "urn:sharewise:api:groups", false,
            DestinationResiliencePolicy.defaults().withRetryBackoff(Duration.ZERO));
        PreparedCall<String> call = new PreparedCall<>(retrying,
            InterServiceCall.replaySafePost("/v1/verify", Map.of("kind", "identity"), InterServiceCallAuth.SERVICE_ONLY),
            URI.create("https://groups.test/v1/verify"), Optional.of("{}".getBytes(StandardCharsets.UTF_8)),
            Optional.empty(), BODY);
        JdkHttpExchange closing = countingExchange(sends, new IOException("closed"), closed);
        RetryHandler closedRetry = new RetryHandler(retrying, preparedAttempt(tokenPreparation(), closing, closed));
        InterServiceHttpFailure.Unavailable local = assertInstanceOf(InterServiceHttpFailure.Unavailable.class,
            closedRetry.dispatch(call).fold(value -> { throw new AssertionError(value); }, error -> error));
        assertEquals("local", local.reason());
        assertEquals(1, sends.get());

        sends.set(0);
        RetryHandler channel = new RetryHandler(retrying,
            preparedAttempt(tokenPreparation(), countingExchange(sends, new ClosedChannelException())));
        InterServiceHttpFailure.Unavailable aborted = assertInstanceOf(InterServiceHttpFailure.Unavailable.class,
            channel.dispatch(call).fold(value -> { throw new AssertionError(value); }, error -> error));
        assertEquals("transport", aborted.reason());
        assertEquals(2, sends.get());

        sends.set(0);
        RetryHandler transport = new RetryHandler(retrying,
            preparedAttempt(tokenPreparation(), countingExchange(sends, new ConnectException("refused"))));
        InterServiceHttpFailure.Unavailable refused = assertInstanceOf(InterServiceHttpFailure.Unavailable.class,
            transport.dispatch(call).fold(value -> { throw new AssertionError(value); }, error -> error));
        assertEquals("transport", refused.reason());
        assertEquals(2, sends.get());
    }

    @Test
    void signingFailureDoesNotSendRetryOrOpenTheBreaker() {
        AtomicInteger sends = new AtomicInteger();
        AtomicInteger signs = new AtomicInteger();
        RequestPreparation preparation = new RequestPreparation(unusedSigner(), ENDPOINT) {
            @Override
            String serviceToken() {
                signs.incrementAndGet();
                throw new IllegalStateException("JWT signing material is unavailable");
            }
        };
        PreparedAttemptHandler attempts = preparedAttempt(preparation, countingExchange(sends));
        HttpDestination retrying = new HttpDestination(
            GROUPS, URI.create("https://groups.test"), "urn:sharewise:api:groups", false,
            DestinationResiliencePolicy.defaults().withRetryBackoff(Duration.ZERO));
        PreparedCall<String> call = new PreparedCall<>(retrying,
            InterServiceCall.replaySafePost("/v1/verify", Map.of("kind", "identity"), InterServiceCallAuth.SERVICE_ONLY),
            URI.create("https://groups.test/v1/verify"), Optional.of("{}".getBytes(StandardCharsets.UTF_8)),
            Optional.empty(), BODY);
        InterServiceHttpFailure.Unavailable unavailable = assertInstanceOf(InterServiceHttpFailure.Unavailable.class,
            new RetryHandler(retrying, attempts).dispatch(call)
                .fold(value -> { throw new AssertionError(value); }, error -> error));
        assertEquals("signing", unavailable.reason());
        assertEquals(1, signs.get());
        assertEquals(0, sends.get());
        CircuitBreakerConfig config = CircuitBreakerConfig.custom()
            .failureRateThreshold(50.0f)
            .slidingWindowSize(4)
            .minimumNumberOfCalls(4)
            .waitDurationInOpenState(Duration.ofSeconds(5))
            .permittedNumberOfCallsInHalfOpenState(1)
            .build();
        CircuitBreaker breaker = CircuitBreaker.of("local-sign", config);
        CircuitBreakerHandler handler = new CircuitBreakerHandler(GROUPS, breaker, attempts);
        for (int i = 0; i < 4; i++) {
            assertEquals(AttemptOutcome.BreakerClass.NEUTRAL, handler.attempt(call).breaker());
        }
        assertEquals(CircuitBreaker.State.CLOSED, breaker.getState());
    }

    private record OkBody(String ok) {
    }

    private static void enterHalfOpen(CircuitBreaker breaker) {
        breaker.transitionToHalfOpenState();
        assertEquals(CircuitBreaker.State.HALF_OPEN, breaker.getState());
    }

    private static PreparedCall<String> prepared(InterServiceCall call) {
        return new PreparedCall<>(ENDPOINT, call, URI.create("https://groups.test" + call.path()),
            Optional.empty(), Optional.empty(), BODY);
    }

    private static <T> AttemptOutcome<T> retryable() {
        return new AttemptOutcome<>(
            Result.err(InterServiceHttpFailure.unavailable(GROUPS, "http_error", 503)),
            AttemptOutcome.BreakerClass.FAILURE,
            AttemptOutcome.RetryClass.RETRYABLE,
            false);
    }

    private static <T> AttemptOutcome<T> timeoutOutcome() {
        return new AttemptOutcome<>(
            Result.err(InterServiceHttpFailure.unavailable(GROUPS, "timeout")),
            AttemptOutcome.BreakerClass.FAILURE,
            AttemptOutcome.RetryClass.RETRYABLE,
            false);
    }

    @SuppressWarnings("unchecked")
    private static <T> AttemptOutcome<T> recovered() {
        return success("ok");
    }

    @SuppressWarnings("unchecked")
    private static <T> AttemptOutcome<T> success(String value) {
        return (AttemptOutcome<T>) new AttemptOutcome<String>(Result.ok(value), AttemptOutcome.BreakerClass.SUCCESS,
            AttemptOutcome.RetryClass.NOT_RETRYABLE, false);
    }

    private static PreparedAttemptHandler preparedAttempt(RequestPreparation preparation, JdkHttpExchange transport) {
        return preparedAttempt(preparation, transport, new AtomicBoolean());
    }

    private static PreparedAttemptHandler preparedAttempt(
            RequestPreparation preparation, JdkHttpExchange transport, AtomicBoolean closed) {
        return new PreparedAttemptHandler(ENDPOINT, preparation, transport, new ResponseProcessor(), closed);
    }

    private static RequestPreparation tokenPreparation() {
        return new RequestPreparation(unusedSigner(), ENDPOINT) {
            @Override
            String serviceToken() {
                return "token";
            }

            @Override
            HttpRequest httpRequest(PreparedCall<?> call, String serviceToken) {
                return HttpRequest.newBuilder(call.target()).GET().build();
            }
        };
    }

    private static JdkHttpExchange countingExchange(AtomicInteger sends) {
        return countingExchange(sends, new AssertionError("local preparation must not send"), null);
    }

    private static JdkHttpExchange countingExchange(AtomicInteger sends, Throwable failure) {
        return countingExchange(sends, failure, null);
    }

    private static final HttpClient STUB_HTTP = HttpClient.newBuilder().executor(Runnable::run).build();

    private static JdkHttpExchange countingExchange(AtomicInteger sends, Throwable failure, AtomicBoolean closed) {
        return new JdkHttpExchange(STUB_HTTP, Duration.ofSeconds(1)) {
            @Override
            WireResponse send(HttpRequest request) throws Exception {
                sends.incrementAndGet();
                if (closed != null) {
                    closed.set(true);
                }
                if (failure instanceof Error error) {
                    throw error;
                }
                if (failure instanceof Exception exception) {
                    throw exception;
                }
                throw new IllegalStateException(failure);
            }
        };
    }

    private static GuardRejection rejection(String code) {
        return new GuardRejection() {
            @Override
            public String code() {
                return code;
            }

            @Override
            public RuntimeException toException() {
                return new IllegalStateException(code);
            }
        };
    }

    private static ServiceAudienceSigner unusedSigner() {
        JwtSignatureService signatures = new JwtSignatureService() {
            @Override
            public String sign(String tokenType, JwtClaimsSet claims) {
                throw new IllegalStateException("unused");
            }

            @Override
            public Jwt verify(String token, String expectedType) {
                throw new IllegalStateException("unused");
            }
        };
        return new ServiceAudienceSigner(new ServiceIdentity("groups", "groups-main"), signatures, CLOCK);
    }
}

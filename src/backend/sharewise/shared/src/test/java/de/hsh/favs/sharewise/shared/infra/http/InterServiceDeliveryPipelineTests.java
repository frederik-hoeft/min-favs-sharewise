package de.hsh.favs.sharewise.shared.infra.http;

import static de.hsh.favs.sharewise.shared.infra.http.InterServiceHttpsFixture.FINANCE_AUDIENCE;
import static de.hsh.favs.sharewise.shared.infra.http.InterServiceHttpsFixture.FINANCE_DESTINATION;
import static de.hsh.favs.sharewise.shared.infra.http.InterServiceHttpsFixture.testResilience;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.nimbusds.jwt.SignedJWT;
import de.hsh.favs.sharewise.shared.infra.http.InterServiceHttpsFixture.Probe;
import de.hsh.favs.sharewise.shared.result.Result;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Service-delivery factory set: one attempt, no destination circuit breaker. */
class InterServiceDeliveryPipelineTests {
    private static final Duration STAGE = Duration.ofSeconds(5);

    @TempDir Path directory;
    private InterServiceHttpsFixture https;

    @BeforeEach
    void start() throws Exception {
        https = InterServiceHttpsFixture.start(directory);
    }

    @AfterEach
    void stop() {
        if (https != null) {
            https.close();
        }
    }

    @Test
    void serviceDeliveryVerifiesServiceJwtWithoutDelegation() throws Exception {
        try (InterServiceHttpClient client = https.deliveryClient(List.of())) {
            Result<Probe, InterServiceHttpFailure> first = client.execute(FINANCE_DESTINATION,
                InterServiceCall.get("/v1/verify"), Probe.class);
            assertEquals("true", first.fold(Probe::ok, failure -> { throw new AssertionError(failure); }));
            assertEquals("finance-messaging-gateway", https.admittedPrincipal.get());
            assertNull(https.delegated.get());
            assertEquals(FINANCE_AUDIENCE, SignedJWT.parse(https.authorization.get().substring("Bearer ".length()))
                .getJWTClaimsSet().getAudience().getFirst());
            String firstJti = https.verifiedServiceJwtId(https.authorization.get());
            Result<Probe, InterServiceHttpFailure> second = client.execute(FINANCE_DESTINATION,
                InterServiceCall.get("/v1/verify"), Probe.class);
            assertEquals("true", second.fold(Probe::ok, failure -> { throw new AssertionError(failure); }));
            assertNotEquals(firstJti, https.verifiedServiceJwtId(https.authorization.get()));
            assertEquals(2, https.hits.get());
            Result<Probe, InterServiceHttpFailure> delegated = client.execute(FINANCE_DESTINATION,
                InterServiceCall.delegatedGet("/v1/verify"), Probe.class);
            InterServiceHttpFailure.Unavailable forbidden = assertInstanceOf(
                InterServiceHttpFailure.Unavailable.class,
                delegated.fold(value -> { throw new AssertionError(value); }, error -> error));
            assertEquals("delegation_forbidden", forbidden.reason());
            assertEquals(2, https.hits.get());
        }
    }

    @Test
    void serviceDeliverySendsOnceOnRetryableFailure() {
        https.flakyRemaining.set(1);
        try (InterServiceHttpClient client = https.deliveryClient(List.of())) {
            Result<Probe, InterServiceHttpFailure> failed = client.execute(FINANCE_DESTINATION,
                InterServiceCall.get("/v1/flaky"), Probe.class);
            InterServiceHttpFailure.Unavailable unavailable = assertInstanceOf(
                InterServiceHttpFailure.Unavailable.class,
                failed.fold(value -> { throw new AssertionError(value); }, error -> error));
            assertEquals("http_error", unavailable.reason());
            assertEquals(1, https.hits.get());
        }
    }

    @Test
    void initialGuardRejectionDoesNotHitTheWire() {
        AtomicInteger checks = new AtomicInteger();
        PreExecutionGuard blocked = (destination, call) -> {
            checks.incrementAndGet();
            return Optional.of(rejection("blocked"));
        };
        try (InterServiceHttpClient client = https.deliveryClient(List.of(blocked))) {
            IllegalStateException thrown = assertThrows(IllegalStateException.class,
                () -> client.execute(FINANCE_DESTINATION, InterServiceCall.get("/v1/echo"), Probe.class));
            assertEquals("blocked", thrown.getMessage());
            assertEquals(0, https.hits.get());
            assertEquals(1, checks.get());
        }
    }

    @Test
    void successfulCallRunsBothGuardBoundariesOnce() {
        AtomicInteger checks = new AtomicInteger();
        PreExecutionGuard counting = (destination, call) -> {
            checks.incrementAndGet();
            return Optional.empty();
        };
        try (InterServiceHttpClient client = https.deliveryClient(List.of(counting))) {
            Result<Probe, InterServiceHttpFailure> ok = client.execute(FINANCE_DESTINATION,
                InterServiceCall.get("/v1/echo"), Probe.class);
            assertEquals("true", ok.fold(Probe::ok, failure -> { throw new AssertionError(failure); }));
            assertEquals(1, https.hits.get());
            assertEquals(2, checks.get());
        }
    }

    @Test
    void attemptGuardCanRejectAfterInitialCapture() {
        AtomicInteger checks = new AtomicInteger();
        PreExecutionGuard secondCall = (destination, call) -> {
            if (checks.incrementAndGet() > 1) {
                return Optional.of(rejection("blocked"));
            }
            return Optional.empty();
        };
        try (InterServiceHttpClient client = https.deliveryClient(List.of(secondCall))) {
            IllegalStateException blocked = assertThrows(IllegalStateException.class,
                () -> client.execute(FINANCE_DESTINATION, InterServiceCall.get("/v1/echo"), Probe.class));
            assertEquals("blocked", blocked.getMessage());
            assertEquals(0, https.hits.get());
            assertEquals(2, checks.get());
        }
    }

    @Test
    void preInterruptedCallerDoesNotHitTheWire() {
        try (InterServiceHttpClient client = https.deliveryClient(List.of())) {
            Thread.currentThread().interrupt();
            Result<Probe, InterServiceHttpFailure> interrupted =
                client.execute(FINANCE_DESTINATION, InterServiceCall.get("/v1/echo"), Probe.class);
            InterServiceHttpFailure.Unavailable unavailable = assertInstanceOf(
                InterServiceHttpFailure.Unavailable.class,
                interrupted.fold(value -> { throw new AssertionError(value); }, error -> error));
            assertEquals("interrupted", unavailable.reason());
            assertEquals(0, https.hits.get());
            assertTrue(Thread.currentThread().isInterrupted());
        } finally {
            Thread.interrupted();
        }
    }

    @Test
    void repeatedTransientFailuresDoNotOpenACircuit() {
        https.problemStatus.set(503);
        https.problemBody.set("{\"code\":\"unavailable\"}".getBytes(StandardCharsets.UTF_8));
        try (InterServiceHttpClient client = https.deliveryClient(List.of())) {
            for (int i = 0; i < 8; i++) {
                Result<Probe, InterServiceHttpFailure> failed = client.execute(FINANCE_DESTINATION,
                    InterServiceCall.get("/v1/problem"), Probe.class);
                InterServiceHttpFailure.Unavailable unavailable = assertInstanceOf(
                    InterServiceHttpFailure.Unavailable.class,
                    failed.fold(value -> { throw new AssertionError(value); }, error -> error));
                assertEquals("http_error", unavailable.reason());
                assertEquals(Optional.of(503), unavailable.status());
                assertEquals(Optional.of("unavailable"), unavailable.problemCode());
            }
            assertEquals(8, https.hits.get());
            Result<Probe, InterServiceHttpFailure> healthy = client.execute(FINANCE_DESTINATION,
                InterServiceCall.get("/v1/echo"), Probe.class);
            assertEquals("true", healthy.fold(Probe::ok, failure -> { throw new AssertionError(failure); }));
            assertEquals(9, https.hits.get());
        }
    }

    @Test
    void retryWithoutBreakerReplaysAClassifiedFailureWithFreshCredentials() {
        https.flakyRemaining.set(1);
        try (InterServiceHttpClient client = https.retryWithoutBreakerClient()) {
            Result<Probe, InterServiceHttpFailure> recovered = client.execute(
                InterServiceHttpsFixture.GROUPS,
                InterServiceCall.replaySafePost("/v1/flaky", Map.of("kind", "identity"), InterServiceCallAuth.SERVICE_ONLY),
                Probe.class);
            assertEquals("true", recovered.fold(Probe::ok, failure -> { throw new AssertionError(failure); }));
            assertEquals(2, https.hits.get());
            assertEquals(2, https.serviceTokens.size());
            assertTrue(https.serviceTokens.get(0).startsWith("Bearer "));
            assertTrue(https.serviceTokens.get(1).startsWith("Bearer "));
            assertNotEquals(https.verifiedServiceJwtId(https.serviceTokens.get(0)),
                https.verifiedServiceJwtId(https.serviceTokens.get(1)));
            https.problemStatus.set(503);
            https.problemBody.set("{\"code\":\"unavailable\"}".getBytes(StandardCharsets.UTF_8));
            for (int i = 0; i < 8; i++) {
                Result<Probe, InterServiceHttpFailure> failed = client.execute(InterServiceHttpsFixture.GROUPS,
                    InterServiceCall.get("/v1/problem"), Probe.class);
                assertEquals("http_error", reason(failed));
            }
            Result<Probe, InterServiceHttpFailure> healthy = client.execute(InterServiceHttpsFixture.GROUPS,
                InterServiceCall.get("/v1/echo"), Probe.class);
            assertEquals("true", healthy.fold(Probe::ok, failure -> { throw new AssertionError(failure); }));
        }
    }

    @Test
    void concurrentServiceDeliveryIsolatesFailureAndRecoversAfterCancellation() throws Exception {
        DestinationResiliencePolicy bounded = testResilience()
            .withBulkheadPermits(2)
            .withWorkers(4)
            .withRequestTimeout(Duration.ofSeconds(5));
        try (InterServiceHttpClient client = https.deliveryClient(bounded, List.of())) {
            AtomicReference<Result<Probe, InterServiceHttpFailure>> slowOutcome = new AtomicReference<>();
            CountDownLatch slowDone = new CountDownLatch(1);
            Thread slow = new Thread(() -> {
                try {
                    slowOutcome.set(client.execute(FINANCE_DESTINATION, InterServiceCall.get("/v1/slow"), Probe.class));
                } finally {
                    slowDone.countDown();
                }
            });
            AtomicReference<Result<Probe, InterServiceHttpFailure>> stalledOutcome = new AtomicReference<>();
            CountDownLatch stalledDone = new CountDownLatch(1);
            Thread stalled = new Thread(() -> {
                try {
                    stalledOutcome.set(client.execute(FINANCE_DESTINATION, InterServiceCall.get("/v1/stalled-body"),
                        Probe.class));
                } finally {
                    stalledDone.countDown();
                }
            });
            try {
                slow.start();
                assertTrue(https.slowStall.awaitHeaders(STAGE), "slow call never held a bulkhead permit");

                https.problemStatus.set(503);
                https.problemBody.set("{\"code\":\"unavailable\"}".getBytes(StandardCharsets.UTF_8));
                for (int i = 0; i < 8; i++) {
                    Result<Probe, InterServiceHttpFailure> failed = client.execute(FINANCE_DESTINATION,
                        InterServiceCall.get("/v1/problem"), Probe.class);
                    InterServiceHttpFailure.Unavailable unavailable = assertInstanceOf(
                        InterServiceHttpFailure.Unavailable.class,
                        failed.fold(value -> { throw new AssertionError(value); }, error -> error));
                    assertEquals("http_error", unavailable.reason());
                    assertEquals(Optional.of(503), unavailable.status());
                    assertEquals(Optional.of("unavailable"), unavailable.problemCode());
                }

                Result<Probe, InterServiceHttpFailure> healthy = client.execute(FINANCE_DESTINATION,
                    InterServiceCall.get("/v1/echo"), Probe.class);
                assertEquals("true", healthy.fold(Probe::ok, failure -> { throw new AssertionError(failure); }));

                https.flakyRemaining.set(1);
                stalled.start();
                assertTrue(https.bodyStall.awaitHeaders(STAGE), "second stalled call never occupied the bulkhead");
                Result<Probe, InterServiceHttpFailure> shed = client.execute(FINANCE_DESTINATION,
                    InterServiceCall.get("/v1/echo"), Probe.class);
                assertEquals("bulkhead", reason(shed));

                stalled.interrupt();
                assertTrue(stalledDone.await(STAGE.toMillis(), TimeUnit.MILLISECONDS));
                assertEquals("interrupted", reason(stalledOutcome.get()));
                https.bodyStall.release();

                Result<Probe, InterServiceHttpFailure> afterCancel = client.execute(FINANCE_DESTINATION,
                    InterServiceCall.get("/v1/echo"), Probe.class);
                assertEquals("true", afterCancel.fold(Probe::ok, failure -> { throw new AssertionError(failure); }));

                slow.interrupt();
                assertTrue(slowDone.await(STAGE.toMillis(), TimeUnit.MILLISECONDS));
                assertEquals("interrupted", reason(slowOutcome.get()));
                https.slowStall.release();

                Result<Probe, InterServiceHttpFailure> recovered = client.execute(FINANCE_DESTINATION,
                    InterServiceCall.get("/v1/echo"), Probe.class);
                assertEquals("true", recovered.fold(Probe::ok, failure -> { throw new AssertionError(failure); }));
            } finally {
                https.bodyStall.release();
                https.slowStall.release();
                stalled.interrupt();
                slow.interrupt();
                stalled.join(2_000);
                slow.join(2_000);
            }
        }
    }

    @Test
    void gatewayDeliveryRejectsHostnameMismatchAsTls() {
        try (InterServiceHttpClient mismatched = https.deliveryClient(
                URI.create("https://127.0.0.1:" + https.port()), testResilience(), List.of())) {
            int beforeTls = https.hits.get();
            Result<Probe, InterServiceHttpFailure> tls = mismatched.execute(FINANCE_DESTINATION,
                InterServiceCall.get("/v1/verify"), Probe.class);
            assertEquals("tls", reason(tls));
            assertEquals(beforeTls, https.hits.get());
        }
    }

    private static String reason(Result<Probe, InterServiceHttpFailure> result) {
        InterServiceHttpFailure.Unavailable unavailable = assertInstanceOf(
            InterServiceHttpFailure.Unavailable.class,
            result.fold(value -> { throw new AssertionError(value); }, failure -> failure));
        return unavailable.reason();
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
}

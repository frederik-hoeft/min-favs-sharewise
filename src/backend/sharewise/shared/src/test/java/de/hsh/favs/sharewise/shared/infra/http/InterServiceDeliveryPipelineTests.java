package de.hsh.favs.sharewise.shared.infra.http;

import static de.hsh.favs.sharewise.shared.infra.http.InterServiceHttpsFixture.GROUPS;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import de.hsh.favs.sharewise.shared.infra.http.InterServiceHttpsFixture.Probe;
import de.hsh.favs.sharewise.shared.result.Result;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Service-delivery factory set: one attempt, no destination circuit breaker. */
class InterServiceDeliveryPipelineTests {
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
    void serviceDeliveryVerifiesServiceJwtWithoutDelegation() {
        try (InterServiceHttpClient client = https.deliveryClient(List.of())) {
            Result<Probe, InterServiceHttpFailure> first = client.execute(GROUPS, InterServiceCall.get("/v1/verify"),
                Probe.class);
            assertEquals("true", first.fold(Probe::ok, failure -> { throw new AssertionError(failure); }));
            assertEquals("finance", https.admittedPrincipal.get());
            assertNull(https.delegated.get());
            String firstJti = https.verifiedServiceJwtId(https.authorization.get());
            Result<Probe, InterServiceHttpFailure> second = client.execute(GROUPS, InterServiceCall.get("/v1/verify"),
                Probe.class);
            assertEquals("true", second.fold(Probe::ok, failure -> { throw new AssertionError(failure); }));
            assertNotEquals(firstJti, https.verifiedServiceJwtId(https.authorization.get()));
            assertEquals(2, https.hits.get());
        }
    }

    @Test
    void serviceDeliverySendsOnceOnRetryableFailure() {
        https.flakyRemaining.set(1);
        try (InterServiceHttpClient client = https.deliveryClient(List.of())) {
            Result<Probe, InterServiceHttpFailure> failed = client.execute(GROUPS, InterServiceCall.get("/v1/flaky"),
                Probe.class);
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
                () -> client.execute(GROUPS, InterServiceCall.get("/v1/echo"), Probe.class));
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
            Result<Probe, InterServiceHttpFailure> ok = client.execute(GROUPS, InterServiceCall.get("/v1/echo"),
                Probe.class);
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
                () -> client.execute(GROUPS, InterServiceCall.get("/v1/echo"), Probe.class));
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
                client.execute(GROUPS, InterServiceCall.get("/v1/echo"), Probe.class);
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
                Result<Probe, InterServiceHttpFailure> failed = client.execute(GROUPS,
                    InterServiceCall.get("/v1/problem"), Probe.class);
                InterServiceHttpFailure.Unavailable unavailable = assertInstanceOf(
                    InterServiceHttpFailure.Unavailable.class,
                    failed.fold(value -> { throw new AssertionError(value); }, error -> error));
                assertEquals("http_error", unavailable.reason());
                assertEquals(Optional.of(503), unavailable.status());
                assertEquals(Optional.of("unavailable"), unavailable.problemCode());
            }
            assertEquals(8, https.hits.get());
            Result<Probe, InterServiceHttpFailure> healthy = client.execute(GROUPS, InterServiceCall.get("/v1/echo"),
                Probe.class);
            assertEquals("true", healthy.fold(Probe::ok, failure -> { throw new AssertionError(failure); }));
            assertEquals(9, https.hits.get());
        }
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

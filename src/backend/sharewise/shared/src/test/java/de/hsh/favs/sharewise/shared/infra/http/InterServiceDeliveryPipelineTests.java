package de.hsh.favs.sharewise.shared.infra.http;

import static de.hsh.favs.sharewise.shared.infra.http.InterServiceHttpsFixture.GROUPS;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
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
    void serviceDeliverySendsOnceAndRunsAttemptGuards() {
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
            assertTrue(https.delegated.get() == null || https.delegated.get().isBlank());
        }
    }

    @Test
    void serviceDeliveryGuardRejectionDoesNotHitTheWire() {
        PreExecutionGuard blocked = (destination, call) -> Optional.of(new GuardRejection() {
            @Override
            public String code() {
                return "blocked";
            }

            @Override
            public RuntimeException toException() {
                return new IllegalStateException("blocked");
            }
        });
        try (InterServiceHttpClient client = https.deliveryClient(List.of(blocked))) {
            assertThrows(IllegalStateException.class,
                () -> client.execute(GROUPS, InterServiceCall.get("/v1/echo"), Probe.class));
            assertEquals(0, https.hits.get());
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
            }
            Result<Probe, InterServiceHttpFailure> healthy = client.execute(GROUPS, InterServiceCall.get("/v1/echo"),
                Probe.class);
            assertEquals("true", healthy.fold(Probe::ok, failure -> { throw new AssertionError(failure); }));
        }
    }
}

package de.hsh.favs.sharewise.shared.infra.http;

import static de.hsh.favs.sharewise.shared.infra.http.InterServiceHttpsFixture.CLOCK;
import static de.hsh.favs.sharewise.shared.infra.http.InterServiceHttpsFixture.FINANCE;
import static de.hsh.favs.sharewise.shared.infra.http.InterServiceHttpsFixture.GROUPS;
import static de.hsh.favs.sharewise.shared.infra.http.InterServiceHttpsFixture.provider;
import static de.hsh.favs.sharewise.shared.infra.http.InterServiceHttpsFixture.transportRetryPolicy;
import static de.hsh.favs.sharewise.shared.infra.http.InterServiceHttpsFixture.transportTimeoutPolicy;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import de.hsh.favs.sharewise.shared.infra.http.InterServiceHttpsFixture.Probe;
import de.hsh.favs.sharewise.shared.infra.security.JwtSignerPolicy;
import de.hsh.favs.sharewise.shared.result.Result;
import java.net.URI;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

/**
 * Real HTTPS timeout, cancellation and overflow at the transport boundary.
 *
 * <p>Retry eligibility, breaker accounting and uncertain-call policy live in
 * {@code DispatchHandlerTests}. These tests warm a keep-alive connection, then
 * stall until the test releases the peer.
 */
class InterServiceTimeoutTests {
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
    void chunkedOversizedErrorIsHttpErrorWithPreservedStatusAndNoRetry() {
        InterServiceHttpClient client = warmed(transportRetryPolicy());
        Result<Probe, InterServiceHttpFailure> oversize = client.execute(GROUPS, InterServiceCall.get("/v1/chunked-error"),
            Probe.class);
        InterServiceHttpFailure.Unavailable failure = assertInstanceOf(InterServiceHttpFailure.Unavailable.class,
            oversize.fold(value -> { throw new AssertionError(value); }, err -> err));
        assertEquals("http_error", failure.reason());
        assertEquals(Optional.of(403), failure.status());
        assertEquals(1, https.hits.get());
    }

    @Test
    void heldBodyAfterHeadersTimesOut() throws Exception {
        https.flakyRemaining.set(1);
        InterServiceHttpClient client = warmed(transportTimeoutPolicy());
        Result<Probe, InterServiceHttpFailure> timedOut = executeUntilDone(
            () -> client.execute(GROUPS, InterServiceCall.get("/v1/stalled-body"), Probe.class),
            () -> https.bodyStall.awaitHeaders(STAGE));
        assertEquals("timeout", reason(timedOut));
        assertEquals(1, https.hits.get());
        https.bodyStall.release();
        assertTrue(https.bodyStall.awaitFinished(STAGE));
    }

    @Test
    void replaySafeTimeoutRetriesOnAWarmedConnection() throws Exception {
        https.flakyRemaining.set(1);
        InterServiceHttpClient client = warmed(transportRetryPolicy());
        Result<Probe, InterServiceHttpFailure> recovered = executeUntilDone(
            () -> client.execute(GROUPS, InterServiceCall.get("/v1/stalled-body"), Probe.class),
            () -> https.bodyStall.awaitHeaders(STAGE));
        assertEquals("true", recovered.fold(Probe::ok, failure -> { throw new AssertionError(failure); }));
        assertEquals(2, https.hits.get());
        https.bodyStall.release();
        assertTrue(https.bodyStall.awaitFinished(STAGE));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("templates")
    void timeoutAbortsAStalledChunkedBody(String name, MiddlewareRegistrations registrations) throws Exception {
        Objects.requireNonNull(name, "name");
        InterServiceHttpClient client = warmed(transportTimeoutPolicy().withBulkheadPermits(1), registrations);
        Result<Probe, InterServiceHttpFailure> timedOut = executeUntilDone(
            () -> client.execute(GROUPS, InterServiceCall.get("/v1/stalled-chunk"), Probe.class),
            () -> https.chunkStall.awaitBodyStarted(STAGE));
        assertEquals("timeout", reason(timedOut));
        assertEquals(1, https.hits.get());
        assertTrue(https.chunkStall.awaitAborted(STAGE), "timeout did not abort the peer write");
        Result<Probe, InterServiceHttpFailure> recovered = client.execute(GROUPS, InterServiceCall.get("/v1/echo"),
            Probe.class);
        assertEquals("true", recovered.fold(Probe::ok, failure -> { throw new AssertionError(failure); }));
        https.chunkStall.release();
        assertTrue(https.chunkStall.awaitFinished(STAGE));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("templates")
    void interruptAbortsAStalledChunkedBody(String name, MiddlewareRegistrations registrations) throws Exception {
        Objects.requireNonNull(name, "name");
        InterServiceHttpClient client = warmed(transportTimeoutPolicy()
            .withRequestTimeout(Duration.ofSeconds(30))
            .withBulkheadPermits(1), registrations);
        AtomicReference<Result<Probe, InterServiceHttpFailure>> outcome = new AtomicReference<>();
        CountDownLatch done = new CountDownLatch(1);
        Thread worker = new Thread(() -> {
            try {
                outcome.set(client.execute(GROUPS, InterServiceCall.get("/v1/stalled-chunk"), Probe.class));
            } finally {
                done.countDown();
            }
        });
        try {
            worker.start();
            assertTrue(https.chunkStall.awaitBodyStarted(STAGE), "chunk body never started");
            assertEquals(1, https.hits.get());
            worker.interrupt();
            assertTrue(done.await(STAGE.toMillis(), TimeUnit.MILLISECONDS));
            assertEquals("interrupted", reason(outcome.get()));
            assertEquals(1, https.hits.get());
            assertTrue(worker.isInterrupted());
            assertTrue(https.chunkStall.awaitAborted(STAGE), "interrupt did not abort the peer write");
            Result<Probe, InterServiceHttpFailure> recovered = client.execute(GROUPS, InterServiceCall.get("/v1/echo"),
                Probe.class);
            assertEquals("true", recovered.fold(Probe::ok, failure -> { throw new AssertionError(failure); }));
            https.chunkStall.release();
            assertTrue(https.chunkStall.awaitFinished(STAGE));
        } finally {
            https.chunkStall.release();
            worker.interrupt();
            worker.join(2_000);
        }
    }

    @Test
    void preInterruptedCallDoesNotHitTheWire() {
        InterServiceHttpClient client = warmed(transportTimeoutPolicy());
        Thread.currentThread().interrupt();
        try {
            Result<Probe, InterServiceHttpFailure> interrupted =
                client.execute(GROUPS, InterServiceCall.get("/v1/verify"), Probe.class);
            assertEquals("interrupted", reason(interrupted));
            assertEquals(0, https.hits.get());
            assertTrue(Thread.currentThread().isInterrupted());
        } finally {
            Thread.interrupted();
        }
    }

    static Stream<Arguments> templates() {
        return Stream.of(
            Arguments.of("authority", HttpMiddlewareTemplates.authority()),
            Arguments.of("delivery", HttpMiddlewareTemplates.delivery()));
    }

    private InterServiceHttpClient warmed(DestinationResiliencePolicy policy) {
        return warmed(policy, HttpMiddlewareTemplates.authority());
    }

    private InterServiceHttpClient warmed(DestinationResiliencePolicy policy, MiddlewareRegistrations registrations) {
        InterServiceHttpClient client = https.register(InterServiceHttpClients.create(
            List.of(destination(policy)), FINANCE,
            https.serviceLeaf.signing(https.credentialCa.trust(JwtSignerPolicy.service(FINANCE.principal())), CLOCK),
            https.trustFile, provider(() -> Optional::empty), CLOCK, List.of(), registrations));
        Result<Probe, InterServiceHttpFailure> warm = client.execute(GROUPS, InterServiceCall.get("/v1/verify"),
            Probe.class);
        assertEquals("true", warm.fold(Probe::ok, failure -> { throw new AssertionError(failure); }));
        https.hits.set(0);
        return client;
    }

    private HttpDestination destination(DestinationResiliencePolicy policy) {
        return new HttpDestination(GROUPS, URI.create("https://localhost:" + https.port()),
            "urn:sharewise:api:groups", false, policy);
    }

    private static Result<Probe, InterServiceHttpFailure> executeUntilDone(
            Supplier<Result<Probe, InterServiceHttpFailure>> call, Await stage) throws Exception {
        AtomicReference<Result<Probe, InterServiceHttpFailure>> outcome = new AtomicReference<>();
        CountDownLatch done = new CountDownLatch(1);
        Thread worker = new Thread(() -> {
            try {
                outcome.set(call.get());
            } finally {
                done.countDown();
            }
        });
        worker.start();
        try {
            assertTrue(stage.await(), "peer never reached the stalled stage");
            assertTrue(done.await(STAGE.toMillis(), TimeUnit.MILLISECONDS), "timed-out call did not complete");
            return outcome.get();
        } finally {
            worker.interrupt();
            worker.join(2_000);
        }
    }

    private static String reason(Result<Probe, InterServiceHttpFailure> result) {
        InterServiceHttpFailure.Unavailable unavailable = assertInstanceOf(
            InterServiceHttpFailure.Unavailable.class,
            result.fold(value -> { throw new AssertionError(value); }, failure -> failure));
        return unavailable.reason();
    }

    @FunctionalInterface
    private interface Await {
        boolean await() throws InterruptedException;
    }
}

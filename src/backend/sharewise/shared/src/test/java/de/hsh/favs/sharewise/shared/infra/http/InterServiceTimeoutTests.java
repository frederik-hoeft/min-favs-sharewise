package de.hsh.favs.sharewise.shared.infra.http;

import static de.hsh.favs.sharewise.shared.infra.http.InterServiceHttpsFixture.CLOCK;
import static de.hsh.favs.sharewise.shared.infra.http.InterServiceHttpsFixture.FINANCE;
import static de.hsh.favs.sharewise.shared.infra.http.InterServiceHttpsFixture.GROUPS;
import static de.hsh.favs.sharewise.shared.infra.http.InterServiceHttpsFixture.provider;
import static de.hsh.favs.sharewise.shared.infra.http.InterServiceHttpsFixture.testResilience;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import de.hsh.favs.sharewise.shared.infra.http.InterServiceHttpsFixture.Probe;
import de.hsh.favs.sharewise.shared.infra.security.JwtSignerPolicy;
import de.hsh.favs.sharewise.shared.infra.security.JwtSignatureService;
import de.hsh.favs.sharewise.shared.result.Result;
import java.net.URI;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.http.HttpMethod;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtClaimsSet;

/** Request timeout, stall cancel, interrupt and oversized chunked classification. */
class InterServiceTimeoutTests {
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
    void chunkedOversizedErrorIsHttpErrorWithPreservedStatusAndNoRetry() throws Exception {
        InterServiceHttpClient client = https.client(false, Optional::empty);
        Result<Probe, InterServiceHttpFailure> oversize = client.execute(GROUPS, InterServiceCall.get("/v1/chunked-error"),
            Probe.class);
        InterServiceHttpFailure.Unavailable failure = assertInstanceOf(InterServiceHttpFailure.Unavailable.class,
            oversize.fold(value -> { throw new AssertionError(value); }, err -> err));
        assertEquals("http_error", failure.reason());
        assertEquals(Optional.of(403), failure.status());
        assertEquals(1, https.hits.get());
    }

    @Test
    void uncertainTimeoutDoesNotRetry() {
        HttpDestination endpoint = new HttpDestination(GROUPS, URI.create("https://localhost:" + https.port()),
            "urn:sharewise:api:groups", false, testResilience().withRequestTimeout(Duration.ofMillis(200)));
        InterServiceHttpClient client = https.register(InterServiceHttpClients.create(List.of(endpoint), FINANCE,
            https.serviceLeaf.signing(https.credentialCa.trust(JwtSignerPolicy.service(FINANCE.principal())), CLOCK),
            https.trustFile, provider(() -> Optional::empty), CLOCK));
        https.hits.set(0);
        Result<Probe, InterServiceHttpFailure> timedOut = client.execute(GROUPS,
            InterServiceCall.uncertain(HttpMethod.POST, "/v1/slow"), Probe.class);
        InterServiceHttpFailure.Unavailable unavailable = assertInstanceOf(InterServiceHttpFailure.Unavailable.class,
            timedOut.fold(value -> { throw new AssertionError(value); }, err -> err));
        assertEquals("timeout", unavailable.reason());
        assertEquals(1, https.hits.get());
    }

    @Test
    void timeoutThenSuccessfulRetryOpensTheBreaker() {
        https.flakyRemaining.set(1);
        HttpDestination endpoint = new HttpDestination(GROUPS, URI.create("https://localhost:" + https.port()),
            "urn:sharewise:api:groups", false, DestinationResiliencePolicy.defaults()
                .withRequestTimeout(Duration.ofMillis(200))
                .withMaxRetries(1)
                .withRetryBackoff(Duration.ZERO)
                .withBreaker(2, 2, 50.0f));
        InterServiceHttpClient client = https.register(InterServiceHttpClients.create(List.of(endpoint), FINANCE,
            https.serviceLeaf.signing(https.credentialCa.trust(JwtSignerPolicy.service(FINANCE.principal())), CLOCK),
            https.trustFile, provider(() -> Optional::empty), CLOCK));
        https.hits.set(0);
        Result<Probe, InterServiceHttpFailure> recovered = client.execute(GROUPS, InterServiceCall.get("/v1/slow-body"),
            Probe.class);
        assertEquals("true", recovered.fold(Probe::ok, failure -> { throw new AssertionError(failure); }));
        assertEquals(2, https.hits.get());
        Result<Probe, InterServiceHttpFailure> open = client.execute(GROUPS, InterServiceCall.get("/v1/verify"),
            Probe.class);
        assertEquals("circuit_open", ((InterServiceHttpFailure.Unavailable) open.fold(value -> {
            throw new AssertionError(value);
        }, failure -> failure)).reason());
        assertEquals(2, https.hits.get());
    }

    @Test
    void lateBodyAfterHeadersTimesOutAndReplaySafeRetryGetsAFreshAttempt() {
        https.bodyStallMillis.set(625);
        https.flakyRemaining.set(1);
        HttpDestination endpoint = new HttpDestination(GROUPS, URI.create("https://localhost:" + https.port()),
            "urn:sharewise:api:groups", false, DestinationResiliencePolicy.defaults()
                .withRequestTimeout(Duration.ofMillis(500))
                .withMaxRetries(1)
                .withRetryBackoff(Duration.ZERO)
                .withBreaker(2, 2, 50.0f));
        InterServiceHttpClient client = https.register(InterServiceHttpClients.create(List.of(endpoint), FINANCE,
            https.serviceLeaf.signing(https.credentialCa.trust(JwtSignerPolicy.service(FINANCE.principal())), CLOCK),
            https.trustFile, provider(() -> Optional::empty), CLOCK));
        https.hits.set(0);
        Result<Probe, InterServiceHttpFailure> recovered = client.execute(GROUPS, InterServiceCall.get("/v1/slow-body"),
            Probe.class);
        assertEquals("true", recovered.fold(Probe::ok, failure -> { throw new AssertionError(failure); }));
        assertEquals(2, https.hits.get());
        Result<Probe, InterServiceHttpFailure> open = client.execute(GROUPS, InterServiceCall.get("/v1/verify"),
            Probe.class);
        assertEquals("circuit_open", ((InterServiceHttpFailure.Unavailable) open.fold(value -> {
            throw new AssertionError(value);
        }, failure -> failure)).reason());
        assertEquals(2, https.hits.get());
    }

    @Test
    void stalledBodyTimesOutAndReplaySafeRetryGetsAFreshAttempt() {
        https.flakyRemaining.set(1);
        HttpDestination endpoint = new HttpDestination(GROUPS, URI.create("https://localhost:" + https.port()),
            "urn:sharewise:api:groups", false, testResilience().withRequestTimeout(Duration.ofMillis(200)));
        InterServiceHttpClient client = https.register(InterServiceHttpClients.create(List.of(endpoint), FINANCE,
            https.serviceLeaf.signing(https.credentialCa.trust(JwtSignerPolicy.service(FINANCE.principal())), CLOCK),
            https.trustFile, provider(() -> Optional::empty), CLOCK));
        https.hits.set(0);
        Result<Probe, InterServiceHttpFailure> recovered = client.execute(GROUPS, InterServiceCall.get("/v1/slow-body"),
            Probe.class);
        assertEquals("true", recovered.fold(Probe::ok, failure -> { throw new AssertionError(failure); }));
        assertEquals(2, https.hits.get());
    }

    @Test
    void stalledBodyTimeoutIsRecordedAsBreakerFailure() throws Exception {
        HttpDestination endpoint = new HttpDestination(GROUPS, URI.create("https://localhost:" + https.port()),
            "urn:sharewise:api:groups", false, testResilience().withRequestTimeout(Duration.ofMillis(200))
                .withMaxRetries(0));
        InterServiceHttpClient client = https.register(InterServiceHttpClients.create(List.of(endpoint), FINANCE,
            https.serviceLeaf.signing(https.credentialCa.trust(JwtSignerPolicy.service(FINANCE.principal())), CLOCK),
            https.trustFile, provider(() -> Optional::empty), CLOCK));
        https.hits.set(0);
        https.flakyRemaining.set(100);
        for (int i = 0; i < 4; i++) {
            Result<Probe, InterServiceHttpFailure> timedOut = client.execute(GROUPS,
                InterServiceCall.get("/v1/slow-body"), Probe.class);
            assertEquals("timeout", ((InterServiceHttpFailure.Unavailable) timedOut.fold(value -> {
                throw new AssertionError(value);
            }, failure -> failure)).reason());
        }
        int openedHits = https.hits.get();
        Result<Probe, InterServiceHttpFailure> open = client.execute(GROUPS, InterServiceCall.get("/v1/verify"),
            Probe.class);
        assertEquals("circuit_open", ((InterServiceHttpFailure.Unavailable) open.fold(value -> {
            throw new AssertionError(value);
        }, failure -> failure)).reason());
        assertEquals(openedHits, https.hits.get());
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(3);
        while (https.stalledFinished.get() < 4 && System.nanoTime() < deadline) {
            Thread.sleep(10);
        }
        assertEquals(4, https.stalledFinished.get());
    }

    @Test
    void timeoutCancelsAStalledChunkedBody() throws Exception {
        HttpDestination endpoint = new HttpDestination(GROUPS, URI.create("https://localhost:" + https.port()),
            "urn:sharewise:api:groups", false, testResilience().withRequestTimeout(Duration.ofSeconds(1))
                .withMaxRetries(0));
        InterServiceHttpClient client = https.register(InterServiceHttpClients.create(List.of(endpoint), FINANCE,
            https.serviceLeaf.signing(https.credentialCa.trust(JwtSignerPolicy.service(FINANCE.principal())), CLOCK),
            https.trustFile, provider(() -> Optional::empty), CLOCK));
        AtomicReference<Result<Probe, InterServiceHttpFailure>> outcome = new AtomicReference<>();
        CountDownLatch done = new CountDownLatch(1);
        Thread worker = new Thread(() -> {
            try {
                outcome.set(client.execute(GROUPS, InterServiceCall.get("/v1/slow-stream"), Probe.class));
            } finally {
                done.countDown();
            }
        });
        try {
            worker.start();
            assertTrue(https.streamWriting.await(2, TimeUnit.SECONDS), "stream never started writing");
            assertTrue(done.await(3, TimeUnit.SECONDS), "timed-out call did not complete");
            Result<Probe, InterServiceHttpFailure> timedOut = outcome.get();
            assertEquals("timeout", ((InterServiceHttpFailure.Unavailable) timedOut.fold(value -> {
                throw new AssertionError(value);
            }, failure -> failure)).reason());
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(2);
            while (https.streamFinished.get() < 1 && System.nanoTime() < deadline) {
                Thread.sleep(10);
            }
            assertEquals(1, https.streamFinished.get());
            assertTrue(https.streamAborted.get(), "timeout did not abort the peer write");
        } finally {
            worker.interrupt();
            worker.join(2_000);
        }
    }

    @Test
    void slowSigningIsExcludedFromRequestTimeout() {
        JwtSignatureService signatures = https.serviceLeaf.signing(
            https.credentialCa.trust(JwtSignerPolicy.service(FINANCE.principal())), CLOCK);
        JwtSignatureService delayed = new JwtSignatureService() {
            @Override
            public String sign(String tokenType, JwtClaimsSet claims) {
                try {
                    Thread.sleep(400);
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    throw new IllegalStateException(interrupted);
                }
                return signatures.sign(tokenType, claims);
            }

            @Override
            public Jwt verify(String token, String expectedType) {
                return signatures.verify(token, expectedType);
            }
        };
        HttpDestination endpoint = new HttpDestination(GROUPS, URI.create("https://localhost:" + https.port()),
            "urn:sharewise:api:groups", false, testResilience().withRequestTimeout(Duration.ofMillis(200)));
        InterServiceHttpClient client = https.register(InterServiceHttpClients.create(List.of(endpoint), FINANCE,
            delayed, https.trustFile, provider(() -> Optional::empty), CLOCK));
        Result<Probe, InterServiceHttpFailure> ok = client.execute(GROUPS, InterServiceCall.get("/v1/verify"),
            Probe.class);
        assertEquals("true", ok.fold(Probe::ok, failure -> { throw new AssertionError(failure); }));
    }

    @Test
    void interruptCancelsTheExchangeWithoutRetry() throws Exception {
        HttpDestination endpoint = new HttpDestination(GROUPS, URI.create("https://localhost:" + https.port()),
            "urn:sharewise:api:groups", false, testResilience().withRequestTimeout(Duration.ofSeconds(5)));
        InterServiceHttpClient client = https.register(InterServiceHttpClients.create(List.of(endpoint), FINANCE,
            https.serviceLeaf.signing(https.credentialCa.trust(JwtSignerPolicy.service(FINANCE.principal())), CLOCK),
            https.trustFile, provider(() -> Optional::empty), CLOCK));
        https.hits.set(0);
        AtomicReference<Result<Probe, InterServiceHttpFailure>> outcome = new AtomicReference<>();
        CountDownLatch done = new CountDownLatch(1);
        Thread worker = new Thread(() -> {
            try {
                outcome.set(client.execute(GROUPS, InterServiceCall.get("/v1/slow-stream"), Probe.class));
            } finally {
                done.countDown();
            }
        });
        try {
            worker.start();
            assertTrue(https.streamWriting.await(2, TimeUnit.SECONDS), "stream never started writing");
            assertEquals(1, https.hits.get());
            worker.interrupt();
            assertTrue(done.await(2, TimeUnit.SECONDS));
            InterServiceHttpFailure.Unavailable unavailable = assertInstanceOf(InterServiceHttpFailure.Unavailable.class,
                outcome.get().fold(value -> { throw new AssertionError(value); }, failure -> failure));
            assertEquals("interrupted", unavailable.reason());
            assertEquals(1, https.hits.get());
            assertTrue(worker.isInterrupted());
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(2);
            while (https.streamFinished.get() < 1 && System.nanoTime() < deadline) {
                Thread.sleep(10);
            }
            assertEquals(1, https.streamFinished.get());
            assertTrue(https.streamAborted.get(), "interrupt did not abort the peer write");
        } finally {
            worker.interrupt();
            worker.join(2_000);
        }
    }

    @Test
    void preInterruptedCallDoesNotHitTheWire() {
        InterServiceHttpClient client = https.client(false, Optional::empty);
        https.hits.set(0);
        Thread.currentThread().interrupt();
        try {
            Result<Probe, InterServiceHttpFailure> interrupted =
                client.execute(GROUPS, InterServiceCall.get("/v1/verify"), Probe.class);
            InterServiceHttpFailure.Unavailable unavailable = assertInstanceOf(
                InterServiceHttpFailure.Unavailable.class,
                interrupted.fold(value -> { throw new AssertionError(value); }, failure -> failure));
            assertEquals("interrupted", unavailable.reason());
            assertEquals(0, https.hits.get());
            assertTrue(Thread.currentThread().isInterrupted());
        } finally {
            Thread.interrupted();
        }
    }
}

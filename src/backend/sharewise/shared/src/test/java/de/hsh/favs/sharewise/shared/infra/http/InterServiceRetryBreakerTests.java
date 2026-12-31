package de.hsh.favs.sharewise.shared.infra.http;

import static de.hsh.favs.sharewise.shared.infra.http.InterServiceHttpsFixture.CLOCK;
import static de.hsh.favs.sharewise.shared.infra.http.InterServiceHttpsFixture.FINANCE;
import static de.hsh.favs.sharewise.shared.infra.http.InterServiceHttpsFixture.GROUPS;
import static de.hsh.favs.sharewise.shared.infra.http.InterServiceHttpsFixture.provider;
import static de.hsh.favs.sharewise.shared.infra.http.InterServiceHttpsFixture.testResilience;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import de.hsh.favs.sharewise.shared.infra.http.InterServiceHttpsFixture.Probe;
import de.hsh.favs.sharewise.shared.infra.security.JwtSignerPolicy;
import de.hsh.favs.sharewise.shared.result.Result;
import java.net.URI;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.LockSupport;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.http.HttpMethod;

/** Replay-safe retry, transport classification and circuit-breaker recovery. */
class InterServiceRetryBreakerTests {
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
    void replaySafePostRetriesTransientFailure() {
        https.flakyRemaining.set(1);
        try (InterServiceHttpClient client = https.client(false, Optional::empty)) {
            Result<Probe, InterServiceHttpFailure> recovered = client.execute(GROUPS,
                InterServiceCall.replaySafePost("/v1/flaky", Map.of("kind", "identity"), InterServiceCallAuth.SERVICE_ONLY),
                Probe.class);
            assertEquals("true", recovered.fold(Probe::ok, failure -> { throw new AssertionError(failure); }));
            assertEquals(2, https.hits.get());
            assertEquals(2, https.serviceTokens.size());
            assertTrue(https.serviceTokens.get(0).startsWith("Bearer "));
            assertTrue(https.serviceTokens.get(1).startsWith("Bearer "));
            assertNotEquals(https.verifiedServiceJwtId(https.serviceTokens.get(0)),
                https.verifiedServiceJwtId(https.serviceTokens.get(1)));
        }
    }

    @Test
    void replaySafeGetRetriesTransientFailureAndUncertainCallsDoNot() {
        https.flakyRemaining.set(1);
        InterServiceHttpClient client = https.client(false, Optional::empty);
        Result<Probe, InterServiceHttpFailure> recovered = client.execute(GROUPS, InterServiceCall.get("/v1/flaky"),
            Probe.class);
        assertEquals("true", recovered.fold(Probe::ok, failure -> { throw new AssertionError(failure); }));
        assertEquals(2, https.hits.get());
        https.hits.set(0);
        https.flakyRemaining.set(1);
        Result<Probe, InterServiceHttpFailure> write = client.execute(GROUPS,
            InterServiceCall.uncertain(HttpMethod.POST, "/v1/flaky"), Probe.class);
        assertInstanceOf(InterServiceHttpFailure.Unavailable.class,
            write.fold(value -> { throw new AssertionError(value); }, failure -> failure));
        assertEquals(1, https.hits.get());
    }

    @Test
    void authorityTemplateChoosesRetryOrOncePerDestination() {
        URI base = URI.create("https://localhost:" + https.port());
        DestinationId iam = new DestinationId("iam");
        HttpDestination retrying = new HttpDestination(GROUPS, base, "urn:sharewise:api:groups", false, testResilience());
        HttpDestination once = new HttpDestination(iam, base, "urn:sharewise:api:groups", false,
            testResilience().withMaxRetries(0));
        InterServiceClientName clientName = InterServiceClientName.of("authority");
        InterServiceClientDefinition definition = new InterServiceClientDefinition(
            clientName,
            List.of(retrying, once),
            FINANCE,
            https.trustFile,
            CLOCK,
            List.of());
        InterServiceHttpClient client = https.register(InterServiceHttpClients.create(
            definition,
            https.serviceLeaf.signing(https.credentialCa.trust(JwtSignerPolicy.service(FINANCE.principal())), CLOCK),
            provider(() -> Optional::empty),
            HttpMiddlewareTemplates.authority(clientName)));
        https.flakyRemaining.set(1);
        Result<Probe, InterServiceHttpFailure> recovered = client.execute(GROUPS, InterServiceCall.get("/v1/flaky"),
            Probe.class);
        assertEquals("true", recovered.fold(Probe::ok, failure -> { throw new AssertionError(failure); }));
        assertEquals(2, https.hits.get());
        https.hits.set(0);
        https.flakyRemaining.set(1);
        Result<Probe, InterServiceHttpFailure> single = client.execute(iam, InterServiceCall.get("/v1/flaky"),
            Probe.class);
        InterServiceHttpFailure.Unavailable unavailable = assertInstanceOf(
            InterServiceHttpFailure.Unavailable.class,
            single.fold(value -> { throw new AssertionError(value); }, failure -> failure));
        assertEquals("http_error", unavailable.reason());
        assertEquals(1, https.hits.get());
    }

    @Test
    void rateLimitIsUnavailableAndHostnameMismatchIsTls() {
        https.status.set(429);
        InterServiceHttpClient client = https.client(false, Optional::empty);
        Result<Probe, InterServiceHttpFailure> limited = client.execute(GROUPS, InterServiceCall.get("/v1/verify"),
            Probe.class);
        assertInstanceOf(InterServiceHttpFailure.Unavailable.class,
            limited.fold(value -> { throw new AssertionError(value); }, failure -> failure));
        HttpDestination loopback = new HttpDestination(GROUPS,
            URI.create("https://127.0.0.1:" + https.port()), "urn:sharewise:api:groups",
            false, testResilience());
        InterServiceHttpClient mismatched = https.register(InterServiceHttpClients.create(List.of(loopback), FINANCE,
            https.serviceLeaf.signing(https.credentialCa.trust(JwtSignerPolicy.service(FINANCE.principal())), CLOCK),
            https.trustFile, provider(() -> Optional::empty), CLOCK));
        int beforeTls = https.hits.get();
        Result<Probe, InterServiceHttpFailure> tls = mismatched.execute(GROUPS, InterServiceCall.get("/v1/verify"),
            Probe.class);
        assertEquals("tls", ((InterServiceHttpFailure.Unavailable) tls.fold(value -> {
            throw new AssertionError(value);
        }, failure -> failure)).reason());
        assertEquals(beforeTls, https.hits.get());
    }

    @Test
    void classifiedFailuresOpenTheBreakerThenRecover() {
        HttpDestination endpoint = new HttpDestination(GROUPS, URI.create("https://localhost:" + https.port()),
            "urn:sharewise:api:groups", false, testResilience()
                .withMaxRetries(0)
                .withBreakerWait(Duration.ofSeconds(2)));
        InterServiceHttpClient client = https.register(InterServiceHttpClients.create(List.of(endpoint), FINANCE,
            https.serviceLeaf.signing(https.credentialCa.trust(JwtSignerPolicy.service(FINANCE.principal())), CLOCK),
            https.trustFile, provider(() -> Optional::empty), CLOCK));
        https.status.set(503);
        for (int i = 0; i < 4; i++) {
            Result<Probe, InterServiceHttpFailure> failed = client.execute(GROUPS, InterServiceCall.get("/v1/verify"),
                Probe.class);
            InterServiceHttpFailure.Unavailable unavailable = assertInstanceOf(
                InterServiceHttpFailure.Unavailable.class,
                failed.fold(value -> { throw new AssertionError(value); }, failure -> failure));
            assertEquals("http_error", unavailable.reason());
            assertEquals(Optional.of(503), unavailable.status());
        }
        int openedHits = https.hits.get();
        Result<Probe, InterServiceHttpFailure> open = client.execute(GROUPS, InterServiceCall.get("/v1/verify"),
            Probe.class);
        InterServiceHttpFailure.Unavailable opened = assertInstanceOf(InterServiceHttpFailure.Unavailable.class,
            open.fold(value -> { throw new AssertionError(value); }, failure -> failure));
        assertEquals("circuit_open", opened.reason());
        assertEquals(openedHits, https.hits.get());
        https.status.set(200);
        Result<Probe, InterServiceHttpFailure> recovered = null;
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        do {
            recovered = client.execute(GROUPS, InterServiceCall.get("/v1/verify"), Probe.class);
            if (recovered.isSuccess()) {
                break;
            }
            InterServiceHttpFailure.Unavailable unavailable = assertInstanceOf(
                InterServiceHttpFailure.Unavailable.class,
                recovered.fold(value -> { throw new AssertionError(value); }, failure -> failure));
            assertEquals("circuit_open", unavailable.reason());
            LockSupport.parkNanos(TimeUnit.MILLISECONDS.toNanos(20));
        } while (System.nanoTime() < deadline);
        assertEquals("true", recovered.fold(Probe::ok, failure -> { throw new AssertionError(failure); }));
        Result<Probe, InterServiceHttpFailure> subsequent = client.execute(GROUPS, InterServiceCall.get("/v1/verify"),
            Probe.class);
        assertEquals("true", subsequent.fold(Probe::ok, failure -> { throw new AssertionError(failure); }));
    }

    @Test
    void closedPortConnectFailureDoesNotUseApplicationRetry() throws Exception {
        HttpDestination endpoint = new HttpDestination(GROUPS,
            URI.create("https://127.0.0.1:1"), "urn:sharewise:api:groups", false,
            testResilience().withMaxRetries(0));
        try (InterServiceHttpClient client = https.register(InterServiceHttpClients.create(List.of(endpoint), FINANCE,
                https.serviceLeaf.signing(https.credentialCa.trust(JwtSignerPolicy.service(FINANCE.principal())), CLOCK),
                https.trustFile, provider(() -> Optional::empty), CLOCK))) {
            Result<Probe, InterServiceHttpFailure> get = client.execute(GROUPS, InterServiceCall.get("/v1/verify"),
                Probe.class);
            InterServiceHttpFailure.Unavailable getFailure = assertInstanceOf(InterServiceHttpFailure.Unavailable.class,
                get.fold(value -> { throw new AssertionError(value); }, err -> err));
            assertEquals("transport", getFailure.reason());
            Result<Probe, InterServiceHttpFailure> post = client.execute(GROUPS,
                InterServiceCall.uncertain(HttpMethod.POST, "/v1/verify"), Probe.class);
            InterServiceHttpFailure.Unavailable postFailure = assertInstanceOf(InterServiceHttpFailure.Unavailable.class,
                post.fold(value -> { throw new AssertionError(value); }, err -> err));
            assertEquals("transport", postFailure.reason());
        }
    }

    @Test
    void uncertainPostPeerDisconnectIsOneApplicationDispatch() {
        HttpDestination endpoint = new HttpDestination(GROUPS, URI.create("https://localhost:" + https.port()),
            "urn:sharewise:api:groups", false, testResilience().withMaxRetries(0));
        InterServiceHttpClient client = https.register(InterServiceHttpClients.create(List.of(endpoint), FINANCE,
            https.serviceLeaf.signing(https.credentialCa.trust(JwtSignerPolicy.service(FINANCE.principal())), CLOCK),
            https.trustFile, provider(() -> Optional::empty), CLOCK));
        https.hits.set(0);
        Result<Probe, InterServiceHttpFailure> dropped = client.execute(GROUPS,
            InterServiceCall.uncertain(HttpMethod.POST, "/v1/drop"), Probe.class);
        InterServiceHttpFailure.Unavailable unavailable = assertInstanceOf(InterServiceHttpFailure.Unavailable.class,
            dropped.fold(value -> { throw new AssertionError(value); }, err -> err));
        assertEquals("transport", unavailable.reason());
        assertEquals(1, https.hits.get());
    }
}

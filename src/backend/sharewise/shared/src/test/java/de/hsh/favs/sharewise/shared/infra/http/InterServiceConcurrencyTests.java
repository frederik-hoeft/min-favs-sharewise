package de.hsh.favs.sharewise.shared.infra.http;

import static de.hsh.favs.sharewise.shared.infra.http.InterServiceHttpsFixture.CLOCK;
import static de.hsh.favs.sharewise.shared.infra.http.InterServiceHttpsFixture.FINANCE;
import static de.hsh.favs.sharewise.shared.infra.http.InterServiceHttpsFixture.GROUPS;
import static de.hsh.favs.sharewise.shared.infra.http.InterServiceHttpsFixture.provider;
import static de.hsh.favs.sharewise.shared.infra.http.InterServiceHttpsFixture.testResilience;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import de.hsh.favs.sharewise.shared.infra.http.InterServiceHttpsFixture.Probe;
import de.hsh.favs.sharewise.shared.infra.http.internal.HttpClientBreakers;
import de.hsh.favs.sharewise.shared.infra.security.JwtSignerPolicy;
import de.hsh.favs.sharewise.shared.infra.security.JwtSignatureService;
import de.hsh.favs.sharewise.shared.result.Result;
import java.net.URI;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtClaimsSet;

/** Per-destination bulkhead isolation and half-open probe admission. */
class InterServiceConcurrencyTests {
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
    void saturatedBulkheadDoesNotBlockAnotherDestination() throws Exception {
        DestinationResiliencePolicy tight = testResilience().withBulkheadPermits(1);
        HttpDestination groups = new HttpDestination(GROUPS, URI.create("https://localhost:" + https.port()),
            "urn:sharewise:api:groups", false, tight);
        DestinationId iam = new DestinationId("iam");
        HttpDestination iamEndpoint = new HttpDestination(iam, URI.create("https://localhost:" + https.port()),
            "urn:sharewise:api:iam", false, tight);
        InterServiceHttpClient client = https.register(InterServiceHttpClients.create(List.of(groups, iamEndpoint), FINANCE,
            https.serviceLeaf.signing(https.credentialCa.trust(JwtSignerPolicy.service(FINANCE.principal())), CLOCK),
            https.trustFile, provider(() -> Optional::empty), CLOCK));
        ExecutorService pool = Executors.newSingleThreadExecutor();
        try {
            Future<Result<Probe, InterServiceHttpFailure>> slow = pool.submit(
                () -> client.execute(GROUPS, InterServiceCall.get("/v1/slow"), Probe.class));
            assertTrue(https.slowStall.awaitHeaders(Duration.ofSeconds(2)), "slow call never held the bulkhead");
            Result<Probe, InterServiceHttpFailure> shed = client.execute(GROUPS, InterServiceCall.get("/v1/verify"),
                Probe.class);
            assertEquals("bulkhead", ((InterServiceHttpFailure.Unavailable) shed.fold(value -> {
                throw new AssertionError(value);
            }, failure -> failure)).reason());
            Result<Probe, InterServiceHttpFailure> other = client.execute(iam, InterServiceCall.get("/v1/echo"), Probe.class);
            assertEquals("true", other.fold(Probe::ok, failure -> { throw new AssertionError(failure); }));
            https.slowStall.release();
            assertEquals("true", slow.get(2, TimeUnit.SECONDS)
                .fold(Probe::ok, failure -> { throw new AssertionError(failure); }));
        } finally {
            https.slowStall.release();
            pool.shutdownNow();
        }
    }

    @Test
    void bulkheadIsHeldDuringRetryBackoff() throws Exception {
        AtomicInteger signedAttempts = new AtomicInteger();
        JwtSignatureService signatures = https.serviceLeaf.signing(
            https.credentialCa.trust(JwtSignerPolicy.service(FINANCE.principal())), CLOCK);
        JwtSignatureService counting = new JwtSignatureService() {
            @Override
            public String sign(String tokenType, JwtClaimsSet claims) {
                String token = signatures.sign(tokenType, claims);
                signedAttempts.incrementAndGet();
                return token;
            }

            @Override
            public Jwt verify(String token, String expectedType) {
                return signatures.verify(token, expectedType);
            }
        };
        HttpDestination endpoint = new HttpDestination(GROUPS, URI.create("https://localhost:" + https.port()),
            "urn:sharewise:api:groups", false, testResilience().withBulkheadPermits(1)
                .withRetryBackoff(Duration.ofMillis(400)));
        InterServiceHttpClient client = https.register(InterServiceHttpClients.create(List.of(endpoint), FINANCE,
            counting, https.trustFile, provider(() -> Optional::empty), CLOCK));
        https.status.set(503);
        https.hits.set(0);
        ExecutorService pool = Executors.newSingleThreadExecutor();
        try {
            Future<Result<Probe, InterServiceHttpFailure>> retrying = pool.submit(
                () -> client.execute(GROUPS, InterServiceCall.get("/v1/verify"), Probe.class));
            assertTrue(https.verifyStarted.await(2, TimeUnit.SECONDS), "first attempt never reached the peer");
            assertEquals(1, https.hits.get());
            assertFalse(retrying.isDone());
            assertEquals(1, signedAttempts.get());
            Result<Probe, InterServiceHttpFailure> shed = client.execute(GROUPS, InterServiceCall.get("/v1/echo"),
                Probe.class);
            assertEquals("bulkhead", ((InterServiceHttpFailure.Unavailable) shed.fold(value -> {
                throw new AssertionError(value);
            }, failure -> failure)).reason());
            assertEquals(1, https.hits.get());
            retrying.get(2, TimeUnit.SECONDS);
            assertEquals(2, https.hits.get());
            assertEquals(2, signedAttempts.get());
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void concurrentHalfOpenAllowsOnlyOneProbe() throws Exception {
        HttpDestination endpoint = new HttpDestination(GROUPS, URI.create("https://localhost:" + https.port()),
            "urn:sharewise:api:groups", false, testResilience().withBreakerWait(Duration.ofMillis(50)));
        InterServiceHttpClient client = https.register(InterServiceHttpClients.create(List.of(endpoint), FINANCE,
            https.serviceLeaf.signing(https.credentialCa.trust(JwtSignerPolicy.service(FINANCE.principal())), CLOCK),
            https.trustFile, provider(() -> Optional::empty), CLOCK));
        https.status.set(503);
        for (int i = 0; i < 4; i++) {
            client.execute(GROUPS, InterServiceCall.get("/v1/verify"), Probe.class);
        }
        int openHits = https.hits.get();
        HttpClientBreakers.enterHalfOpen(client, GROUPS);
        https.status.set(200);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        CountDownLatch ready = new CountDownLatch(2);
        CountDownLatch go = new CountDownLatch(1);
        try {
            Future<Result<Probe, InterServiceHttpFailure>> first = pool.submit(() -> {
                ready.countDown();
                go.await(2, TimeUnit.SECONDS);
                return client.execute(GROUPS, InterServiceCall.get("/v1/slow"), Probe.class);
            });
            Future<Result<Probe, InterServiceHttpFailure>> second = pool.submit(() -> {
                ready.countDown();
                go.await(2, TimeUnit.SECONDS);
                return client.execute(GROUPS, InterServiceCall.get("/v1/slow"), Probe.class);
            });
            assertTrue(ready.await(2, TimeUnit.SECONDS));
            go.countDown();
            assertTrue(https.slowStall.awaitHeaders(Duration.ofSeconds(2)), "half-open probe never reached the peer");
            assertEquals(openHits + 1, https.hits.get());
            https.slowStall.release();
            Result<Probe, InterServiceHttpFailure> a = first.get(2, TimeUnit.SECONDS);
            Result<Probe, InterServiceHttpFailure> b = second.get(2, TimeUnit.SECONDS);
            long open = Stream.of(a, b)
                .filter(Result::isFailure)
                .map(result -> result.fold(value -> "", failure ->
                    failure instanceof InterServiceHttpFailure.Unavailable unavailable ? unavailable.reason() : ""))
                .filter("circuit_open"::equals)
                .count();
            assertEquals(1, open, "exactly one concurrent call should see circuit_open");
            assertEquals(openHits + 1, https.hits.get());
        } finally {
            https.slowStall.release();
            pool.shutdownNow();
        }
    }
}

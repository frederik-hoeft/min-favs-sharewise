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
import de.hsh.favs.sharewise.shared.infra.security.JwtSignerPolicy;
import de.hsh.favs.sharewise.shared.result.Result;
import java.net.URI;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Per-destination bulkhead isolation on the composed HTTPS client. */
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
    void destinationsKeepIndependentPermitBounds() throws Exception {
        DestinationResiliencePolicy tight = testResilience()
            .withBulkheadPermits(1)
            .withMaxRetries(0)
            .withRequestTimeout(Duration.ofSeconds(30));
        DestinationResiliencePolicy wide = testResilience()
            .withBulkheadPermits(8)
            .withMaxRetries(0)
            .withRequestTimeout(Duration.ofSeconds(30));
        HttpDestination groups = new HttpDestination(GROUPS, URI.create("https://localhost:" + https.port()),
            "urn:sharewise:api:groups", false, tight);
        DestinationId iam = new DestinationId("iam");
        HttpDestination iamEndpoint = new HttpDestination(iam, URI.create("https://localhost:" + https.port()),
            "urn:sharewise:api:iam", false, wide);
        InterServiceHttpClient client = https.register(InterServiceHttpClients.create(List.of(groups, iamEndpoint), FINANCE,
            https.serviceLeaf.signing(https.credentialCa.trust(JwtSignerPolicy.service(FINANCE.principal())), CLOCK),
            https.trustFile, provider(() -> Optional::empty), CLOCK));
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            Future<Result<Probe, InterServiceHttpFailure>> slow = pool.submit(
                () -> client.execute(GROUPS, InterServiceCall.get("/v1/slow"), Probe.class));
            assertTrue(https.slowStall.awaitHeaders(Duration.ofSeconds(5)), "slow call never held the tight bulkhead");
            Result<Probe, InterServiceHttpFailure> shed = client.execute(GROUPS, InterServiceCall.get("/v1/echo"),
                Probe.class);
            assertEquals("bulkhead", ((InterServiceHttpFailure.Unavailable) shed.fold(value -> {
                throw new AssertionError(value);
            }, failure -> failure)).reason());

            https.flakyRemaining.set(1);
            Future<Result<Probe, InterServiceHttpFailure>> heldWide = pool.submit(
                () -> client.execute(iam, InterServiceCall.get("/v1/stalled-body"), Probe.class));
            assertTrue(https.bodyStall.awaitHeaders(Duration.ofSeconds(5)),
                "wide destination never held a stalled call");
            assertFalse(heldWide.isDone(), "wide destination never admitted a second in-flight call");
            Result<Probe, InterServiceHttpFailure> secondWide = client.execute(iam, InterServiceCall.get("/v1/echo"),
                Probe.class);
            assertEquals("true", secondWide.fold(Probe::ok, failure -> { throw new AssertionError(failure); }));
            assertFalse(heldWide.isDone());

            https.slowStall.release();
            https.bodyStall.release();
            assertEquals("true", slow.get(5, TimeUnit.SECONDS)
                .fold(Probe::ok, failure -> { throw new AssertionError(failure); }));
            assertEquals("true", heldWide.get(5, TimeUnit.SECONDS)
                .fold(Probe::ok, failure -> { throw new AssertionError(failure); }));
        } finally {
            https.bodyStall.release();
            https.slowStall.release();
            pool.shutdownNow();
        }
    }
}

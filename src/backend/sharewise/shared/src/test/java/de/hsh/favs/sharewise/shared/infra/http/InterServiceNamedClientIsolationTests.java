package de.hsh.favs.sharewise.shared.infra.http;

import static de.hsh.favs.sharewise.shared.infra.http.InterServiceHttpsFixture.CLOCK;
import static de.hsh.favs.sharewise.shared.infra.http.InterServiceHttpsFixture.FINANCE;
import static de.hsh.favs.sharewise.shared.infra.http.InterServiceHttpsFixture.GROUPS;
import static de.hsh.favs.sharewise.shared.infra.http.InterServiceHttpsFixture.testResilience;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import de.hsh.favs.sharewise.shared.infra.http.InterServiceHttpsFixture.Probe;
import de.hsh.favs.sharewise.shared.infra.security.JwtSignerPolicy;
import de.hsh.favs.sharewise.shared.infra.security.JwtSignatureService;
import de.hsh.favs.sharewise.shared.result.Result;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * T11: two named clients to the same peer keep breaker, bulkhead and lifecycle
 * state independent.
 */
class InterServiceNamedClientIsolationTests {
    private static final Duration STAGE = Duration.ofSeconds(5);
    private static final InterServiceClientName AUTHORITY = InterServiceClientName.authority();
    private static final InterServiceClientName DELIVERY = InterServiceClientName.of("delivery");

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
    void authorityBreakerAndBulkheadDoNotAffectDeliveryToTheSamePeer() throws Exception {
        DestinationResiliencePolicy policy = testResilience()
            .withMaxRetries(0)
            .withBulkheadPermits(1)
            .withWorkers(4)
            .withRequestTimeout(Duration.ofSeconds(30));
        HttpDestination destination = new HttpDestination(
            GROUPS, URI.create("https://localhost:" + https.port()),
            "urn:sharewise:api:groups", false, policy);
        JwtSignatureService signatures = https.serviceLeaf.signing(
            https.credentialCa.trust(JwtSignerPolicy.service(FINANCE.principal())), CLOCK);
        InterServiceHttpClient authority = open(AUTHORITY, destination, signatures,
            HttpMiddlewareTemplates.authority(AUTHORITY));
        InterServiceHttpClient delivery = open(DELIVERY, destination, signatures,
            HttpMiddlewareTemplates.delivery(DELIVERY));

        AtomicReference<Result<Probe, InterServiceHttpFailure>> slowOutcome = new AtomicReference<>();
        CountDownLatch slowDone = new CountDownLatch(1);
        Thread slow = new Thread(() -> {
            try {
                slowOutcome.set(authority.execute(GROUPS, InterServiceCall.get("/v1/slow"), Probe.class));
            } finally {
                slowDone.countDown();
            }
        });
        try {
            slow.start();
            assertTrue(https.slowStall.awaitHeaders(STAGE), "authority slow call never held a bulkhead permit");

            Result<Probe, InterServiceHttpFailure> deliveryWhileHeld = delivery.execute(
                GROUPS, InterServiceCall.get("/v1/echo"), Probe.class);
            assertEquals("true", deliveryWhileHeld.fold(Probe::ok, failure -> {
                throw new AssertionError(failure);
            }));

            InterServiceHttpFailure.Unavailable shed = assertInstanceOf(
                InterServiceHttpFailure.Unavailable.class,
                authority.execute(GROUPS, InterServiceCall.get("/v1/echo"), Probe.class)
                    .fold(value -> {
                        throw new AssertionError(value);
                    }, error -> error));
            assertEquals("bulkhead", shed.reason());

            https.slowStall.release();
            assertTrue(slowDone.await(STAGE.toMillis(), TimeUnit.MILLISECONDS));
            assertEquals("true", slowOutcome.get().fold(Probe::ok, failure -> {
                throw new AssertionError(failure);
            }));
        } finally {
            https.slowStall.release();
            slow.interrupt();
            slow.join(2_000);
        }

        https.problemStatus.set(503);
        https.problemBody.set("{\"code\":\"unavailable\"}".getBytes(StandardCharsets.UTF_8));
        https.hits.set(0);
        int classified = 0;
        InterServiceHttpFailure.Unavailable last = null;
        while (classified < 8) {
            last = assertInstanceOf(
                InterServiceHttpFailure.Unavailable.class,
                authority.execute(GROUPS, InterServiceCall.get("/v1/problem"), Probe.class)
                    .fold(value -> {
                        throw new AssertionError(value);
                    }, error -> error));
            if ("circuit_open".equals(last.reason())) {
                break;
            }
            assertEquals("http_error", last.reason());
            classified++;
        }
        assertEquals("circuit_open", last.reason());
        assertTrue(classified >= 3);
        int authorityHits = https.hits.get();
        for (int i = 0; i < 5; i++) {
            InterServiceHttpFailure.Unavailable failed = assertInstanceOf(
                InterServiceHttpFailure.Unavailable.class,
                delivery.execute(GROUPS, InterServiceCall.get("/v1/problem"), Probe.class)
                    .fold(value -> {
                        throw new AssertionError(value);
                    }, error -> error));
            assertEquals("http_error", failed.reason());
        }
        assertEquals(authorityHits + 5, https.hits.get());

        https.problemStatus.set(200);
        authority.close();
        Result<Probe, InterServiceHttpFailure> afterAuthorityClosed = delivery.execute(
            GROUPS, InterServiceCall.get("/v1/echo"), Probe.class);
        assertEquals("true", afterAuthorityClosed.fold(Probe::ok, failure -> {
            throw new AssertionError(failure);
        }));
        InterServiceHttpFailure.Unavailable closed = assertInstanceOf(
            InterServiceHttpFailure.Unavailable.class,
            authority.execute(GROUPS, InterServiceCall.get("/v1/echo"), Probe.class)
                .fold(value -> {
                    throw new AssertionError(value);
                }, error -> error));
        assertEquals("local", closed.reason());
    }

    private InterServiceHttpClient open(
            InterServiceClientName name,
            HttpDestination destination,
            JwtSignatureService signatures,
            MiddlewareRegistrations registrations) {
        InterServiceClientDefinition definition = new InterServiceClientDefinition(
            name, List.of(destination), FINANCE, https.trustFile, CLOCK, List.of());
        return https.register(InterServiceHttpClients.create(definition, signatures, registrations));
    }
}

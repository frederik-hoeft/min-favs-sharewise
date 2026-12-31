package de.hsh.favs.sharewise.shared.infra.http.internal;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import de.hsh.favs.sharewise.shared.infra.http.InterServiceCall;
import de.hsh.favs.sharewise.shared.infra.http.InterServiceCallAuth;
import de.hsh.favs.sharewise.shared.infra.http.InterServiceHttpClient;
import de.hsh.favs.sharewise.shared.infra.http.InterServiceHttpFailure;
import de.hsh.favs.sharewise.shared.infra.http.InterServiceHttpsFixture;
import de.hsh.favs.sharewise.shared.infra.http.InterServiceHttpsFixture.Probe;
import de.hsh.favs.sharewise.shared.result.Result;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Signed HTTPS retry adapter with no circuit-breaker factory. */
class RetryWithoutBreakerHttpsTests {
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
    void retryWithoutBreakerReplaysAClassifiedFailureWithFreshCredentials() {
        https.flakyRemaining.set(1);
        try (InterServiceHttpClient client = InterServiceDispatchFixtures.retryWithoutBreaker(https)) {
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
                InterServiceHttpFailure.Unavailable unavailable =
                    (InterServiceHttpFailure.Unavailable) failed.fold(value -> {
                        throw new AssertionError(value);
                    }, error -> error);
                assertEquals("http_error", unavailable.reason());
            }
            Result<Probe, InterServiceHttpFailure> healthy = client.execute(InterServiceHttpsFixture.GROUPS,
                InterServiceCall.get("/v1/echo"), Probe.class);
            assertEquals("true", healthy.fold(Probe::ok, failure -> { throw new AssertionError(failure); }));
        }
    }
}

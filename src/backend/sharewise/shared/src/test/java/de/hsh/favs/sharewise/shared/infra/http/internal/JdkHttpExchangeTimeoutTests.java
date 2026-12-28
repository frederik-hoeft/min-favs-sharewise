package de.hsh.favs.sharewise.shared.infra.http.internal;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;

/**
 * The complete-response wait uses the configured attempt timeout, with no extra
 * success grace. Real stalled-body HTTPS coverage lives in
 * {@code InterServiceTimeoutTests}.
 */
class JdkHttpExchangeTimeoutTests {
    private static final HttpClient STUB_HTTP = HttpClient.newBuilder().executor(Runnable::run).build();

    @Test
    void completeResponseWaitUsesConfiguredTimeoutWithoutGrace() throws Exception {
        AtomicLong waited = new AtomicLong(-1L);
        JdkHttpExchange exchange = new JdkHttpExchange(STUB_HTTP, Duration.ofMillis(500)) {
            @Override
            CompletableFuture<HttpResponse<Body>> exchangeAsync(
                    HttpRequest timed, HttpResponse.BodyHandler<Body> handler) {
                return new CompletableFuture<>();
            }

            @Override
            HttpResponse<Body> awaitResponse(CompletableFuture<HttpResponse<Body>> future, long timeoutMillis)
                    throws InterruptedException, ExecutionException, TimeoutException {
                waited.set(timeoutMillis);
                throw new TimeoutException();
            }
        };
        assertThrows(TimeoutException.class,
            () -> exchange.send(HttpRequest.newBuilder(URI.create("https://example.test/v1")).GET().build()));
        assertEquals(500L, waited.get());
    }
}

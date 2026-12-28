package de.hsh.favs.sharewise.shared.infra.http.internal;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.io.IOException;
import java.net.Authenticator;
import java.net.CookieHandler;
import java.net.ProxySelector;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicLong;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLParameters;
import org.junit.jupiter.api.Test;

/**
 * The complete-response wait uses the configured attempt timeout, with no extra
 * success grace. Real stalled-body HTTPS coverage lives in
 * {@code InterServiceTimeoutTests}.
 */
class JdkHttpExchangeTimeoutTests {
    @Test
    void completeResponseWaitUsesConfiguredTimeoutWithoutGrace() throws Exception {
        RecordingGetFuture<HttpResponse<JdkHttpExchange.Body>> future = new RecordingGetFuture<>();
        JdkHttpExchange exchange = new JdkHttpExchange(new StubHttpClient(future), Duration.ofMillis(500));
        assertThrows(TimeoutException.class,
            () -> exchange.send(HttpRequest.newBuilder(URI.create("https://example.test/v1")).GET().build()));
        assertEquals(500L, future.timeoutMillis.get());
    }

    private static final class RecordingGetFuture<T> extends CompletableFuture<T> {
        final AtomicLong timeoutMillis = new AtomicLong(-1L);

        @Override
        public T get(long timeout, TimeUnit unit) throws TimeoutException {
            timeoutMillis.set(unit.toMillis(timeout));
            throw new TimeoutException();
        }
    }

    private static final class StubHttpClient extends HttpClient {
        private final CompletableFuture<HttpResponse<JdkHttpExchange.Body>> future;

        private StubHttpClient(CompletableFuture<HttpResponse<JdkHttpExchange.Body>> future) {
            this.future = future;
        }

        @Override
        @SuppressWarnings("unchecked")
        public <T> CompletableFuture<HttpResponse<T>> sendAsync(
                HttpRequest request, HttpResponse.BodyHandler<T> handler) {
            return (CompletableFuture<HttpResponse<T>>) (CompletableFuture<?>) future;
        }

        @Override
        public <T> CompletableFuture<HttpResponse<T>> sendAsync(
                HttpRequest request, HttpResponse.BodyHandler<T> handler,
                HttpResponse.PushPromiseHandler<T> pushPromiseHandler) {
            return sendAsync(request, handler);
        }

        @Override
        public <T> HttpResponse<T> send(HttpRequest request, HttpResponse.BodyHandler<T> handler)
                throws IOException, InterruptedException {
            throw new UnsupportedOperationException();
        }

        @Override
        public Optional<CookieHandler> cookieHandler() {
            return Optional.empty();
        }

        @Override
        public Optional<Duration> connectTimeout() {
            return Optional.empty();
        }

        @Override
        public Redirect followRedirects() {
            return Redirect.NEVER;
        }

        @Override
        public Optional<ProxySelector> proxy() {
            return Optional.empty();
        }

        @Override
        public SSLContext sslContext() {
            try {
                return SSLContext.getDefault();
            } catch (Exception failure) {
                throw new IllegalStateException(failure);
            }
        }

        @Override
        public SSLParameters sslParameters() {
            return sslContext().getDefaultSSLParameters();
        }

        @Override
        public Optional<Authenticator> authenticator() {
            return Optional.empty();
        }

        @Override
        public Version version() {
            return Version.HTTP_1_1;
        }

        @Override
        public Optional<Executor> executor() {
            return Optional.empty();
        }
    }
}

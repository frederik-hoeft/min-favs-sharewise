package de.hsh.favs.sharewise.shared.infra.http.internal;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import de.hsh.favs.sharewise.shared.infra.http.AttemptOutcome;
import java.io.IOException;
import java.net.ConnectException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpTimeoutException;
import java.nio.channels.ClosedChannelException;
import java.time.Duration;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeoutException;
import javax.net.ssl.SSLException;
import org.junit.jupiter.api.Test;

class JdkHttpExchangeFailureTests {
    @Test
    void classifiesTlsTimeoutTransportAndLocalCauses() {
        assertEquals(JdkHttpExchange.Failure.TLS, JdkHttpExchange.Failure.classify(new SSLException("handshake")));
        assertEquals(JdkHttpExchange.Failure.TIMEOUT, JdkHttpExchange.Failure.classify(new TimeoutException("wait")));
        assertEquals(JdkHttpExchange.Failure.TIMEOUT,
            JdkHttpExchange.Failure.classify(new HttpTimeoutException("request")));
        assertEquals(JdkHttpExchange.Failure.TRANSPORT, JdkHttpExchange.Failure.classify(new ConnectException("refused")));
        assertEquals(JdkHttpExchange.Failure.TRANSPORT, JdkHttpExchange.Failure.classify(new IOException("reset")));
        assertEquals(JdkHttpExchange.Failure.TRANSPORT, JdkHttpExchange.Failure.classify(new IOException("closed")));
        assertEquals(JdkHttpExchange.Failure.TRANSPORT, JdkHttpExchange.Failure.classify(new ClosedChannelException()));
        assertEquals(JdkHttpExchange.Failure.LOCAL, JdkHttpExchange.Failure.classify(new IllegalStateException("bug")));
        assertEquals(JdkHttpExchange.Failure.LOCAL,
            JdkHttpExchange.Failure.classify(new RejectedExecutionException("queue")));
        assertEquals(JdkHttpExchange.Failure.LOCAL,
            JdkHttpExchange.Failure.classify(new IllegalArgumentException("request")));
        assertEquals(JdkHttpExchange.Failure.LOCAL, JdkHttpExchange.Failure.classify(new RuntimeException("unknown")));
        assertEquals(JdkHttpExchange.Failure.TLS,
            JdkHttpExchange.Failure.classify(new IOException(new SSLException("nested"))));
        assertEquals(JdkHttpExchange.Failure.LOCAL, JdkHttpExchange.Failure.classify(new Exception("unchecked")));
    }

    @Test
    void closedHttpClientSendIsIoExceptionClassifiedAsTransport() throws Exception {
        try (HttpClient http = HttpClient.newHttpClient()) {
            JdkHttpExchange exchange = new JdkHttpExchange(http, Duration.ofSeconds(2));
            http.close();
            Exception thrown = assertThrows(Exception.class, () -> exchange.send(
                HttpRequest.newBuilder(URI.create("https://127.0.0.1:1/")).GET().build()));
            assertEquals(JdkHttpExchange.Failure.TRANSPORT, JdkHttpExchange.Failure.classify(thrown));
        }
    }

    @Test
    void localFailuresAreNeutralAndNotRetried() {
        assertEquals(AttemptOutcome.BreakerClass.NEUTRAL, JdkHttpExchange.Failure.LOCAL.breaker());
        assertEquals(AttemptOutcome.RetryClass.NOT_RETRYABLE, JdkHttpExchange.Failure.LOCAL.retry());
        assertEquals("local", JdkHttpExchange.Failure.LOCAL.reason());
        assertEquals(AttemptOutcome.BreakerClass.FAILURE, JdkHttpExchange.Failure.TRANSPORT.breaker());
        assertEquals(AttemptOutcome.RetryClass.RETRYABLE, JdkHttpExchange.Failure.TRANSPORT.retry());
        assertEquals(AttemptOutcome.RetryClass.NOT_RETRYABLE, JdkHttpExchange.Failure.TLS.retry());
    }
}

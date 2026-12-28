package de.hsh.favs.sharewise.shared.infra.http.internal;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import de.hsh.favs.sharewise.shared.infra.security.PkixTestCertificates;
import com.sun.net.httpserver.HttpsConfigurator;
import com.sun.net.httpserver.HttpsServer;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpTimeoutException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyStore;
import java.security.cert.Certificate;
import java.time.Duration;
import java.time.Instant;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeoutException;
import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Transport-level bound: a body that finishes after headers between the
 * configured timeout and the former +250 ms slack must not be accepted.
 */
class JdkHttpExchangeTimeoutTests {
    private static final Instant CERT_NBF = Instant.parse("2026-11-01T00:00:00Z");
    private static final Instant CERT_EXP = Instant.parse("2027-12-31T00:00:00Z");

    @TempDir Path directory;

    @Test
    void lateBodyAfterHeadersIsATimeoutOnAWarmedConnection() throws Exception {
        PkixTestCertificates.Authority transportCa = PkixTestCertificates.ca(CERT_NBF, CERT_EXP);
        PkixTestCertificates.Issued tls = PkixTestCertificates.dnsServer(transportCa, "localhost", CERT_NBF, CERT_EXP);
        Path trustFile = directory.resolve("transport-ca.pem");
        Files.writeString(trustFile, transportCa.pem());
        SSLContext serverTls = serverContext(tls);
        HttpsServer server = HttpsServer.create(new InetSocketAddress("localhost", 0), 0);
        ExecutorService serverWorkers = Executors.newCachedThreadPool();
        ExecutorService clientWorkers = Executors.newCachedThreadPool();
        server.setExecutor(serverWorkers);
        server.setHttpsConfigurator(new HttpsConfigurator(serverTls));
        byte[] body = "{\"ok\":\"true\"}".getBytes(StandardCharsets.UTF_8);
        server.createContext("/ok", exchange -> {
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, body.length);
            try (OutputStream output = exchange.getResponseBody()) {
                output.write(body);
            }
        });
        server.createContext("/late", exchange -> {
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, 0);
            try (OutputStream output = exchange.getResponseBody()) {
                output.write("{\"ok\":".getBytes(StandardCharsets.UTF_8));
                output.flush();
                // Peer delay under test: body completes between the 500 ms timeout and the
                // former +250 ms success slack. This is not test-thread rendezvous.
                Thread.sleep(625);
                output.write("\"true\"}".getBytes(StandardCharsets.UTF_8));
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
            }
        });
        server.start();
        try (HttpClient http = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(2))
                .followRedirects(HttpClient.Redirect.NEVER)
                .proxy(HttpClient.Builder.NO_PROXY)
                .executor(clientWorkers)
                .sslContext(TlsContexts.fromTrustAnchorPem(trustFile))
                .version(HttpClient.Version.HTTP_1_1)
                .build()) {
            URI base = URI.create("https://localhost:" + server.getAddress().getPort());
            JdkHttpExchange exchange = new JdkHttpExchange(http, Duration.ofMillis(500));
            JdkHttpExchange.WireResponse warm = exchange.send(HttpRequest.newBuilder(base.resolve("/ok")).GET().build());
            assertEquals(200, warm.status());
            Exception timedOut = assertThrows(Exception.class,
                () -> exchange.send(HttpRequest.newBuilder(base.resolve("/late")).GET().build()));
            assertTrue(timedOut instanceof TimeoutException || timedOut instanceof HttpTimeoutException,
                () -> "expected a timeout, got " + timedOut);
        } finally {
            server.stop(0);
            serverWorkers.shutdownNow();
            clientWorkers.shutdownNow();
        }
    }

    private static SSLContext serverContext(PkixTestCertificates.Issued tls) throws Exception {
        KeyStore store = KeyStore.getInstance("PKCS12");
        store.load(null, null);
        char[] password = "test".toCharArray();
        store.setKeyEntry("server", tls.keyPair().getPrivate(), password, tls.chain().toArray(Certificate[]::new));
        KeyManagerFactory keys = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
        keys.init(store, password);
        SSLContext context = SSLContext.getInstance("TLS");
        context.init(keys.getKeyManagers(), null, null);
        return context;
    }
}

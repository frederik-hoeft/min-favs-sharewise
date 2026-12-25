package de.hsh.favs.sharewise.routing;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.sun.net.httpserver.HttpsConfigurator;
import com.sun.net.httpserver.HttpsServer;
import java.io.IOException;
import java.io.InputStream;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyStore;
import java.time.Duration;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.stream.Stream;
import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.springframework.boot.ssl.DefaultSslBundleRegistry;
import org.springframework.boot.ssl.NoSuchSslBundleException;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/**
 * Component tests covering P96A-T10: outbound HTTPS via a Spring Boot PEM SSL bundle,
 * strict hostname and trust-chain verification, no plaintext fallback and fail-closed startup.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.DEFINED_PORT)
class FinanceRoutingGatewayTlsComponentTests {

    private static final String GROUP_VALID = "01900000-0000-7000-8000-000000000002";
    private static final String GROUP_WRONG_HOST = "01900000-0000-7000-8000-000000000008";
    private static final String GROUP_UNTRUSTED = "01900000-0000-7000-8000-00000000000d";
    private static final char[] STORE_PASSWORD = "changeit".toCharArray();

    private static final int PUBLIC_PORT = findFreePort();
    private static final int INTERNAL_PORT = findFreePort();
    private static final int MANAGEMENT_PORT = findFreePort();

    private static final Path TEMP_DIR = createTempDir();
    private static final CertFixtures CERTS = CertFixtures.generate(TEMP_DIR);
    private static final HttpsMockShard SHARD_VALID = HttpsMockShard.start(CERTS.validShardP12());
    private static final HttpsMockShard SHARD_WRONG_HOST = HttpsMockShard.start(CERTS.wrongHostShardP12());
    private static final HttpsMockShard SHARD_UNTRUSTED = HttpsMockShard.start(CERTS.untrustedShardP12());

    private final HttpClient client = HttpClient.newBuilder()
            .version(HttpClient.Version.HTTP_1_1)
            .followRedirects(HttpClient.Redirect.NEVER)
            .connectTimeout(Duration.ofSeconds(2))
            .build();

    @DynamicPropertySource
    static void configureGateway(DynamicPropertyRegistry registry) {
        registry.add("sharewise.routing.public-port", () -> PUBLIC_PORT);
        registry.add("sharewise.routing.internal-port", () -> INTERNAL_PORT);
        registry.add("sharewise.routing.management-port", () -> MANAGEMENT_PORT);
        registry.add("sharewise.routing.allow-plaintext-upstreams", () -> false);
        registry.add("sharewise.routing.tls.outbound-ssl-bundle", () -> "finance-outbound");
        registry.add("spring.ssl.bundle.pem.finance-outbound.truststore.certificate",
                () -> CERTS.caCertPem().toUri().toString());
        registry.add("sharewise.routing.shards.shard-a.base-uri", SHARD_VALID::baseUri);
        registry.add("sharewise.routing.shards.shard-b.base-uri", SHARD_WRONG_HOST::baseUri);
        registry.add("sharewise.routing.shards.shard-c.base-uri", SHARD_UNTRUSTED::baseUri);

        String hex = "0123456789abcdef";
        for (int index = 0; index < hex.length(); index++) {
            int captured = index;
            registry.add("sharewise.routing.partitions[" + index + "].suffix",
                    () -> String.valueOf(hex.charAt(captured)));
            registry.add("sharewise.routing.partitions[" + index + "].shard", () -> {
                if (captured < 6) {
                    return "shard-a";
                }
                if (captured < 11) {
                    return "shard-b";
                }
                return "shard-c";
            });
        }
    }

    @AfterAll
    static void cleanUp() throws IOException {
        SHARD_VALID.close();
        SHARD_WRONG_HOST.close();
        SHARD_UNTRUSTED.close();
        try (Stream<Path> walk = Files.walk(TEMP_DIR)) {
            List<Path> paths = walk.sorted(Comparator.reverseOrder()).toList();
            for (Path path : paths) {
                Files.deleteIfExists(path);
            }
        }
    }

    @Test
    void p96aT10AcceptsTrustedMatchingCertAndRejectsWrongHostOrUntrustedCertWith502() throws Exception {
        HttpResponse<String> valid = getPublic("/api/finance/v1/groups/" + GROUP_VALID + "/expenses");
        assertEquals(200, valid.statusCode());
        assertEquals("{\"tls\":\"ok\"}", valid.body());

        HttpResponse<String> wrongHost = getPublic("/api/finance/v1/groups/" + GROUP_WRONG_HOST + "/expenses");
        assertEquals(502, wrongHost.statusCode());
        assertTrue(wrongHost.body().contains("\"code\":\"finance_shard_bad_gateway\""),
                () -> "Unexpected body: " + wrongHost.body());

        HttpResponse<String> untrusted = getPublic("/api/finance/v1/groups/" + GROUP_UNTRUSTED + "/expenses");
        assertEquals(502, untrusted.statusCode());
        assertTrue(untrusted.body().contains("\"code\":\"finance_shard_bad_gateway\""),
                () -> "Unexpected body: " + untrusted.body());
    }

    @Test
    void failsClosedWhenPlaintextDisabledAndOutboundSslBundleIsMissingOrUnknown() {
        DefaultSslBundleRegistry emptyRegistry = new DefaultSslBundleRegistry();
        RoutingProperties missingBundle = new RoutingProperties(
                8080, 8443, 8081, false, Map.of(), List.of(), null, RoutingProperties.TlsConfig.empty());
        assertThrows(IllegalStateException.class,
                () -> ReloadableJdkClientHttpRequestFactory.create(missingBundle, emptyRegistry));

        RoutingProperties unknownBundle = new RoutingProperties(
                8080, 8443, 8081, false, Map.of(), List.of(), null,
                new RoutingProperties.TlsConfig("does-not-exist", null));
        assertThrows(NoSuchSslBundleException.class,
                () -> ReloadableJdkClientHttpRequestFactory.create(unknownBundle, emptyRegistry));
    }

    private HttpResponse<String> getPublic(String path) throws Exception {
        HttpRequest request = HttpRequest.newBuilder()
                .uri(URI.create("http://127.0.0.1:" + PUBLIC_PORT + path))
                .GET()
                .build();
        return client.send(request, HttpResponse.BodyHandlers.ofString());
    }

    private static Path createTempDir() {
        try {
            return Files.createTempDirectory("sharewise-p96a-tls-");
        } catch (IOException ex) {
            throw new IllegalStateException("Failed to create temp directory for TLS test certs", ex);
        }
    }

    private static int findFreePort() {
        try (ServerSocket socket = new ServerSocket(0)) {
            socket.setReuseAddress(true);
            return socket.getLocalPort();
        } catch (IOException ex) {
            throw new IllegalStateException("Failed to allocate free test port", ex);
        }
    }

    private record CertFixtures(
            Path caCertPem,
            Path validShardP12,
            Path wrongHostShardP12,
            Path untrustedShardP12) {

        static CertFixtures generate(Path dir) {
            try {
                Path caKey = dir.resolve("ca.key");
                Path caCert = dir.resolve("ca.pem");
                run("openssl", "req", "-x509", "-newkey", "rsa:2048", "-nodes",
                        "-keyout", caKey.toString(),
                        "-out", caCert.toString(),
                        "-days", "1",
                        "-subj", "/CN=ShareWise Test CA");

                Path validP12 = issueSignedLeaf(dir, "valid", caKey, caCert, "IP:127.0.0.1,DNS:localhost");
                Path wrongHostP12 = issueSignedLeaf(dir, "wrong-host", caKey, caCert, "DNS:wrong-host.invalid");
                Path untrustedP12 = generateSelfSignedLeaf(dir, "untrusted", "IP:127.0.0.1,DNS:localhost");
                return new CertFixtures(caCert, validP12, wrongHostP12, untrustedP12);
            } catch (Exception ex) {
                throw new IllegalStateException("Failed to generate TLS test certificates with openssl", ex);
            }
        }

        private static Path issueSignedLeaf(Path dir, String name, Path caKey, Path caCert, String san)
                throws Exception {
            Path key = dir.resolve(name + ".key");
            Path csr = dir.resolve(name + ".csr");
            Path cert = dir.resolve(name + ".pem");
            Path ext = dir.resolve(name + ".ext");
            Path p12 = dir.resolve(name + ".p12");
            Files.writeString(ext, "subjectAltName=" + san + "\nbasicConstraints=CA:FALSE\nkeyUsage=digitalSignature,keyEncipherment\nextendedKeyUsage=serverAuth\n");

            run("openssl", "req", "-newkey", "rsa:2048", "-nodes",
                    "-keyout", key.toString(),
                    "-out", csr.toString(),
                    "-subj", "/CN=" + name + ".test");
            run("openssl", "x509", "-req",
                    "-in", csr.toString(),
                    "-CA", caCert.toString(),
                    "-CAkey", caKey.toString(),
                    "-CAcreateserial",
                    "-out", cert.toString(),
                    "-days", "1",
                    "-extfile", ext.toString());
            run("openssl", "pkcs12", "-export",
                    "-inkey", key.toString(),
                    "-in", cert.toString(),
                    "-out", p12.toString(),
                    "-passout", "pass:" + new String(STORE_PASSWORD));
            return p12;
        }

        private static Path generateSelfSignedLeaf(Path dir, String name, String san) throws Exception {
            Path key = dir.resolve(name + ".key");
            Path cert = dir.resolve(name + ".pem");
            Path ext = dir.resolve(name + ".ext");
            Path p12 = dir.resolve(name + ".p12");
            Files.writeString(ext, "subjectAltName=" + san + "\nbasicConstraints=CA:FALSE\nkeyUsage=digitalSignature,keyEncipherment\nextendedKeyUsage=serverAuth\n");

            run("openssl", "req", "-x509", "-newkey", "rsa:2048", "-nodes",
                    "-keyout", key.toString(),
                    "-out", cert.toString(),
                    "-days", "1",
                    "-subj", "/CN=untrusted.test",
                    "-addext", "subjectAltName=" + san);
            run("openssl", "pkcs12", "-export",
                    "-inkey", key.toString(),
                    "-in", cert.toString(),
                    "-out", p12.toString(),
                    "-passout", "pass:" + new String(STORE_PASSWORD));
            return p12;
        }

        private static void run(String... command) throws Exception {
            Process process = new ProcessBuilder(command)
                    .redirectErrorStream(true)
                    .start();
            String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
            int exit = process.waitFor();
            if (exit != 0) {
                throw new IllegalStateException("Command failed (" + exit + "): " + String.join(" ", command) + "\n" + output);
            }
        }
    }

    private static final class HttpsMockShard implements AutoCloseable {
        private final HttpsServer server;
        private final ExecutorService executor;
        private final int port;

        private HttpsMockShard(HttpsServer server, ExecutorService executor) {
            this.server = server;
            this.executor = executor;
            this.port = server.getAddress().getPort();
        }

        static HttpsMockShard start(Path p12Path) {
            try {
                KeyStore keyStore = KeyStore.getInstance("PKCS12");
                try (InputStream stream = Files.newInputStream(p12Path)) {
                    keyStore.load(stream, STORE_PASSWORD);
                }
                KeyManagerFactory kmf = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
                kmf.init(keyStore, STORE_PASSWORD);
                SSLContext sslContext = SSLContext.getInstance("TLS");
                sslContext.init(kmf.getKeyManagers(), null, null);

                HttpsServer server = HttpsServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
                server.setHttpsConfigurator(new HttpsConfigurator(sslContext));
                ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor();
                server.setExecutor(executor);
                byte[] body = "{\"tls\":\"ok\"}".getBytes(StandardCharsets.UTF_8);
                server.createContext("/", exchange -> {
                    exchange.getResponseHeaders().set("Content-Type", "application/json");
                    exchange.sendResponseHeaders(200, body.length);
                    exchange.getResponseBody().write(body);
                    exchange.close();
                });
                server.start();
                return new HttpsMockShard(server, executor);
            } catch (Exception ex) {
                throw new IllegalStateException("Failed to start HTTPS mock shard", ex);
            }
        }

        String baseUri() {
            return "https://127.0.0.1:" + port;
        }

        @Override
        public void close() {
            server.stop(0);
            executor.shutdownNow();
        }
    }
}

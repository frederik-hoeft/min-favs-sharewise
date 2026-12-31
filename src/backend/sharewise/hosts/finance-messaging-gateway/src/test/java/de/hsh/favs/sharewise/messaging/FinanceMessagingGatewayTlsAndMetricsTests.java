package de.hsh.favs.sharewise.messaging;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.sun.net.httpserver.HttpsConfigurator;
import com.sun.net.httpserver.HttpsServer;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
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
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.ssl.DefaultSslBundleRegistry;
import org.springframework.boot.ssl.NoSuchSslBundleException;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.context.annotation.Bean;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/**
 * Component tests covering P96B-T09 and D8: outbound HTTPS via Spring Boot PEM SSL bundle,
 * strict hostname/chain verification, fail-closed startup without credentials or trust anchors,
 * management-port probes, bounded Micrometer tags and log/metric redaction.
 */
@ExtendWith(OutputCaptureExtension.class)
@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.DEFINED_PORT,
        classes = {
                FinanceMessagingGatewayApplication.class,
                FinanceMessagingGatewayTlsAndMetricsTests.TestCredentialConfig.class
        })
class FinanceMessagingGatewayTlsAndMetricsTests {

    private static final String EVENT_ID = "01936f8a-7b1c-7d2e-8f3a-0123456789c1";
    private static final String GROUP_ID_V7 = "01936f8a-7b1c-7d2e-8f3a-0123456789c5";
    private static final String USER_ID = "550e8400-e29b-41d4-a716-446655440000";
    private static final String SECRET_TOKEN = "super-secret-service-jwt-value-p96b-t09";
    private static final char[] STORE_PASSWORD = "changeit".toCharArray();

    private static final int MANAGEMENT_PORT = findFreePort();
    private static final Path TEMP_DIR = createTempDir();
    private static final CertFixtures CERTS = CertFixtures.generate(TEMP_DIR);
    private static final HttpsMockTarget VALID_TARGET = HttpsMockTarget.start(CERTS.validP12());
    private static final HttpsMockTarget WRONG_HOST_TARGET = HttpsMockTarget.start(CERTS.wrongHostP12());
    private static final HttpsMockTarget UNTRUSTED_TARGET = HttpsMockTarget.start(CERTS.untrustedP12());

    private final HttpClient managementClient = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(2))
            .build();

    @Autowired
    private ProjectionDeliveryService deliveryService;

    @Autowired
    private MessagingGatewayProperties properties;

    @Autowired
    private org.springframework.boot.ssl.SslBundles sslBundles;

    @TestConfiguration
    static class TestCredentialConfig {
        @Bean
        ServiceCredentialProvider testServiceCredentialProvider() {
            return () -> SECRET_TOKEN;
        }
    }

    @DynamicPropertySource
    static void configure(DynamicPropertyRegistry registry) {
        registry.add("sharewise.messaging-gateway.management-port", () -> MANAGEMENT_PORT);
        registry.add("sharewise.messaging-gateway.finance-base-url", VALID_TARGET::baseUri);
        registry.add("sharewise.messaging-gateway.allow-plaintext-target", () -> false);
        registry.add("sharewise.messaging-gateway.auth-enabled", () -> true);
        registry.add("sharewise.messaging-gateway.connect-timeout", () -> "5s");
        registry.add("sharewise.messaging-gateway.read-timeout", () -> "5s");
        registry.add("sharewise.messaging-gateway.tls.outbound-ssl-bundle", () -> "finance-outbound");
        registry.add("spring.ssl.bundle.pem.finance-outbound.truststore.certificate",
                () -> CERTS.caCertPem().toUri().toString());
    }

    @AfterAll
    static void tearDown() throws IOException {
        VALID_TARGET.close();
        WRONG_HOST_TARGET.close();
        UNTRUSTED_TARGET.close();
        try (Stream<Path> walk = Files.walk(TEMP_DIR)) {
            List<Path> paths = walk.sorted(Comparator.reverseOrder()).toList();
            for (Path path : paths) {
                Files.deleteIfExists(path);
            }
        }
    }

    @Test
    void p96bT09VerifiesTlsProbesBoundedMetricsAndRedaction(CapturedOutput output) throws Exception {
        String validBody = "{\"eventId\":\"" + EVENT_ID
                + "\",\"groupId\":\"" + GROUP_ID_V7
                + "\",\"userId\":\"" + USER_ID
                + "\",\"membershipRevision\":11"
                + ",\"occurredAt\":\"2026-12-25T12:00:00Z\"}";
        IncomingGroupMessage valid = new IncomingGroupMessage(
                GroupFact.TYPE_MEMBER_ADDED_V1,
                EVENT_ID,
                "application/json",
                "sharewise-groups",
                "broker-user",
                Map.of(),
                validBody.getBytes(StandardCharsets.UTF_8));
        assertThat(deliveryService.deliver(valid))
                .isEqualTo(new DeliveryDecision.Acknowledge(200, "COMMITTED"));

        IncomingGroupMessage malformed = new IncomingGroupMessage(
                GroupFact.TYPE_MEMBER_ADDED_V1,
                EVENT_ID,
                "application/json",
                "sharewise-groups",
                "broker-user",
                Map.of(),
                "{bad".getBytes(StandardCharsets.UTF_8));
        assertThat(deliveryService.deliver(malformed))
                .isEqualTo(new DeliveryDecision.DeadLetter(null, "malformed_json"));

        // Wrong-host and untrusted certificates must fail with tls_failure and no plaintext fallback.
        MessagingGatewayProperties wrongHostProps = new MessagingGatewayProperties(
                MANAGEMENT_PORT,
                URI.create(WRONG_HOST_TARGET.baseUri()),
                false,
                true,
                Duration.ofSeconds(2),
                Duration.ofSeconds(2),
                properties.tls());
        FinanceProjectionHttpClient wrongHostClient = new FinanceProjectionHttpClient(
                wrongHostProps.financeBaseUrl(),
                wrongHostProps.readTimeout(),
                false,
                () -> SECRET_TOKEN,
                MessagingGatewayConfiguration.createReloadableHttpClient(wrongHostProps, sslBundles)::get);
        ProjectionDeliveryService wrongHostService = new ProjectionDeliveryService(
                new StrictGroupFactDecoder(), wrongHostClient);
        assertThat(wrongHostService.deliver(valid))
                .isEqualTo(new DeliveryDecision.RetryTransient(null, "tls_failure"));

        MessagingGatewayProperties untrustedProps = new MessagingGatewayProperties(
                MANAGEMENT_PORT,
                URI.create(UNTRUSTED_TARGET.baseUri()),
                false,
                true,
                Duration.ofSeconds(2),
                Duration.ofSeconds(2),
                properties.tls());
        FinanceProjectionHttpClient untrustedClient = new FinanceProjectionHttpClient(
                untrustedProps.financeBaseUrl(),
                untrustedProps.readTimeout(),
                false,
                () -> SECRET_TOKEN,
                MessagingGatewayConfiguration.createReloadableHttpClient(untrustedProps, sslBundles)::get);
        ProjectionDeliveryService untrustedService = new ProjectionDeliveryService(
                new StrictGroupFactDecoder(), untrustedClient);
        assertThat(untrustedService.deliver(valid))
                .isEqualTo(new DeliveryDecision.RetryTransient(null, "tls_failure"));

        // Management port probes and bounded metrics.
        HttpResponse<String> liveness = getManagement("/actuator/health/liveness");
        assertThat(liveness.statusCode()).isEqualTo(200);
        assertThat(liveness.body()).contains("\"UP\"");

        HttpResponse<String> readiness = getManagement("/actuator/health/readiness");
        assertThat(readiness.statusCode()).isEqualTo(200);
        assertThat(readiness.body()).contains("\"UP\"");

        HttpResponse<String> deliveries = getManagement("/actuator/metrics/sharewise.messaging.deliveries");
        assertThat(deliveries.statusCode()).isEqualTo(200);
        assertThat(deliveries.body())
                .contains("\"event_type\"")
                .contains("\"decision\"")
                .contains("\"http_status_class\"")
                .doesNotContain("groupId")
                .doesNotContain("userId")
                .doesNotContain("eventId")
                .doesNotContain(GROUP_ID_V7)
                .doesNotContain(USER_ID)
                .doesNotContain(EVENT_ID)
                .doesNotContain(SECRET_TOKEN);

        HttpResponse<String> decodeFailures = getManagement("/actuator/metrics/sharewise.messaging.decode.failures");
        assertThat(decodeFailures.statusCode()).isEqualTo(200);
        assertThat(decodeFailures.body())
                .contains("\"event_type\"")
                .contains("\"reason\"")
                .contains("malformed_json");

        String logs = output.getAll();
        assertThat(logs)
                .doesNotContain(SECRET_TOKEN)
                .doesNotContain(GROUP_ID_V7)
                .doesNotContain(USER_ID)
                .doesNotContain(EVENT_ID);
    }

    @Test
    void failsClosedWithoutCredentialProviderOrTrustBundle() {
        new ApplicationContextRunner()
                .withUserConfiguration(MessagingGatewayConfiguration.class)
                .withBean(DefaultSslBundleRegistry.class)
                .withPropertyValues(
                        "sharewise.messaging-gateway.management-port=8082",
                        "sharewise.messaging-gateway.finance-base-url=http://127.0.0.1:8080",
                        "sharewise.messaging-gateway.allow-plaintext-target=true",
                        "sharewise.messaging-gateway.auth-enabled=true")
                .run(context -> {
                    assertThat(context).hasFailed();
                    assertThat(context.getStartupFailure())
                            .hasStackTraceContaining("ServiceCredentialProvider");
                });

        DefaultSslBundleRegistry emptyRegistry = new DefaultSslBundleRegistry();
        MessagingGatewayProperties missingBundle = new MessagingGatewayProperties(
                8082,
                URI.create("https://finance.internal:8443"),
                false,
                true,
                Duration.ofSeconds(2),
                Duration.ofSeconds(2),
                MessagingGatewayProperties.TlsConfig.empty());
        assertThatThrownBy(() -> MessagingGatewayConfiguration.createReloadableHttpClient(missingBundle, emptyRegistry))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("outbound-ssl-bundle");

        MessagingGatewayProperties unknownBundle = new MessagingGatewayProperties(
                8082,
                URI.create("https://finance.internal:8443"),
                false,
                true,
                Duration.ofSeconds(2),
                Duration.ofSeconds(2),
                new MessagingGatewayProperties.TlsConfig("does-not-exist"));
        assertThatThrownBy(() -> MessagingGatewayConfiguration.createReloadableHttpClient(unknownBundle, emptyRegistry))
                .isInstanceOf(NoSuchSslBundleException.class);
    }

    private HttpResponse<String> getManagement(String path) throws Exception {
        HttpRequest request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + MANAGEMENT_PORT + path))
                .timeout(Duration.ofSeconds(2))
                .GET()
                .build();
        return managementClient.send(request, HttpResponse.BodyHandlers.ofString());
    }

    private static Path createTempDir() {
        try {
            return Files.createTempDirectory("sharewise-p96b-tls-");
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

    private record CertFixtures(Path caCertPem, Path validP12, Path wrongHostP12, Path untrustedP12) {

        static CertFixtures generate(Path dir) {
            try {
                Path caKey = dir.resolve("ca.key");
                Path caCert = dir.resolve("ca.pem");
                run("openssl", "req", "-x509", "-newkey", "rsa:2048", "-nodes",
                        "-keyout", caKey.toString(),
                        "-out", caCert.toString(),
                        "-days", "1",
                        "-subj", "/CN=ShareWise P96b Test CA");
                return new CertFixtures(
                        caCert,
                        issueSignedLeaf(dir, "valid", caKey, caCert, "IP:127.0.0.1,DNS:localhost"),
                        issueSignedLeaf(dir, "wrong-host", caKey, caCert, "DNS:wrong-host.invalid"),
                        generateSelfSignedLeaf(dir, "untrusted", "IP:127.0.0.1,DNS:localhost"));
            } catch (Exception ex) {
                throw new IllegalStateException("Failed to generate TLS test certs", ex);
            }
        }

        private static Path issueSignedLeaf(Path dir, String name, Path caKey, Path caCert, String san)
                throws Exception {
            Path key = dir.resolve(name + ".key");
            Path csr = dir.resolve(name + ".csr");
            Path cert = dir.resolve(name + ".pem");
            Path ext = dir.resolve(name + ".ext");
            Path p12 = dir.resolve(name + ".p12");
            Files.writeString(ext,
                    "subjectAltName=" + san + "\nbasicConstraints=CA:FALSE\nkeyUsage=digitalSignature,keyEncipherment\nextendedKeyUsage=serverAuth\n");
            run("openssl", "req", "-newkey", "rsa:2048", "-nodes",
                    "-keyout", key.toString(), "-out", csr.toString(), "-subj", "/CN=" + name + ".test");
            run("openssl", "x509", "-req", "-in", csr.toString(), "-CA", caCert.toString(), "-CAkey", caKey.toString(),
                    "-CAcreateserial", "-out", cert.toString(), "-days", "1", "-extfile", ext.toString());
            run("openssl", "pkcs12", "-export", "-inkey", key.toString(), "-in", cert.toString(),
                    "-out", p12.toString(), "-passout", "pass:" + new String(STORE_PASSWORD));
            return p12;
        }

        private static Path generateSelfSignedLeaf(Path dir, String name, String san) throws Exception {
            Path key = dir.resolve(name + ".key");
            Path cert = dir.resolve(name + ".pem");
            Path p12 = dir.resolve(name + ".p12");
            run("openssl", "req", "-x509", "-newkey", "rsa:2048", "-nodes",
                    "-keyout", key.toString(), "-out", cert.toString(), "-days", "1",
                    "-subj", "/CN=untrusted.test", "-addext", "subjectAltName=" + san);
            run("openssl", "pkcs12", "-export", "-inkey", key.toString(), "-in", cert.toString(),
                    "-out", p12.toString(), "-passout", "pass:" + new String(STORE_PASSWORD));
            return p12;
        }

        private static void run(String... command) throws Exception {
            Process process = new ProcessBuilder(command).redirectErrorStream(true).start();
            String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
            int exit = process.waitFor();
            if (exit != 0) {
                throw new IllegalStateException("Command failed (" + exit + "): " + String.join(" ", command) + "\n" + output);
            }
        }
    }

    private static final class HttpsMockTarget implements AutoCloseable {
        private static final Pattern EVENT_ID_PATTERN = Pattern.compile("\"eventId\"\\s*:\\s*\"([^\"]+)\"");
        private static final Pattern GROUP_ID_PATTERN = Pattern.compile("\"groupId\"\\s*:\\s*\"([^\"]+)\"");

        private final HttpsServer server;
        private final ExecutorService executor;
        private final int port;

        private HttpsMockTarget(HttpsServer server, ExecutorService executor) {
            this.server = server;
            this.executor = executor;
            this.port = server.getAddress().getPort();
        }

        static HttpsMockTarget start(Path p12Path) {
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
                server.createContext("/", exchange -> {
                    String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
                    Matcher eventMatcher = EVENT_ID_PATTERN.matcher(body);
                    Matcher groupMatcher = GROUP_ID_PATTERN.matcher(body);
                    String eventId = eventMatcher.find() ? eventMatcher.group(1) : "";
                    String groupId = groupMatcher.find() ? groupMatcher.group(1) : "";
                    byte[] out = ("{\"eventId\":\"" + eventId + "\",\"groupId\":\"" + groupId + "\",\"outcome\":\"COMMITTED\"}")
                            .getBytes(StandardCharsets.UTF_8);
                    exchange.getResponseHeaders().set("Content-Type", "application/json");
                    exchange.getResponseHeaders().set("Cache-Control", "no-store");
                    exchange.sendResponseHeaders(200, out.length);
                    try (OutputStream stream = exchange.getResponseBody()) {
                        stream.write(out);
                    }
                });
                server.start();
                return new HttpsMockTarget(server, executor);
            } catch (Exception ex) {
                throw new IllegalStateException("Failed to start HTTPS mock target", ex);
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

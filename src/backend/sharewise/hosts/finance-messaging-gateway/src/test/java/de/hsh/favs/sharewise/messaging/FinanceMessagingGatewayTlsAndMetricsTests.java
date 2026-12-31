package de.hsh.favs.sharewise.messaging;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.sun.net.httpserver.HttpExchange;
import de.hsh.favs.sharewise.shared.infra.http.InterServiceHttpClient;
import de.hsh.favs.sharewise.testsupport.security.HttpsTestMaterial;
import java.io.IOException;
import java.net.ServerSocket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Map;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/**
 * Component tests covering P96B-T09 and D8: verified outbound HTTPS, fail-closed startup without
 * signing material, management-port probes without a broker, bounded Micrometer tags and log/metric
 * redaction.
 */
@ExtendWith(OutputCaptureExtension.class)
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.DEFINED_PORT,
        classes = FinanceMessagingGatewayApplication.class)
class FinanceMessagingGatewayTlsAndMetricsTests {

    private static final String PREFIX = "sharewise.messaging-gateway.";
    private static final String EVENT_ID = "01936f8a-7b1c-7d2e-8f3a-0123456789c1";
    private static final String GROUP_ID_V7 = "01936f8a-7b1c-7d2e-8f3a-0123456789c5";
    private static final String USER_ID = "550e8400-e29b-41d4-a716-446655440000";
    private static final String BROKER_PASSWORD = "broker-password-p96b-t09";
    private static final int MANAGEMENT_PORT = findFreePort();

    @TempDir
    static Path directory;
    private static GatewayTestMaterial material;
    private static MockFinance finance;
    private static volatile String bearer;

    private final HttpClient managementClient = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(2))
            .build();

    @Autowired
    private ProjectionDeliveryService deliveryService;

    @DynamicPropertySource
    static void configure(DynamicPropertyRegistry registry) throws Exception {
        material = GatewayTestMaterial.provision(directory);
        finance = MockFinance.start(material.https(), FinanceMessagingGatewayTlsAndMetricsTests::commit);
        int closedPort = findFreePort();
        registry.add(PREFIX + "management-port", () -> MANAGEMENT_PORT);
        registry.add(PREFIX + "finance-base-url", finance::baseUrl);
        registry.add(PREFIX + "transport-trust-anchor-file", material.https()::transportAnchor);
        registry.add(PREFIX + "credential.trust-anchor-file", material.credential()::trustAnchorFile);
        registry.add(PREFIX + "credential.signing-certificate-file", material.credential()::signingCertificateFile);
        registry.add(PREFIX + "credential.signing-key-file", material.credential()::signingKeyFile);
        registry.add(PREFIX + "broker.host", () -> "localhost");
        registry.add(PREFIX + "broker.port", () -> closedPort);
        registry.add(PREFIX + "broker.username", () -> "finance-messaging-gateway");
        registry.add(PREFIX + "broker.password", () -> BROKER_PASSWORD);
        registry.add(PREFIX + "broker.allow-plaintext", () -> true);
    }

    private static void commit(HttpExchange exchange) throws IOException {
        bearer = exchange.getRequestHeaders().getFirst("Authorization").substring("Bearer ".length());
        MockFinance.commit(exchange);
    }

    @AfterAll
    static void tearDown() {
        finance.close();
    }

    private static IncomingGroupMessage message(String body) {
        return new IncomingGroupMessage(
                GroupFact.TYPE_MEMBER_ADDED_V1,
                EVENT_ID,
                "application/json",
                "sharewise-groups",
                "broker-user",
                Map.of(),
                body.getBytes(StandardCharsets.UTF_8));
    }

    private static IncomingGroupMessage validMessage() {
        return message("{\"eventId\":\"" + EVENT_ID
                + "\",\"groupId\":\"" + GROUP_ID_V7
                + "\",\"userId\":\"" + USER_ID
                + "\",\"membershipRevision\":11"
                + ",\"occurredAt\":\"2026-12-25T12:00:00Z\"}");
    }

    @Test
    void refusesATargetWithAnotherNameOrAnUntrustedCertificate() throws Exception {
        for (String hostname : new String[] {"wrong-host.invalid", "localhost"}) {
            HttpsTestMaterial server = HttpsTestMaterial.provision(
                    Files.createDirectory(directory.resolve("server-" + hostname)), hostname);
            // The first server is trusted but has another name; the second has an unknown CA.
            GatewayTestMaterial client = "localhost".equals(hostname) ? material
                    : new GatewayTestMaterial(server, material.credentialCa(), material.credential());
            try (MockFinance other = MockFinance.start(server, MockFinance::commit);
                 InterServiceHttpClient transport = client.transport(other.baseUrl(), Duration.ofSeconds(5))) {
                ProjectionDeliveryService service = new ProjectionDeliveryService(
                        new StrictGroupFactDecoder(), new FinanceProjectionHttpClient(transport));
                assertThat(service.deliver(validMessage()))
                        .isEqualTo(new DeliveryDecision.RetryTransient(null, "tls"));
            }
        }
    }

    @Test
    void p96bT09VerifiesProbesBoundedMetricsAndRedaction(CapturedOutput output) throws Exception {
        assertThat(deliveryService.deliver(validMessage()))
                .isEqualTo(new DeliveryDecision.Acknowledge(200, "COMMITTED"));
        assertThat(deliveryService.deliver(message("{bad")))
                .isEqualTo(new DeliveryDecision.DeadLetter(null, "malformed_json"));

        // Without its broker the process lives but is not ready.
        HttpResponse<String> liveness = getManagement("/actuator/health/liveness");
        assertThat(liveness.statusCode()).isEqualTo(200);
        assertThat(liveness.body()).contains("\"UP\"");

        HttpResponse<String> readiness = getManagement("/actuator/health/readiness");
        assertThat(readiness.statusCode()).isEqualTo(503);

        HttpResponse<String> consumers = getManagement("/actuator/metrics/sharewise.messaging.consumers");
        assertThat(consumers.statusCode()).isEqualTo(200);
        assertThat(consumers.body()).contains("\"value\":0.0");

        HttpResponse<String> deliveries = getManagement("/actuator/metrics/sharewise.messaging.deliveries");
        assertThat(deliveries.statusCode()).isEqualTo(200);
        assertThat(deliveries.body())
                .contains("\"event_type\"")
                .contains("\"decision\"")
                .contains("\"http_status_class\"")
                .contains("\"reason\"")
                .doesNotContain("groupId")
                .doesNotContain("userId")
                .doesNotContain("eventId")
                .doesNotContain(GROUP_ID_V7)
                .doesNotContain(USER_ID)
                .doesNotContain(EVENT_ID)
                .doesNotContain(bearer);

        HttpResponse<String> decodeFailures = getManagement("/actuator/metrics/sharewise.messaging.decode.failures");
        assertThat(decodeFailures.statusCode()).isEqualTo(200);
        assertThat(decodeFailures.body())
                .contains("\"event_type\"")
                .contains("\"reason\"")
                .contains("malformed_json");

        String logs = output.getAll();
        assertThat(logs)
                .doesNotContain(bearer)
                .doesNotContain(BROKER_PASSWORD)
                .doesNotContain(GROUP_ID_V7)
                .doesNotContain(USER_ID)
                .doesNotContain(EVENT_ID);
    }

    @Test
    void failsClosedWithoutUsableSigningMaterial() {
        new ApplicationContextRunner()
                .withUserConfiguration(MessagingGatewayConfiguration.class)
                .withPropertyValues(
                        PREFIX + "management-port=8082",
                        PREFIX + "finance-base-url=https://finance.internal:8443",
                        PREFIX + "transport-trust-anchor-file=" + material.https().transportAnchor(),
                        PREFIX + "credential.trust-anchor-file=" + material.credential().trustAnchorFile(),
                        PREFIX + "credential.signing-certificate-file=" + directory.resolve("absent.pem"),
                        PREFIX + "credential.signing-key-file=" + material.credential().signingKeyFile(),
                        PREFIX + "broker.host=rabbitmq",
                        PREFIX + "broker.username=user",
                        PREFIX + "broker.password=password",
                        PREFIX + "broker.allow-plaintext=true")
                .run(context -> {
                    assertThat(context).hasFailed();
                    assertThat(context.getStartupFailure())
                            .hasStackTraceContaining("JWT signing material is unavailable");
                });
    }

    @Test
    void refusesADeploymentThatTheSigningCertificateDoesNotName() {
        MessagingGatewayProperties.Credential certified = material.credential();
        MessagingGatewayProperties.Credential other = new MessagingGatewayProperties.Credential(
                "finance-messaging-gateway-other", certified.trustAnchorFile(), certified.signingCertificateFile(),
                certified.signingKeyFile());
        assertThatThrownBy(() -> MessagingGatewayConfiguration.transport(finance.baseUrl(),
                material.https().transportAnchor(), other, Duration.ofSeconds(2), Duration.ofSeconds(5), 1))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("finance-messaging-gateway-other")
                .hasMessageContaining("'finance-messaging-gateway-main'");
    }

    private HttpResponse<String> getManagement(String path) throws Exception {
        HttpRequest request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + MANAGEMENT_PORT + path))
                .timeout(Duration.ofSeconds(2))
                .GET()
                .build();
        return managementClient.send(request, HttpResponse.BodyHandlers.ofString());
    }

    private static int findFreePort() {
        try (ServerSocket socket = new ServerSocket(0)) {
            socket.setReuseAddress(true);
            return socket.getLocalPort();
        } catch (IOException ex) {
            throw new IllegalStateException("Failed to allocate free test port", ex);
        }
    }
}

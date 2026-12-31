package de.hsh.favs.sharewise.messaging;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * Component tests for {@link ProjectionDeliveryService} and {@link FinanceProjectionHttpClient}
 * against an in-process mock Finance HTTP server covering P96B-T02 (no HTTP call), T03, T04, T05 and T06.
 */
class ProjectionDeliveryComponentTests {

    private static final String EVENT_ID = "01936f8a-7b1c-7d2e-8f3a-0123456789a1";
    private static final String GROUP_ID_V7 = "01936f8a-7b1c-7d2e-8f3a-0123456789a5";
    private static final String OTHER_EVENT_ID = "01936f8a-7b1c-7d2e-8f3a-0123456789b2";
    private static final String OTHER_GROUP_ID_V7 = "01936f8a-7b1c-7d2e-8f3a-0123456789b6";
    private static final String USER_ID = "550e8400-e29b-41d4-a716-446655440000";
    private static final String OCCURRED_AT = "2026-12-25T12:00:00Z";
    private static final String SERVICE_TOKEN = "service-jwt-for-finance-messaging-gateway";

    private record RecordedRequest(
            String method,
            String path,
            String authorization,
            String attestation,
            String cookie,
            String contentType,
            String body) {
    }

    private HttpServer server;
    private URI baseUri;
    private final List<RecordedRequest> recorded = new CopyOnWriteArrayList<>();
    private final AtomicInteger statusRef = new AtomicInteger(200);
    private final AtomicReference<String> responseBodyRef = new AtomicReference<>("");
    private final AtomicReference<Long> delayMillisRef = new AtomicReference<>(0L);
    private ProjectionDeliveryService service;

    @BeforeEach
    void setUp() throws IOException {
        recorded.clear();
        statusRef.set(200);
        responseBodyRef.set(successJson(EVENT_ID, GROUP_ID_V7, "COMMITTED"));
        delayMillisRef.set(0L);

        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", this::handle);
        server.start();
        baseUri = URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/");

        FinanceProjectionHttpClient client = new FinanceProjectionHttpClient(
                baseUri,
                Duration.ofSeconds(2),
                Duration.ofMillis(400),
                true,
                () -> SERVICE_TOKEN);
        service = new ProjectionDeliveryService(new StrictGroupFactDecoder(), client);
    }

    @AfterEach
    void tearDown() {
        if (server != null) {
            server.stop(0);
        }
    }

    private void handle(HttpExchange exchange) throws IOException {
        byte[] bodyBytes = exchange.getRequestBody().readAllBytes();
        recorded.add(new RecordedRequest(
                exchange.getRequestMethod(),
                exchange.getRequestURI().getRawPath(),
                exchange.getRequestHeaders().getFirst("Authorization"),
                exchange.getRequestHeaders().getFirst("ShareWise-Attestation"),
                exchange.getRequestHeaders().getFirst("Cookie"),
                exchange.getRequestHeaders().getFirst("Content-Type"),
                new String(bodyBytes, StandardCharsets.UTF_8)));

        long delay = delayMillisRef.get();
        if (delay > 0L) {
            try {
                Thread.sleep(delay);
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
            }
        }

        byte[] out = responseBodyRef.get().getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "application/json");
        exchange.getResponseHeaders().set("Cache-Control", "no-store");
        exchange.sendResponseHeaders(statusRef.get(), out.length);
        try (OutputStream stream = exchange.getResponseBody()) {
            stream.write(out);
        }
    }

    private static String successJson(String eventId, String groupId, String outcome) {
        return "{\"eventId\":\"" + eventId + "\",\"groupId\":\"" + groupId + "\",\"outcome\":\"" + outcome + "\"}";
    }

    private static IncomingGroupMessage validCreatedMessage() {
        String json = "{\"eventId\":\"" + EVENT_ID
                + "\",\"groupId\":\"" + GROUP_ID_V7
                + "\",\"occurredAt\":\"" + OCCURRED_AT + "\"}";
        return new IncomingGroupMessage(
                GroupFact.TYPE_GROUP_CREATED_V1,
                EVENT_ID,
                "application/json",
                "sharewise-groups",
                "broker-user",
                Map.of(),
                json.getBytes(StandardCharsets.UTF_8));
    }

    private static IncomingGroupMessage validMemberMessage(String type, long revision) {
        String json = "{\"eventId\":\"" + EVENT_ID
                + "\",\"groupId\":\"" + GROUP_ID_V7
                + "\",\"userId\":\"" + USER_ID
                + "\",\"membershipRevision\":" + revision
                + ",\"occurredAt\":\"" + OCCURRED_AT + "\"}";
        return new IncomingGroupMessage(
                type,
                EVENT_ID,
                "application/json",
                "sharewise-groups",
                "broker-user",
                Map.of(),
                json.getBytes(StandardCharsets.UTF_8));
    }

    @Test
    void p96bT02UndecodableMessageDeadLettersWithoutHttpCall() {
        IncomingGroupMessage bad = new IncomingGroupMessage(
                GroupFact.TYPE_GROUP_CREATED_V1,
                EVENT_ID,
                "application/json",
                "sharewise-groups",
                "broker-user",
                Map.of(),
                "{bad".getBytes(StandardCharsets.UTF_8));
        DeliveryDecision decision = service.deliver(bad);
        assertThat(decision).isEqualTo(new DeliveryDecision.DeadLetter(null, "malformed_json"));
        assertThat(recorded).isEmpty();
    }

    @Test
    void p96bT03AcknowledgesCorrelatedCommittedAndNoOpForAllThreeTypes() {
        responseBodyRef.set(successJson(EVENT_ID, GROUP_ID_V7, "COMMITTED"));
        assertThat(service.deliver(validCreatedMessage()))
                .isEqualTo(new DeliveryDecision.Acknowledge(200, "COMMITTED"));

        responseBodyRef.set(successJson(EVENT_ID, GROUP_ID_V7, "NO_OP"));
        assertThat(service.deliver(validMemberMessage(GroupFact.TYPE_MEMBER_ADDED_V1, 3000000000L)))
                .isEqualTo(new DeliveryDecision.Acknowledge(200, "NO_OP"));

        responseBodyRef.set(successJson(EVENT_ID, GROUP_ID_V7, "COMMITTED"));
        assertThat(service.deliver(validMemberMessage(GroupFact.TYPE_MEMBER_REMOVED_V1, 3000000001L)))
                .isEqualTo(new DeliveryDecision.Acknowledge(200, "COMMITTED"));

        assertThat(recorded).hasSize(3);
        assertThat(recorded.get(0).path()).isEqualTo("/api/finance/v1/groups/" + GROUP_ID_V7 + "/internal/events/group-created");
        assertThat(recorded.get(1).path()).isEqualTo("/api/finance/v1/groups/" + GROUP_ID_V7 + "/internal/events/member-added");
        assertThat(recorded.get(2).path()).isEqualTo("/api/finance/v1/groups/" + GROUP_ID_V7 + "/internal/events/member-removed");

        for (RecordedRequest req : recorded) {
            assertThat(req.method()).isEqualTo("POST");
            assertThat(req.authorization()).isEqualTo("Bearer " + SERVICE_TOKEN);
            assertThat(req.attestation()).isNull();
            assertThat(req.cookie()).isNull();
            assertThat(req.contentType()).isEqualTo("application/json");
        }
        assertThat(recorded.get(1).body()).contains("\"membershipRevision\":3000000000");
        assertThat(recorded.get(1).body()).doesNotContain("\"membershipRevision\":\"3000000000\"");
    }

    @Test
    void p96bT04RetriesOnUncorrelatedOrMalformedSuccessResponses() {
        List<String> invalidBodies = List.of(
                successJson(OTHER_EVENT_ID, GROUP_ID_V7, "COMMITTED"),
                successJson(EVENT_ID, OTHER_GROUP_ID_V7, "COMMITTED"),
                successJson(EVENT_ID, GROUP_ID_V7, "MAYBE"),
                "not-json",
                "",
                "{\"eventId\":\"" + EVENT_ID + "\",\"groupId\":\"" + GROUP_ID_V7
                        + "\",\"outcome\":\"COMMITTED\",\"extra\":\"x\"}");
        for (String body : invalidBodies) {
            recorded.clear();
            statusRef.set(200);
            responseBodyRef.set(body);
            DeliveryDecision decision = service.deliver(validCreatedMessage());
            assertThat(decision).isInstanceOf(DeliveryDecision.RetryTransient.class);
            assertThat(((DeliveryDecision.RetryTransient) decision).httpStatus()).isEqualTo(200);
            assertThat(recorded).hasSize(1);
        }

        recorded.clear();
        statusRef.set(201);
        responseBodyRef.set(successJson(EVENT_ID, GROUP_ID_V7, "COMMITTED"));
        assertThat(service.deliver(validCreatedMessage()))
                .isEqualTo(new DeliveryDecision.RetryTransient(201, "unexpected_2xx_status"));
        assertThat(recorded).hasSize(1);
    }

    @ParameterizedTest
    @ValueSource(ints = {401, 403, 404, 429, 500, 502, 503, 504})
    void p96bT05RetriesExactlyOnceForTransientAndConfigErrors(int status) {
        statusRef.set(status);
        String code = switch (status) {
            case 404 -> "route_not_found";
            case 503 -> "finance_shard_unavailable";
            case 504 -> "finance_shard_timeout";
            default -> "error_" + status;
        };
        responseBodyRef.set("{\"status\":" + status + ",\"code\":\"" + code + "\"}");

        DeliveryDecision decision = service.deliver(validCreatedMessage());
        assertThat(decision).isInstanceOf(DeliveryDecision.RetryTransient.class);
        assertThat(((DeliveryDecision.RetryTransient) decision).httpStatus()).isEqualTo(status);
        assertThat(recorded).hasSize(1);
    }

    @Test
    void p96bT05RetriesOnceOnReadTimeoutAndConnectFailure() throws IOException {
        statusRef.set(200);
        responseBodyRef.set(successJson(EVENT_ID, GROUP_ID_V7, "COMMITTED"));
        delayMillisRef.set(900L);

        DeliveryDecision timeoutDecision = service.deliver(validCreatedMessage());
        assertThat(timeoutDecision).isEqualTo(new DeliveryDecision.RetryTransient(null, "timeout"));
        assertThat(recorded).hasSize(1);

        int closedPort;
        try (ServerSocket socket = new ServerSocket(0)) {
            closedPort = socket.getLocalPort();
        }
        FinanceProjectionHttpClient closedClient = new FinanceProjectionHttpClient(
                URI.create("http://127.0.0.1:" + closedPort),
                Duration.ofMillis(500),
                Duration.ofMillis(500),
                true,
                () -> SERVICE_TOKEN);
        ProjectionDeliveryService closedService = new ProjectionDeliveryService(
                new StrictGroupFactDecoder(), closedClient);
        assertThat(closedService.deliver(validCreatedMessage()))
                .isEqualTo(new DeliveryDecision.RetryTransient(null, "connect_failure"));
    }

    @Test
    void p96bT06DeadLettersPermanentRejectionsAndKeepsOriginalMessageIntact() {
        IncomingGroupMessage original = validMemberMessage(GroupFact.TYPE_MEMBER_ADDED_V1, 7L);
        byte[] expectedBody = original.body();

        statusRef.set(400);
        responseBodyRef.set("{\"status\":400,\"code\":\"validation_failed\"}");
        assertThat(service.deliver(original))
                .isEqualTo(new DeliveryDecision.DeadLetter(400, "validation_failed"));

        statusRef.set(400);
        responseBodyRef.set("{\"status\":400,\"code\":\"invalid_routing_path\"}");
        assertThat(service.deliver(original))
                .isEqualTo(new DeliveryDecision.DeadLetter(400, "invalid_routing_path"));

        statusRef.set(422);
        responseBodyRef.set("{\"status\":422,\"code\":\"unprocessable\"}");
        assertThat(service.deliver(original))
                .isEqualTo(new DeliveryDecision.DeadLetter(422, "unprocessable"));

        assertThat(original.messageId()).isEqualTo(EVENT_ID);
        assertThat(original.type()).isEqualTo(GroupFact.TYPE_MEMBER_ADDED_V1);
        assertThat(original.appId()).isEqualTo("sharewise-groups");
        assertThat(original.contentType()).isEqualTo("application/json");
        assertThat(original.userId()).isEqualTo("broker-user");
        assertThat(original.body()).isEqualTo(expectedBody);
    }

    @Test
    void rejectsPlaintextHttpBaseUriWithoutFlagAndBlankServiceCredential() {
        assertThatThrownBy(() -> new FinanceProjectionHttpClient(
                URI.create("http://finance.internal:8080"),
                Duration.ofSeconds(1),
                Duration.ofSeconds(1),
                false,
                () -> SERVICE_TOKEN))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("plaintext");

        FinanceProjectionHttpClient noTokenClient = new FinanceProjectionHttpClient(
                baseUri,
                Duration.ofSeconds(1),
                Duration.ofSeconds(1),
                true,
                () -> "  ");
        ProjectionDeliveryService noTokenService = new ProjectionDeliveryService(
                new StrictGroupFactDecoder(), noTokenClient);
        assertThat(noTokenService.deliver(validCreatedMessage()))
                .isEqualTo(new DeliveryDecision.RetryTransient(null, "missing_service_credential"));
        assertThat(recorded).isEmpty();
    }
}

package de.hsh.favs.sharewise.messaging;

import static org.assertj.core.api.Assertions.assertThat;

import com.sun.net.httpserver.HttpExchange;
import de.hsh.favs.sharewise.shared.infra.http.InterServiceHttpClient;
import de.hsh.favs.sharewise.shared.infra.security.JwtCredentialProfile;
import de.hsh.favs.sharewise.shared.infra.security.VerifiedJwtCredentialCandidate;
import de.hsh.favs.sharewise.shared.infra.web.DelegatedAuthorizationTransport;
import java.io.IOException;
import java.net.ServerSocket;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * Component tests for {@link ProjectionDeliveryService} and {@link FinanceProjectionHttpClient}
 * against an in-process mock Finance HTTPS server covering P96B-T02 (no HTTP call), T03, T04, T05 and T06.
 */
class ProjectionDeliveryComponentTests {

    private static final String EVENT_ID = "01936f8a-7b1c-7d2e-8f3a-0123456789a1";
    private static final String GROUP_ID_V7 = "01936f8a-7b1c-7d2e-8f3a-0123456789a5";
    private static final String OTHER_EVENT_ID = "01936f8a-7b1c-7d2e-8f3a-0123456789b2";
    private static final String OTHER_GROUP_ID_V7 = "01936f8a-7b1c-7d2e-8f3a-0123456789b6";
    private static final String USER_ID = "550e8400-e29b-41d4-a716-446655440000";
    private static final String OCCURRED_AT = "2026-12-25T12:00:00Z";

    private record RecordedRequest(
            String method,
            String path,
            String authorization,
            String delegated,
            String attestation,
            String cookie,
            String contentType,
            String body) {
    }

    @TempDir
    static Path directory;
    private static GatewayTestMaterial material;

    private final List<RecordedRequest> recorded = new CopyOnWriteArrayList<>();
    private volatile int status = 200;
    private volatile String contentType = "application/json";
    private volatile String responseBody = "";
    private volatile long delayMillis;
    private MockFinance server;
    private InterServiceHttpClient transport;
    private ProjectionDeliveryService service;

    @BeforeAll
    static void provision() throws Exception {
        material = GatewayTestMaterial.provision(directory);
    }

    @BeforeEach
    void setUp() throws Exception {
        server = MockFinance.start(material.https(), this::handle);
        transport = material.transport(server.baseUrl(), Duration.ofSeconds(5));
        service = service(transport);
    }

    @AfterEach
    void tearDown() {
        transport.close();
        server.close();
    }

    private static ProjectionDeliveryService service(InterServiceHttpClient transport) {
        return new ProjectionDeliveryService(new StrictGroupFactDecoder(), new FinanceProjectionHttpClient(transport));
    }

    private void handle(HttpExchange exchange) throws IOException {
        recorded.add(new RecordedRequest(
                exchange.getRequestMethod(),
                exchange.getRequestURI().getRawPath(),
                exchange.getRequestHeaders().getFirst("Authorization"),
                exchange.getRequestHeaders().getFirst(DelegatedAuthorizationTransport.HEADER),
                exchange.getRequestHeaders().getFirst("ShareWise-Attestation"),
                exchange.getRequestHeaders().getFirst("Cookie"),
                exchange.getRequestHeaders().getFirst("Content-Type"),
                new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8)));
        try {
            Thread.sleep(delayMillis);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
        }
        MockFinance.respond(exchange, status, contentType, responseBody);
    }

    private void answerProblem(int problemStatus, String code) {
        status = problemStatus;
        contentType = "application/problem+json";
        responseBody = "{\"status\":" + problemStatus + ",\"code\":\"" + code + "\"}";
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
        responseBody = successJson(EVENT_ID, GROUP_ID_V7, "COMMITTED");
        assertThat(service.deliver(validCreatedMessage()))
                .isEqualTo(new DeliveryDecision.Acknowledge(200, "COMMITTED"));

        responseBody = successJson(EVENT_ID, GROUP_ID_V7, "NO_OP");
        assertThat(service.deliver(validMemberMessage(GroupFact.TYPE_MEMBER_ADDED_V1, 3000000000L)))
                .isEqualTo(new DeliveryDecision.Acknowledge(200, "NO_OP"));

        responseBody = successJson(EVENT_ID, GROUP_ID_V7, "COMMITTED");
        assertThat(service.deliver(validMemberMessage(GroupFact.TYPE_MEMBER_REMOVED_V1, 3000000001L)))
                .isEqualTo(new DeliveryDecision.Acknowledge(200, "COMMITTED"));

        assertThat(recorded).hasSize(3);
        assertThat(recorded.get(0).path()).isEqualTo("/api/finance/v1/groups/" + GROUP_ID_V7 + "/internal/events/group-created");
        assertThat(recorded.get(1).path()).isEqualTo("/api/finance/v1/groups/" + GROUP_ID_V7 + "/internal/events/member-added");
        assertThat(recorded.get(2).path()).isEqualTo("/api/finance/v1/groups/" + GROUP_ID_V7 + "/internal/events/member-removed");

        for (RecordedRequest req : recorded) {
            assertThat(req.method()).isEqualTo("POST");
            assertThat(req.authorization()).startsWith("Bearer ");
            VerifiedJwtCredentialCandidate verified =
                    material.verifier().verify(req.authorization().substring("Bearer ".length()));
            assertThat(verified.kind()).isEqualTo(JwtCredentialProfile.Kind.SERVICE);
            assertThat(req.delegated()).isNull();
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
            status = 200;
            responseBody = body;
            DeliveryDecision decision = service.deliver(validCreatedMessage());
            assertThat(decision).isInstanceOf(DeliveryDecision.RetryTransient.class);
            assertThat(((DeliveryDecision.RetryTransient) decision).httpStatus()).isEqualTo(200);
            assertThat(recorded).hasSize(1);
        }

        recorded.clear();
        status = 201;
        responseBody = successJson(EVENT_ID, GROUP_ID_V7, "COMMITTED");
        assertThat(service.deliver(validCreatedMessage()))
                .isEqualTo(new DeliveryDecision.RetryTransient(201, "unexpected_2xx_status"));
        assertThat(recorded).hasSize(1);
    }

    @ParameterizedTest
    @ValueSource(ints = {401, 403, 404, 429, 500, 502, 503, 504})
    void p96bT05RetriesExactlyOnceForTransientAndConfigErrors(int problemStatus) {
        String code = switch (problemStatus) {
            case 401 -> "invalid_credential";
            case 403 -> "access_denied";
            case 404 -> "route_not_found";
            case 503 -> "finance_shard_unavailable";
            case 504 -> "finance_shard_timeout";
            default -> "error_" + problemStatus;
        };
        // An unknown code never reaches the logs or the decision.
        String reason = switch (problemStatus) {
            case 401, 403, 404, 503, 504 -> code;
            default -> "http_" + problemStatus;
        };
        answerProblem(problemStatus, code);

        assertThat(service.deliver(validCreatedMessage()))
                .isEqualTo(new DeliveryDecision.RetryTransient(problemStatus, reason));
        assertThat(recorded).hasSize(1);
    }

    @Test
    void anUnknownCodeOfARefusedCredentialIsReplaced() throws IOException {
        answerProblem(401, "error_401");

        assertThat(service.deliver(validCreatedMessage()))
                .isEqualTo(new DeliveryDecision.RetryTransient(401, "auth_or_config_error"));
    }

    @Test
    void p96bT05RetriesOnceOnRequestTimeoutAndConnectFailure() throws IOException {
        responseBody = successJson(EVENT_ID, GROUP_ID_V7, "COMMITTED");
        delayMillis = 1500L;
        try (InterServiceHttpClient impatient = material.transport(server.baseUrl(), Duration.ofMillis(500))) {
            assertThat(service(impatient).deliver(validCreatedMessage()))
                    .isEqualTo(new DeliveryDecision.RetryTransient(null, "timeout"));
        }
        assertThat(recorded).hasSize(1);

        int closedPort;
        try (ServerSocket socket = new ServerSocket(0)) {
            closedPort = socket.getLocalPort();
        }
        try (InterServiceHttpClient closed = material.transport(
                URI.create("https://localhost:" + closedPort), Duration.ofSeconds(5))) {
            assertThat(service(closed).deliver(validCreatedMessage()))
                    .isEqualTo(new DeliveryDecision.RetryTransient(null, "transport"));
        }
    }

    @Test
    void neverForwardsAnUnsafeProblemCode() {
        answerProblem(500, "Injected Line");
        assertThat(service.deliver(validCreatedMessage()))
                .isEqualTo(new DeliveryDecision.RetryTransient(500, "http_500"));
    }

    /** A 400 that is not a problem document does not prove that Finance rejected the fact. */
    @Test
    void retriesABadRequestWithoutARecognizedProblemCode() {
        status = 400;
        contentType = "text/html";
        responseBody = "<html>proxy</html>";
        assertThat(service.deliver(validCreatedMessage()))
                .isEqualTo(new DeliveryDecision.RetryTransient(400, "http_400"));
    }

    @Test
    void p96bT06DeadLettersPermanentRejectionsAndKeepsOriginalMessageIntact() {
        IncomingGroupMessage original = validMemberMessage(GroupFact.TYPE_MEMBER_ADDED_V1, 7L);
        byte[] expectedBody = original.body();

        answerProblem(400, "validation_failed");
        assertThat(service.deliver(original))
                .isEqualTo(new DeliveryDecision.DeadLetter(400, "validation_failed"));

        answerProblem(400, "invalid_routing_path");
        assertThat(service.deliver(original))
                .isEqualTo(new DeliveryDecision.DeadLetter(400, "invalid_routing_path"));

        answerProblem(422, "unprocessable");
        assertThat(service.deliver(original))
                .isEqualTo(new DeliveryDecision.DeadLetter(422, "unprocessable_entity"));

        assertThat(original.messageId()).isEqualTo(EVENT_ID);
        assertThat(original.type()).isEqualTo(GroupFact.TYPE_MEMBER_ADDED_V1);
        assertThat(original.appId()).isEqualTo("sharewise-groups");
        assertThat(original.contentType()).isEqualTo("application/json");
        assertThat(original.userId()).isEqualTo("broker-user");
        assertThat(original.body()).isEqualTo(expectedBody);
    }
}

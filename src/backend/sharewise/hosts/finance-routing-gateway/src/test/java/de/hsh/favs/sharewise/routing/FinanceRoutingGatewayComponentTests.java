package de.hsh.favs.sharewise.routing;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.sun.net.httpserver.Headers;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import io.micrometer.core.instrument.Meter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Tag;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/**
 * Component tests covering P96A-T05–T09 and P96A-T11 against two in-process recording mock shards
 * plus a real Spring Boot host exposing public, internal and management ports.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.DEFINED_PORT)
class FinanceRoutingGatewayComponentTests {

    private static final String GROUP_A = "01900000-0000-7000-8000-000000000002";
    private static final String GROUP_B = "01900000-0000-7000-8000-00000000000c";

    private static final int PUBLIC_PORT = findFreePort();
    private static final int INTERNAL_PORT = findFreePort();
    private static final int MANAGEMENT_PORT = findFreePort();

    private static final MockShard SHARD_A = MockShard.start();
    private static final MockShard SHARD_B = MockShard.start();

    private final HttpClient client = HttpClient.newBuilder()
            .version(HttpClient.Version.HTTP_1_1)
            .followRedirects(HttpClient.Redirect.NEVER)
            .connectTimeout(Duration.ofSeconds(2))
            .build();

    @Autowired
    private CircuitBreakerRegistry circuitBreakerRegistry;

    @Autowired
    private MeterRegistry meterRegistry;

    @DynamicPropertySource
    static void configureGateway(DynamicPropertyRegistry registry) {
        registry.add("sharewise.routing.public-port", () -> PUBLIC_PORT);
        registry.add("sharewise.routing.internal-port", () -> INTERNAL_PORT);
        registry.add("sharewise.routing.management-port", () -> MANAGEMENT_PORT);
        registry.add("sharewise.routing.allow-plaintext-upstreams", () -> true);
        registry.add("sharewise.routing.shards.shard-a.base-uri", SHARD_A::baseUri);
        registry.add("sharewise.routing.shards.shard-b.base-uri", SHARD_B::baseUri);
        registry.add("sharewise.routing.resilience.connect-timeout", () -> "500ms");
        registry.add("sharewise.routing.resilience.read-timeout", () -> "350ms");
        registry.add("sharewise.routing.resilience.bulkhead-max-concurrent-calls", () -> 4);
        registry.add("sharewise.routing.resilience.circuit-breaker-failure-rate-threshold", () -> 50.0);
        registry.add("sharewise.routing.resilience.circuit-breaker-minimum-number-of-calls", () -> 4);
        registry.add("sharewise.routing.resilience.circuit-breaker-sliding-window-size", () -> 4);
        registry.add("sharewise.routing.resilience.circuit-breaker-wait-duration-in-open-state", () -> "400ms");
        registry.add("sharewise.routing.resilience.circuit-breaker-permitted-number-of-calls-in-half-open-state", () -> 2);

        String hex = "0123456789abcdef";
        for (int index = 0; index < hex.length(); index++) {
            int captured = index;
            registry.add("sharewise.routing.partitions[" + index + "].suffix",
                    () -> String.valueOf(hex.charAt(captured)));
            registry.add("sharewise.routing.partitions[" + index + "].shard",
                    () -> captured < 8 ? "shard-a" : "shard-b");
        }
    }

    @BeforeEach
    void resetState() {
        SHARD_A.reset();
        SHARD_B.reset();
        circuitBreakerRegistry.circuitBreaker("shard-a").reset();
        circuitBreakerRegistry.circuitBreaker("shard-b").reset();
    }

    @AfterAll
    static void stopShards() {
        SHARD_A.close();
        SHARD_B.close();
    }

    @Test
    void p96aT05ForwardsMethodsPathQueryBodyCredentialsAndRemovesHopByHopHeaders() throws Exception {
        SHARD_A.setHandler(exchange -> {
            Headers responseHeaders = exchange.getResponseHeaders();
            responseHeaders.set("Content-Type", "application/json;charset=UTF-8");
            responseHeaders.set("Cache-Control", "private, max-age=30");
            responseHeaders.set("WWW-Authenticate", "Bearer realm=\"sharewise\"");
            responseHeaders.set("Keep-Alive", "timeout=5");
            responseHeaders.set("Proxy-Authenticate", "Basic realm=\"proxy\"");
            responseHeaders.set("Trailer", "X-Trailer");
            byte[] body = ("{\"method\":\"" + exchange.getRequestMethod() + "\"}").getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(201, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });

        String[] methods = {"GET", "POST", "PUT", "DELETE"};
        for (String method : methods) {
            SHARD_A.clearRecorded();
            SHARD_B.clearRecorded();
            String payload = "GET".equals(method) ? "" : "{\"amount\":4200,\"note\":\"caf\\u00e9\"}";
            String pathAndQuery = "/api/finance/v1/groups/" + GROUP_A + "/expenses?filter=a%20b&rev=7";
            HttpRequest.Builder requestBuilder = HttpRequest.newBuilder()
                    .uri(URI.create("http://127.0.0.1:" + PUBLIC_PORT + pathAndQuery))
                    .header("Authorization", "Bearer test-jwt-value")
                    .header("ShareWise-Attestation", "attestation-value")
                    .header("Accept", "application/json")
                    .header("X-Correlation-Id", "corr-123")
                    .header("TE", "trailers")
                    .method(method, "GET".equals(method)
                            ? HttpRequest.BodyPublishers.noBody()
                            : HttpRequest.BodyPublishers.ofString(payload, StandardCharsets.UTF_8));
            if (!"GET".equals(method)) {
                requestBuilder.header("Content-Type", "application/json");
            }
            HttpResponse<String> response = client.send(requestBuilder.build(), HttpResponse.BodyHandlers.ofString());

            assertEquals(201, response.statusCode(), "method=" + method);
            assertEquals("{\"method\":\"" + method + "\"}", response.body());
            assertEquals("application/json;charset=UTF-8", response.headers().firstValue("Content-Type").orElse(null));
            assertEquals("private, max-age=30", response.headers().firstValue("Cache-Control").orElse(null));
            assertEquals("Bearer realm=\"sharewise\"", response.headers().firstValue("WWW-Authenticate").orElse(null));
            assertTrue(response.headers().firstValue("Keep-Alive").isEmpty());
            assertTrue(response.headers().firstValue("Proxy-Authenticate").isEmpty());
            assertTrue(response.headers().firstValue("Trailer").isEmpty());

            assertEquals(1, SHARD_A.recorded().size());
            assertEquals(0, SHARD_B.recorded().size());
            RecordedRequest recorded = SHARD_A.recorded().getFirst();
            assertEquals(method, recorded.method());
            assertEquals(pathAndQuery, recorded.rawUri());
            assertEquals(payload, recorded.body());
            assertEquals("Bearer test-jwt-value", recorded.firstHeader("Authorization"));
            assertEquals("attestation-value", recorded.firstHeader("ShareWise-Attestation"));
            assertEquals("application/json", recorded.firstHeader("Accept"));
            assertEquals("corr-123", recorded.firstHeader("X-Correlation-Id"));
            assertEquals("127.0.0.1:" + SHARD_A.port(), recorded.firstHeader("Host"));
            assertNull(recorded.firstHeader("TE"));
        }
    }

    @Test
    void doesNotFollowUpstreamRedirects() throws Exception {
        SHARD_A.setHandler(exchange -> {
            exchange.getResponseHeaders().set("Location", "http://127.0.0.1:" + SHARD_B.port() + "/elsewhere");
            exchange.sendResponseHeaders(302, -1);
            exchange.close();
        });

        HttpResponse<String> response = getPublic("/api/finance/v1/groups/" + GROUP_A + "/expenses");
        assertEquals(302, response.statusCode());
        assertEquals(1, SHARD_A.recorded().size());
        assertEquals(0, SHARD_B.recorded().size());
    }

    @Test
    void p96aT06OpensBreakerForFailingShardIsolatesHealthyShardAndRecovers() throws Exception {
        SHARD_A.respondStatic(200, "{\"ok\":true}");
        SHARD_B.respondStatic(503, "{\"error\":\"down\"}");

        for (int attempt = 0; attempt < 4; attempt++) {
            HttpResponse<String> response = getPublic("/api/finance/v1/groups/" + GROUP_B + "/expenses");
            assertEquals(503, response.statusCode());
        }
        CircuitBreaker breakerB = circuitBreakerRegistry.circuitBreaker("shard-b");
        assertEquals(CircuitBreaker.State.OPEN, breakerB.getState());
        assertEquals(CircuitBreaker.State.CLOSED, circuitBreakerRegistry.circuitBreaker("shard-a").getState());

        int callsBeforeOpen = SHARD_B.recorded().size();
        // Keep shard A concurrency within its bulkhead limit (4) while issuing sustained mixed traffic.
        try (ExecutorService healthyExecutor = Executors.newFixedThreadPool(4);
             ExecutorService failingExecutor = Executors.newFixedThreadPool(4)) {
            List<Future<HttpResponse<String>>> healthyFutures = new ArrayList<>();
            List<Future<HttpResponse<String>>> failingFutures = new ArrayList<>();
            for (int index = 0; index < 12; index++) {
                healthyFutures.add(healthyExecutor.submit(() -> getPublic("/api/finance/v1/groups/" + GROUP_A + "/expenses")));
                failingFutures.add(failingExecutor.submit(() -> getPublic("/api/finance/v1/groups/" + GROUP_B + "/expenses")));
            }
            for (Future<HttpResponse<String>> future : healthyFutures) {
                HttpResponse<String> response = future.get(5, TimeUnit.SECONDS);
                assertEquals(200, response.statusCode());
                assertEquals("{\"ok\":true}", response.body());
            }
            for (Future<HttpResponse<String>> future : failingFutures) {
                HttpResponse<String> response = future.get(5, TimeUnit.SECONDS);
                assertEquals(503, response.statusCode());
                assertTrue(response.body().contains("\"code\":\"finance_shard_unavailable\""),
                        () -> "Unexpected body: " + response.body());
            }
        }
        assertEquals(callsBeforeOpen, SHARD_B.recorded().size(), "Open breaker must not hit shard B");

        SHARD_B.respondStatic(200, "{\"recovered\":true}");
        Thread.sleep(500);
        for (int probe = 0; probe < 2; probe++) {
            HttpResponse<String> response = getPublic("/api/finance/v1/groups/" + GROUP_B + "/expenses");
            assertEquals(200, response.statusCode());
            assertEquals("{\"recovered\":true}", response.body());
        }
        assertEquals(CircuitBreaker.State.CLOSED, breakerB.getState());
    }

    @Test
    void p96aT07RejectsExcessCallsOnSaturatedShardWithoutAffectingHealthyShardOrBreaker() throws Exception {
        CountDownLatch fourInFlight = new CountDownLatch(4);
        CountDownLatch releaseB = new CountDownLatch(1);
        SHARD_A.respondStatic(200, "{\"ok\":true}");
        SHARD_B.setHandler(exchange -> {
            fourInFlight.countDown();
            try {
                releaseB.await(5, TimeUnit.SECONDS);
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
            }
            byte[] body = "{\"b\":true}".getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });

        try (ExecutorService executor = Executors.newFixedThreadPool(4)) {
            List<Future<HttpResponse<String>>> held = new ArrayList<>();
            for (int index = 0; index < 4; index++) {
                held.add(executor.submit(() -> getPublic("/api/finance/v1/groups/" + GROUP_B + "/expenses")));
            }
            assertTrue(fourInFlight.await(3, TimeUnit.SECONDS));

            HttpResponse<String> overflow = getPublic("/api/finance/v1/groups/" + GROUP_B + "/expenses");
            assertEquals(503, overflow.statusCode());
            assertTrue(overflow.body().contains("\"code\":\"finance_shard_overloaded\""),
                    () -> "Unexpected body: " + overflow.body());

            HttpResponse<String> healthy = getPublic("/api/finance/v1/groups/" + GROUP_A + "/expenses");
            assertEquals(200, healthy.statusCode());

            releaseB.countDown();
            for (Future<HttpResponse<String>> future : held) {
                assertEquals(200, future.get(5, TimeUnit.SECONDS).statusCode());
            }
        }
        assertEquals(CircuitBreaker.State.CLOSED, circuitBreakerRegistry.circuitBreaker("shard-b").getState());
    }

    @Test
    void p96aT08TimesOutWithoutRetryingPublicOrPrivatePost() throws Exception {
        AtomicInteger attempts = new AtomicInteger();
        SHARD_A.setHandler(exchange -> {
            attempts.incrementAndGet();
            try {
                Thread.sleep(700);
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
            }
            byte[] body = "{\"late\":true}".getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });

        HttpResponse<String> publicResponse = post(
                PUBLIC_PORT, "/api/finance/v1/groups/" + GROUP_A + "/expenses", "{\"x\":1}");
        assertEquals(504, publicResponse.statusCode());
        assertTrue(publicResponse.body().contains("\"code\":\"finance_shard_timeout\""),
                () -> "Unexpected body: " + publicResponse.body());
        assertEquals(1, attempts.get());

        attempts.set(0);
        HttpResponse<String> privateResponse = post(
                INTERNAL_PORT, "/api/finance/v1/groups/" + GROUP_A + "/internal/events/member-added", "{\"x\":2}");
        assertEquals(504, privateResponse.statusCode());
        assertTrue(privateResponse.body().contains("\"code\":\"finance_shard_timeout\""),
                () -> "Unexpected body: " + privateResponse.body());
        assertEquals(1, attempts.get());
    }

    @Test
    void p96aT09KeepsBreakerClosedFor4xxAnd500AndPassesResponsesThrough() throws Exception {
        int[] statuses = {401, 403, 404, 409, 500, 401, 403, 404, 409, 500};
        for (int status : statuses) {
            SHARD_A.respondStatic(status, "{\"status\":" + status + "}");
            HttpResponse<String> response = getPublic("/api/finance/v1/groups/" + GROUP_A + "/expenses");
            assertEquals(status, response.statusCode());
            assertEquals("{\"status\":" + status + "}", response.body());
        }
        assertEquals(CircuitBreaker.State.CLOSED, circuitBreakerRegistry.circuitBreaker("shard-a").getState());
    }

    @Test
    void p96aT11EnforcesPortBasedRouteSeparationAndDedicatedManagementPort() throws Exception {
        SHARD_A.respondStatic(200, "{\"ok\":true}");

        HttpResponse<String> privateOnPublic = getPublic(
                "/api/finance/v1/groups/" + GROUP_A + "/internal/events/member-added");
        assertEquals(404, privateOnPublic.statusCode());
        assertTrue(privateOnPublic.body().contains("\"code\":\"route_not_found\""));

        HttpResponse<String> publicOnInternal = get(
                INTERNAL_PORT, "/api/finance/v1/groups/" + GROUP_A + "/expenses");
        assertEquals(404, publicOnInternal.statusCode());
        assertTrue(publicOnInternal.body().contains("\"code\":\"route_not_found\""));

        HttpResponse<String> actuatorOnPublic = getPublic("/actuator/health");
        assertEquals(404, actuatorOnPublic.statusCode());
        assertTrue(actuatorOnPublic.body().contains("\"code\":\"route_not_found\""));

        assertEquals(0, SHARD_A.recorded().size());

        HttpResponse<String> validPrivate = post(
                INTERNAL_PORT, "/api/finance/v1/groups/" + GROUP_A + "/internal/events/group-created", "{}");
        assertEquals(200, validPrivate.statusCode());
        assertEquals(1, SHARD_A.recorded().size());

        HttpResponse<String> health = get(MANAGEMENT_PORT, "/actuator/health");
        assertEquals(200, health.statusCode());
        assertFalse(health.body().isBlank());
    }

    @Test
    void p96aT12ExposesBoundedMetricsProbesAndRedactsSecretsAndGroupIds() throws Exception {
        String secretBearer = "super-secret-jwt-p96a-t12";
        String secretAttestation = "super-secret-attestation-p96a-t12";
        SHARD_A.respondStatic(200, "{\"ok\":true}");
        SHARD_B.respondStatic(503, "{\"error\":\"down\"}");

        Logger routingLogger = (Logger) LoggerFactory.getLogger("de.hsh.favs.sharewise.routing");
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        routingLogger.addAppender(appender);
        try {
            HttpRequest okRequest = HttpRequest.newBuilder()
                    .uri(URI.create("http://127.0.0.1:" + PUBLIC_PORT + "/api/finance/v1/groups/" + GROUP_A + "/expenses"))
                    .header("Authorization", "Bearer " + secretBearer)
                    .header("ShareWise-Attestation", secretAttestation)
                    .GET()
                    .build();
            assertEquals(200, client.send(okRequest, HttpResponse.BodyHandlers.ofString()).statusCode());

            for (int attempt = 0; attempt < 5; attempt++) {
                HttpRequest failingRequest = HttpRequest.newBuilder()
                        .uri(URI.create("http://127.0.0.1:" + PUBLIC_PORT + "/api/finance/v1/groups/" + GROUP_B + "/expenses"))
                        .header("Authorization", "Bearer " + secretBearer)
                        .header("ShareWise-Attestation", secretAttestation)
                        .GET()
                        .build();
                HttpResponse<String> response = client.send(failingRequest, HttpResponse.BodyHandlers.ofString());
                assertEquals(503, response.statusCode());
                assertFalse(response.body().contains(secretBearer));
                assertFalse(response.body().contains(secretAttestation));
                assertFalse(response.body().contains(GROUP_B));
            }
        } finally {
            routingLogger.detachAppender(appender);
            appender.stop();
        }

        // Readiness stays UP even while shard B's circuit breaker is OPEN.
        assertEquals(CircuitBreaker.State.OPEN, circuitBreakerRegistry.circuitBreaker("shard-b").getState());
        HttpResponse<String> liveness = get(MANAGEMENT_PORT, "/actuator/health/liveness");
        assertEquals(200, liveness.statusCode());
        assertTrue(liveness.body().contains("\"UP\""));
        HttpResponse<String> readiness = get(MANAGEMENT_PORT, "/actuator/health/readiness");
        assertEquals(200, readiness.statusCode());
        assertTrue(readiness.body().contains("\"UP\""));

        assertEquals(200, get(MANAGEMENT_PORT, "/actuator/metrics/sharewise.gateway.requests").statusCode());
        assertEquals(200, get(MANAGEMENT_PORT, "/actuator/metrics/sharewise.gateway.request.duration").statusCode());
        assertEquals(200, get(MANAGEMENT_PORT, "/actuator/metrics/resilience4j.circuitbreaker.state").statusCode());
        assertEquals(200, get(MANAGEMENT_PORT, "/actuator/metrics/resilience4j.bulkhead.available.concurrent.calls").statusCode());

        Set<String> allowedGatewayTags = Set.of("shard", "route_class", "method", "status_class", "outcome");
        for (Meter meter : meterRegistry.getMeters()) {
            String meterName = meter.getId().getName();
            for (Tag tag : meter.getId().getTags()) {
                assertFalse(tag.getValue().contains(GROUP_A), () -> "Group ID leaked in metric tag: " + meter.getId());
                assertFalse(tag.getValue().contains(GROUP_B), () -> "Group ID leaked in metric tag: " + meter.getId());
                assertFalse(tag.getValue().contains(secretBearer), () -> "Bearer leaked in metric tag: " + meter.getId());
                assertFalse(tag.getValue().contains(secretAttestation), () -> "Attestation leaked in metric tag: " + meter.getId());
                if (meterName.startsWith("sharewise.gateway.")) {
                    assertTrue(allowedGatewayTags.contains(tag.getKey()),
                            () -> "Unexpected tag key '" + tag.getKey() + "' on " + meterName);
                }
            }
        }

        for (ILoggingEvent event : appender.list) {
            String message = event.getFormattedMessage();
            assertFalse(message.contains(secretBearer), () -> "Bearer leaked in log: " + message);
            assertFalse(message.contains(secretAttestation), () -> "Attestation leaked in log: " + message);
            assertFalse(message.contains(GROUP_A), () -> "Group ID leaked in log: " + message);
            assertFalse(message.contains(GROUP_B), () -> "Group ID leaked in log: " + message);
        }
    }

    private HttpResponse<String> getPublic(String pathAndQuery) throws Exception {
        return get(PUBLIC_PORT, pathAndQuery);
    }

    private HttpResponse<String> get(int port, String pathAndQuery) throws Exception {
        HttpRequest request = HttpRequest.newBuilder()
                .uri(URI.create("http://127.0.0.1:" + port + pathAndQuery))
                .GET()
                .build();
        return client.send(request, HttpResponse.BodyHandlers.ofString());
    }

    private HttpResponse<String> post(int port, String pathAndQuery, String body) throws Exception {
        HttpRequest request = HttpRequest.newBuilder()
                .uri(URI.create("http://127.0.0.1:" + port + pathAndQuery))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8))
                .build();
        return client.send(request, HttpResponse.BodyHandlers.ofString());
    }

    private static int findFreePort() {
        try (ServerSocket socket = new ServerSocket(0)) {
            socket.setReuseAddress(true);
            return socket.getLocalPort();
        } catch (IOException ex) {
            throw new IllegalStateException("Failed to allocate free test port", ex);
        }
    }

    private record RecordedRequest(
            String method,
            String rawUri,
            String body,
            Map<String, List<String>> headers) {

        private String firstHeader(String name) {
            for (Map.Entry<String, List<String>> entry : headers.entrySet()) {
                if (entry.getKey().equalsIgnoreCase(name) && !entry.getValue().isEmpty()) {
                    return entry.getValue().getFirst();
                }
            }
            return null;
        }
    }

    private interface ExchangeHandler {
        void handle(HttpExchange exchange) throws IOException;
    }

    private static final class MockShard implements AutoCloseable {
        private final HttpServer server;
        private final int port;
        private final ExecutorService executor;
        private final List<RecordedRequest> recorded = new CopyOnWriteArrayList<>();
        private final AtomicReference<ExchangeHandler> handler = new AtomicReference<>();

        private MockShard(HttpServer server, ExecutorService executor) {
            this.server = server;
            this.port = server.getAddress().getPort();
            this.executor = executor;
        }

        static MockShard start() {
            try {
                HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
                ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor();
                server.setExecutor(executor);
                MockShard shard = new MockShard(server, executor);
                shard.respondStatic(200, "{\"ok\":true}");
                server.createContext("/", exchange -> {
                    byte[] bodyBytes = exchange.getRequestBody().readAllBytes();
                    String body = new String(bodyBytes, StandardCharsets.UTF_8);
                    shard.recorded.add(new RecordedRequest(
                            exchange.getRequestMethod(),
                            exchange.getRequestURI().toString(),
                            body,
                            Map.copyOf(exchange.getRequestHeaders())));
                    shard.handler.get().handle(exchange);
                });
                server.start();
                return shard;
            } catch (IOException ex) {
                throw new IllegalStateException("Failed to start mock shard", ex);
            }
        }

        int port() {
            return port;
        }

        String baseUri() {
            return "http://127.0.0.1:" + port;
        }

        List<RecordedRequest> recorded() {
            return recorded;
        }

        void clearRecorded() {
            recorded.clear();
        }

        void setHandler(ExchangeHandler newHandler) {
            handler.set(newHandler);
        }

        void respondStatic(int status, String body) {
            byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
            handler.set(exchange -> {
                exchange.getResponseHeaders().set("Content-Type", "application/json");
                exchange.sendResponseHeaders(status, bytes.length);
                exchange.getResponseBody().write(bytes);
                exchange.close();
            });
        }

        void reset() {
            recorded.clear();
            respondStatic(200, "{\"ok\":true}");
        }

        @Override
        public void close() {
            server.stop(0);
            executor.shutdownNow();
        }
    }
}

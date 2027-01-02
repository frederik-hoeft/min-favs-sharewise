package de.hsh.favs.sharewise.groups.internal.persistence;

import static de.hsh.favs.sharewise.testsupport.execution.Eventually.await;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.rabbitmq.client.AMQP;
import com.rabbitmq.client.Channel;
import com.rabbitmq.client.Connection;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import de.hsh.favs.sharewise.groups.events.wire.GroupFactWire;
import de.hsh.favs.sharewise.testsupport.configuration.RestrictedCompositionFixture;
import de.hsh.favs.sharewise.testsupport.configuration.RestrictedCompositionFixture.TrustMaterial;
import de.hsh.favs.sharewise.testsupport.messaging.RabbitTestBroker;
import de.hsh.favs.sharewise.testsupport.security.HttpsTestMaterial;
import java.io.IOException;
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
import java.time.Duration;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Verifies P96B-T08 targeting the packaged Finance Routing Gateway (P9.6a) by configuration only:
 * {@code RabbitMQ -> P9.6b -> P9.6a internal HTTPS -> mock shards A & B}.
 *
 * <p>No production code in P9.6b changes between targeting the modulith and targeting P9.6a; only
 * {@code sharewise.messaging-gateway.finance-base-url} points at P9.6a's internal port.
 *
 * <p>From {@code src/backend/sharewise}:
 * {@code ./mvnw -B -ntp -Pe2e-tests -Dit.test=FinanceMessagingGatewayRoutingE2E verify}
 */
@Tag("e2e")
class FinanceMessagingGatewayRoutingE2E {

    private static final String QUEUE = "finance.group-projection";
    private static final String RETRY = QUEUE + ".retry";
    private static final String DEAD_LETTERS = QUEUE + ".dead-letter";
    private static final Pattern EVENT_ID_PATTERN = Pattern.compile("\"eventId\"\\s*:\\s*\"([^\"]+)\"");
    private static final Pattern GROUP_ID_PATTERN = Pattern.compile("\"groupId\"\\s*:\\s*\"([^\"]+)\"");

    @Test
    void realBrokerRoutesThroughP96aAndRecoversShardBAfterOutage(@TempDir Path directory) throws Exception {
        Path routingJar = Path.of(System.getProperty("sharewise.reactor.root"),
                "hosts/finance-routing-gateway/target/sharewise-finance-routing-gateway-0.0.1-SNAPSHOT.jar");
        assertTrue(Files.isRegularFile(routingJar), () -> "the reactor must package P9.6a first: " + routingJar);

        HttpsTestMaterial https = HttpsTestMaterial.provision(directory, "localhost");
        TrustMaterial iam = RestrictedCompositionFixture.provision(directory, "sharewise.iam.auth",
                "https://iam.sharewise.test", true);

        AtomicInteger shardAHits = new AtomicInteger();
        AtomicInteger shardBHits = new AtomicInteger();
        AtomicBoolean shardBUp = new AtomicBoolean(false);

        HttpServer shardA = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        shardA.createContext("/", exchange -> respondCommitted(exchange, shardAHits));
        shardA.start();

        HttpServer shardB = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        shardB.createContext("/", exchange -> {
            if (shardBUp.get()) {
                respondCommitted(exchange, shardBHits);
            } else {
                respondUnavailable(exchange, shardBHits);
            }
        });
        shardB.start();

        int publicPort = freePort();
        int internalPort = freePort();
        int managementPort = freePort();
        Path routingConfig = directory.resolve("routing-gateway.yml");
        Files.writeString(routingConfig, routingYaml(
                publicPort,
                internalPort,
                managementPort,
                "http://127.0.0.1:" + shardA.getAddress().getPort(),
                "http://127.0.0.1:" + shardB.getAddress().getPort(),
                https.keystore()), StandardCharsets.UTF_8);

        Path routingLog = directory.resolve("routing-gateway.log");
        Process routingProcess = new ProcessBuilder(
                Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                "-Xmx256m",
                "-jar",
                routingJar.toString(),
                "--spring.config.additional-location=" + routingConfig.toUri())
                .redirectErrorStream(true)
                .redirectOutput(routingLog.toFile())
                .start();

        try (RabbitTestBroker broker = RabbitTestBroker.create(Duration.ofSeconds(1))) {
            awaitRoutingReadiness(routingProcess, managementPort, routingLog);

            try (MessagingGatewayProcess gateway = MessagingGatewayProcess.start(
                    directory, broker, URI.create("https://localhost:" + internalPort), https, iam.ca())) {
                // Suffix 1 routes to shard A; suffix 9 routes to shard B.
                UUID groupA = UUID.fromString("0190a2b4-0000-7000-8000-000000000001");
                UUID groupB = UUID.fromString("0190a2b4-0000-7000-8000-000000000009");

                publishCreation(broker, groupB);
                await("shard B retried while down", () -> shardBHits.get() >= 1 && gateway.deliveries("retry_transient") >= 1);

                publishCreation(broker, groupA);
                await("shard A acknowledged while shard B is down",
                        () -> shardAHits.get() == 1 && gateway.deliveries("acknowledge") >= 1);
                assertEquals(0, broker.depth(DEAD_LETTERS));

                // Restore shard B and verify delayed retry completes and acknowledges.
                shardBUp.set(true);
                await("both shards acknowledged after recovery",
                        () -> gateway.deliveries("acknowledge") == 2
                                && broker.depth(QUEUE) == 0
                                && broker.depth(RETRY) == 0);
                assertEquals(1, shardAHits.get());
                assertTrue(shardBHits.get() >= 2, "shard B should have been retried after failing initially");
                assertEquals(0, broker.depth(DEAD_LETTERS));
            }
        } finally {
            routingProcess.destroyForcibly();
            routingProcess.waitFor(5, TimeUnit.SECONDS);
            shardA.stop(0);
            shardB.stop(0);
        }
    }

    private static void publishCreation(RabbitTestBroker broker, UUID groupId) throws Exception {
        String eventId = UUID.randomUUID().toString();
        byte[] body = ("{\"eventId\":\"" + eventId + "\",\"groupId\":\"" + groupId
                + "\",\"occurredAt\":\"2027-01-02T12:00:00Z\"}").getBytes(StandardCharsets.UTF_8);
        AMQP.BasicProperties properties = new AMQP.BasicProperties.Builder()
                .type(GroupFactWire.GROUP_CREATED)
                .messageId(eventId)
                .contentType("application/json")
                .deliveryMode(2)
                .appId("sharewise-groups")
                .userId(broker.user("groups-publisher"))
                .build();
        try (Connection connection = broker.connectionFactory("groups-publisher").newConnection();
             Channel channel = connection.createChannel()) {
            channel.confirmSelect();
            channel.basicPublish("sharewise.groups.events", GroupFactWire.GROUP_CREATED, true, properties, body);
            channel.waitForConfirmsOrDie(5_000);
        }
    }

    private static void respondCommitted(HttpExchange exchange, AtomicInteger hits) throws IOException {
        hits.incrementAndGet();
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
    }

    private static void respondUnavailable(HttpExchange exchange, AtomicInteger hits) throws IOException {
        hits.incrementAndGet();
        exchange.getRequestBody().readAllBytes();
        byte[] out = "{\"status\":503,\"code\":\"upstream_down\"}".getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "application/json");
        exchange.sendResponseHeaders(503, out.length);
        try (OutputStream stream = exchange.getResponseBody()) {
            stream.write(out);
        }
    }

    private static void awaitRoutingReadiness(Process process, int managementPort, Path logFile) throws Exception {
        try (HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(1)).build()) {
            HttpRequest request = HttpRequest.newBuilder(
                            URI.create("http://127.0.0.1:" + managementPort + "/actuator/health/readiness"))
                    .timeout(Duration.ofSeconds(1))
                    .GET()
                    .build();
            long deadline = System.nanoTime() + Duration.ofSeconds(30).toNanos();
            while (System.nanoTime() < deadline) {
                if (!process.isAlive()) {
                    String logs = Files.isRegularFile(logFile) ? Files.readString(logFile, StandardCharsets.UTF_8) : "";
                    throw new IllegalStateException("P9.6a gateway exited early:\n" + logs);
                }
                try {
                    HttpResponse<String> response = client.send(request, HttpResponse.BodyHandlers.ofString());
                    if (response.statusCode() == 200 && response.body().contains("\"UP\"")) {
                        return;
                    }
                } catch (IOException ignored) {
                    // Retry until ready.
                }
                Thread.sleep(200L);
            }
        }
        String logs = Files.isRegularFile(logFile) ? Files.readString(logFile, StandardCharsets.UTF_8) : "";
        throw new IllegalStateException("Timed out waiting for P9.6a readiness:\n" + logs);
    }

    private static int freePort() throws IOException {
        try (ServerSocket socket = new ServerSocket(0)) {
            return socket.getLocalPort();
        }
    }

    private static String routingYaml(
            int publicPort,
            int internalPort,
            int managementPort,
            String shardAUri,
            String shardBUri,
            Path internalKeystore) {
        StringBuilder yaml = new StringBuilder();
        yaml.append("spring:\n")
                .append("  ssl:\n")
                .append("    bundle:\n")
                .append("      jks:\n")
                .append("        internal:\n")
                .append("          keystore:\n")
                .append("            location: ").append(internalKeystore.toUri()).append('\n')
                .append("            password: ").append(HttpsTestMaterial.KEYSTORE_PASSWORD).append('\n')
                .append("            type: PKCS12\n");
        yaml.append("sharewise:\n")
                .append("  routing:\n")
                .append("    public-port: ").append(publicPort).append('\n')
                .append("    internal-port: ").append(internalPort).append('\n')
                .append("    management-port: ").append(managementPort).append('\n')
                .append("    allow-plaintext-upstreams: true\n")
                .append("    tls:\n")
                .append("      internal-ssl-bundle: internal\n")
                .append("    shards:\n")
                .append("      shard-a:\n")
                .append("        base-uri: ").append(shardAUri).append('\n')
                .append("      shard-b:\n")
                .append("        base-uri: ").append(shardBUri).append('\n')
                .append("    partitions:\n");
        for (int digit = 0; digit < 16; digit++) {
            String hex = Integer.toHexString(digit);
            String shard = digit < 8 ? "shard-a" : "shard-b";
            yaml.append("      - { suffix: \"").append(hex).append("\", shard: ").append(shard).append(" }\n");
        }
        yaml.append("    resilience:\n")
                .append("      connect-timeout: 2s\n")
                .append("      read-timeout: 2s\n")
                .append("      bulkhead-max-concurrent-calls: 16\n")
                .append("      circuit-breaker-failure-rate-threshold: 50\n")
                .append("      circuit-breaker-minimum-number-of-calls: 4\n")
                .append("      circuit-breaker-sliding-window-size: 8\n")
                .append("      circuit-breaker-wait-duration-in-open-state: 2s\n")
                .append("      circuit-breaker-permitted-number-of-calls-in-half-open-state: 2\n");
        return yaml.toString();
    }
}

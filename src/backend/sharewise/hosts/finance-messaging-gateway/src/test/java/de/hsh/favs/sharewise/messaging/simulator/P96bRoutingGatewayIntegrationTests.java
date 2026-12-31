package de.hsh.favs.sharewise.messaging.simulator;

import static org.assertj.core.api.Assertions.assertThat;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import de.hsh.favs.sharewise.messaging.GatewayTestMaterial;
import de.hsh.favs.sharewise.testsupport.security.HttpsTestMaterial;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.io.PrintStream;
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
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * End-to-end local integration test for P96B-T07:
 * {@code GroupFactCliSimulator -> ProjectionDeliveryService -> P9.6a internal port -> mock shards A & B}.
 * Launches the packaged {@code hosts/finance-routing-gateway} JAR as an external process so this
 * module keeps zero Maven dependencies on {@code finance-routing-gateway}.
 */
class P96bRoutingGatewayIntegrationTests {

    private static final Pattern EVENT_ID_PATTERN = Pattern.compile("\"eventId\"\\s*:\\s*\"([^\"]+)\"");
    private static final Pattern GROUP_ID_PATTERN = Pattern.compile("\"groupId\"\\s*:\\s*\"([^\"]+)\"");

    private HttpServer shardA;
    private HttpServer shardB;
    private Process gatewayProcess;

    @AfterEach
    void tearDown() {
        if (gatewayProcess != null) {
            gatewayProcess.destroyForcibly();
            try {
                gatewayProcess.waitFor(5, TimeUnit.SECONDS);
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
            }
        }
        if (shardA != null) {
            shardA.stop(0);
        }
        if (shardB != null) {
            shardB.stop(0);
        }
    }

    @Test
    void p96bT07HealthyShardAcknowledgesWhileFailingShardOpensBreakerAndRetriesFast(@TempDir Path tempDir)
            throws Exception {
        GatewayTestMaterial material = GatewayTestMaterial.provision(tempDir);
        String reactorRoot = System.getProperty("sharewise.reactor.root", "../..");
        Path gatewayJar = Path.of(reactorRoot)
                .resolve("hosts/finance-routing-gateway/target/sharewise-finance-routing-gateway-0.0.1-SNAPSHOT.jar")
                .normalize();
        Assumptions.assumeTrue(
                Files.isRegularFile(gatewayJar),
                "Skipping P96B-T07: P9.6a JAR not packaged at " + gatewayJar);

        AtomicInteger shardAHits = new AtomicInteger(0);
        AtomicInteger shardBHits = new AtomicInteger(0);

        shardA = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        shardA.createContext("/", exchange -> handleShardA(exchange, shardAHits));
        shardA.start();

        shardB = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        shardB.createContext("/", exchange -> handleShardB(exchange, shardBHits));
        shardB.start();

        int publicPort = freePort();
        int internalPort = freePort();
        int managementPort = freePort();

        Path configFile = tempDir.resolve("gateway.yml");
        Files.writeString(configFile, buildGatewayYaml(
                publicPort,
                internalPort,
                managementPort,
                "http://127.0.0.1:" + shardA.getAddress().getPort(),
                "http://127.0.0.1:" + shardB.getAddress().getPort(),
                material.https().keystore()), StandardCharsets.UTF_8);

        String javaBin = Path.of(System.getProperty("java.home"), "bin", "java").toString();
        Path logFile = tempDir.resolve("gateway.log");
        ProcessBuilder pb = new ProcessBuilder(
                javaBin,
                "-jar",
                gatewayJar.toString(),
                "--spring.config.additional-location=file:" + configFile.toAbsolutePath());
        pb.redirectErrorStream(true);
        pb.redirectOutput(logFile.toFile());
        gatewayProcess = pb.start();

        waitForReadiness(managementPort, logFile);

        List<String> jsonLines = new ArrayList<>();
        // 20 messages ending in 0..7 (shard A) and 20 messages ending in 8..f (shard B).
        for (int i = 0; i < 20; i++) {
            String suffixA = Integer.toHexString(i % 8);
            String suffixB = Integer.toHexString(8 + (i % 8));
            String eventIdA = String.format(Locale.ROOT, "01936f8a-7b1c-7d2e-8f3a-000000000a%02x", i);
            String groupIdA = String.format(Locale.ROOT, "01936f8a-7b1c-7d2e-8f3a-00000000a%02x%s", i, suffixA);
            String eventIdB = String.format(Locale.ROOT, "01936f8a-7b1c-7d2e-8f3a-000000000b%02x", i);
            String groupIdB = String.format(Locale.ROOT, "01936f8a-7b1c-7d2e-8f3a-00000000b%02x%s", i, suffixB);

            jsonLines.add(buildLine(eventIdB, groupIdB, 100L + i));
            jsonLines.add(buildLine(eventIdA, groupIdA, 200L + i));
        }

        ByteArrayOutputStream outBytes = new ByteArrayOutputStream();
        ByteArrayOutputStream errBytes = new ByteArrayOutputStream();
        int exitCode = GroupFactCliSimulator.run(
                material.simulatorArguments(URI.create("https://localhost:" + internalPort),
                        "--concurrency", "2", "--fail-on-non-ack"),
                new ByteArrayInputStream(String.join("\n", jsonLines).getBytes(StandardCharsets.UTF_8)),
                new PrintStream(outBytes, true, StandardCharsets.UTF_8),
                new PrintStream(errBytes, true, StandardCharsets.UTF_8));

        String output = outBytes.toString(StandardCharsets.UTF_8);
        assertThat(exitCode).isEqualTo(1);
        assertThat(errBytes.toString(StandardCharsets.UTF_8)).isEmpty();
        assertThat(output).contains("summary total=40 ack=20 retry=20 dlq=0");
        assertThat(output).contains("decision=RETRY http_status=503 reason=finance_shard_unavailable");
        assertThat(shardAHits.get()).isEqualTo(20);
        // Circuit breaker opens after minimumNumberOfCalls=4 with 100% failure rate, so B fails fast.
        assertThat(shardBHits.get()).isLessThan(20);
    }

    private static String buildLine(String eventId, String groupId, long revision) {
        return "{\"type\":\"groups.member-added.v1\",\"messageId\":\"" + eventId
                + "\",\"contentType\":\"application/json\",\"appId\":\"sharewise-groups\""
                + ",\"body\":{\"eventId\":\"" + eventId
                + "\",\"groupId\":\"" + groupId
                + "\",\"userId\":\"550e8400-e29b-41d4-a716-446655440000\""
                + ",\"membershipRevision\":" + revision
                + ",\"occurredAt\":\"2026-12-25T12:00:00Z\"}}";
    }

    private static void handleShardA(HttpExchange exchange, AtomicInteger hits) throws IOException {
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

    private static void handleShardB(HttpExchange exchange, AtomicInteger hits) throws IOException {
        hits.incrementAndGet();
        exchange.getRequestBody().readAllBytes();
        byte[] out = "{\"status\":503,\"code\":\"upstream_down\"}".getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "application/json");
        exchange.sendResponseHeaders(503, out.length);
        try (OutputStream stream = exchange.getResponseBody()) {
            stream.write(out);
        }
    }

    private void waitForReadiness(int managementPort, Path logFile) throws Exception {
        HttpClient client = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(1))
                .build();
        HttpRequest request = HttpRequest.newBuilder(
                        URI.create("http://127.0.0.1:" + managementPort + "/actuator/health/readiness"))
                .timeout(Duration.ofSeconds(1))
                .GET()
                .build();
        long deadline = System.nanoTime() + Duration.ofSeconds(30).toNanos();
        while (System.nanoTime() < deadline) {
            if (!gatewayProcess.isAlive()) {
                String logs = Files.isRegularFile(logFile) ? Files.readString(logFile, StandardCharsets.UTF_8) : "";
                throw new IllegalStateException("P9.6a gateway exited early:\n" + logs);
            }
            try {
                HttpResponse<String> response = client.send(request, HttpResponse.BodyHandlers.ofString());
                if (response.statusCode() == 200 && response.body().contains("\"UP\"")) {
                    return;
                }
            } catch (IOException ex) {
                // Retry until ready.
            }
            Thread.sleep(200L);
        }
        String logs = Files.isRegularFile(logFile) ? Files.readString(logFile, StandardCharsets.UTF_8) : "";
        throw new IllegalStateException("Timed out waiting for P9.6a readiness:\n" + logs);
    }

    private static int freePort() throws IOException {
        try (ServerSocket socket = new ServerSocket(0)) {
            return socket.getLocalPort();
        }
    }

    private static String buildGatewayYaml(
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
                .append("      connect-timeout: 3s\n")
                .append("      read-timeout: 3s\n")
                .append("      bulkhead-max-concurrent-calls: 16\n")
                .append("      circuit-breaker-failure-rate-threshold: 50\n")
                .append("      circuit-breaker-minimum-number-of-calls: 4\n")
                .append("      circuit-breaker-sliding-window-size: 8\n")
                .append("      circuit-breaker-wait-duration-in-open-state: 30s\n")
                .append("      circuit-breaker-permitted-number-of-calls-in-half-open-state: 2\n");
        return yaml.toString();
    }
}

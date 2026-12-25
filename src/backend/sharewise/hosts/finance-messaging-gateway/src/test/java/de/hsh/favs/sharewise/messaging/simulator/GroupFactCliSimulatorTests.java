package de.hsh.favs.sharewise.messaging.simulator;

import static org.assertj.core.api.Assertions.assertThat;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.PrintStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Unit tests for {@link GroupFactCliSimulator} and production JAR hygiene (D6, INV-6).
 */
class GroupFactCliSimulatorTests {

    private static final Pattern EVENT_ID_PATTERN = Pattern.compile("\"eventId\"\\s*:\\s*\"([^\"]+)\"");
    private static final Pattern GROUP_ID_PATTERN = Pattern.compile("\"groupId\"\\s*:\\s*\"([^\"]+)\"");

    private HttpServer server;
    private String baseUrl;
    private final AtomicInteger statusCode = new AtomicInteger(200);

    @BeforeEach
    void setUp() throws IOException {
        statusCode.set(200);
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", this::handle);
        server.start();
        baseUrl = "http://127.0.0.1:" + server.getAddress().getPort();
    }

    @AfterEach
    void tearDown() {
        if (server != null) {
            server.stop(0);
        }
    }

    private void handle(HttpExchange exchange) throws IOException {
        String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
        Matcher eventMatcher = EVENT_ID_PATTERN.matcher(body);
        Matcher groupMatcher = GROUP_ID_PATTERN.matcher(body);
        String eventId = eventMatcher.find() ? eventMatcher.group(1) : "";
        String groupId = groupMatcher.find() ? groupMatcher.group(1) : "";
        String response;
        if (statusCode.get() == 200) {
            response = "{\"eventId\":\"" + eventId + "\",\"groupId\":\"" + groupId + "\",\"outcome\":\"COMMITTED\"}";
        } else {
            response = "{\"status\":" + statusCode.get() + ",\"code\":\"finance_shard_unavailable\"}";
        }
        byte[] out = response.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "application/json");
        exchange.sendResponseHeaders(statusCode.get(), out.length);
        try (OutputStream stream = exchange.getResponseBody()) {
            stream.write(out);
        }
    }

    @Test
    void replaysSampleFixturesFromResourceFileWithConcurrency(@TempDir Path tempDir) throws IOException {
        Path inputFile = tempDir.resolve("sample-group-facts.jsonl");
        try (InputStream resource = getClass().getResourceAsStream("/simulator/sample-group-facts.jsonl")) {
            assertThat(resource).isNotNull();
            Files.copy(resource, inputFile);
        }

        ByteArrayOutputStream outBytes = new ByteArrayOutputStream();
        ByteArrayOutputStream errBytes = new ByteArrayOutputStream();
        int exitCode = GroupFactCliSimulator.run(
                new String[] {
                        "--target-url", baseUrl,
                        "--allow-plaintext",
                        "--concurrency", "3",
                        "--input", inputFile.toString(),
                        "--fail-on-non-ack"
                },
                new ByteArrayInputStream(new byte[0]),
                new PrintStream(outBytes, true, StandardCharsets.UTF_8),
                new PrintStream(errBytes, true, StandardCharsets.UTF_8));

        String output = outBytes.toString(StandardCharsets.UTF_8);
        assertThat(exitCode).isZero();
        assertThat(errBytes.toString(StandardCharsets.UTF_8)).isEmpty();
        assertThat(output).contains("summary total=3 ack=3 retry=0 dlq=0");
        assertThat(output).doesNotContain("simulator-stub-service-jwt");
        assertThat(output).doesNotContain("01936f8a-7b1c-7d2e-8f3a-0123456789a1");
    }

    @Test
    void returnsNonZeroOnRetryOrDlqWhenFailOnNonAckIsSet() {
        statusCode.set(503);
        String jsonLines = """
                {"type":"groups.group-created.v1","messageId":"01936f8a-7b1c-7d2e-8f3a-012345678901","body":{"eventId":"01936f8a-7b1c-7d2e-8f3a-012345678901","groupId":"01936f8a-7b1c-7d2e-8f3a-0123456789a1","occurredAt":"2026-12-25T12:00:00Z"}}
                {"type":"groups.group-created.v1","messageId":"01936f8a-7b1c-7d2e-8f3a-012345678902","body":"{malformed"}
                not-even-json
                """;

        ByteArrayOutputStream outBytes = new ByteArrayOutputStream();
        ByteArrayOutputStream errBytes = new ByteArrayOutputStream();
        int exitCode = GroupFactCliSimulator.run(
                new String[] {
                        "--target-url", baseUrl,
                        "--allow-plaintext",
                        "--fail-on-non-ack"
                },
                new ByteArrayInputStream(jsonLines.getBytes(StandardCharsets.UTF_8)),
                new PrintStream(outBytes, true, StandardCharsets.UTF_8),
                new PrintStream(errBytes, true, StandardCharsets.UTF_8));

        String output = outBytes.toString(StandardCharsets.UTF_8);
        assertThat(exitCode).isEqualTo(1);
        assertThat(output).contains("decision=RETRY http_status=503 reason=finance_shard_unavailable");
        assertThat(output).contains("decision=DLQ http_status=none reason=malformed_json");
        assertThat(output).contains("decision=DLQ http_status=none reason=invalid_envelope_json");
        assertThat(output).contains("summary total=3 ack=0 retry=1 dlq=2");
    }

    @Test
    void returnsUsageErrorWhenTargetUrlMissing() {
        ByteArrayOutputStream outBytes = new ByteArrayOutputStream();
        ByteArrayOutputStream errBytes = new ByteArrayOutputStream();
        int exitCode = GroupFactCliSimulator.run(
                new String[0],
                new ByteArrayInputStream(new byte[0]),
                new PrintStream(outBytes, true, StandardCharsets.UTF_8),
                new PrintStream(errBytes, true, StandardCharsets.UTF_8));
        assertThat(exitCode).isEqualTo(2);
        assertThat(errBytes.toString(StandardCharsets.UTF_8)).contains("--target-url is required");
    }

    @Test
    void productionClassesContainNoSimulatorArtifacts() throws IOException {
        Path classesDir = Path.of("target/classes");
        if (Files.isDirectory(classesDir)) {
            long matches = Files.walk(classesDir)
                    .filter(path -> path.toString().toLowerCase(java.util.Locale.ROOT).contains("simulator"))
                    .count();
            assertThat(matches).isZero();
        }
        Path packagedJar = Path.of("target/sharewise-finance-messaging-gateway-0.0.1-SNAPSHOT.jar");
        if (Files.isRegularFile(packagedJar)) {
            try (ZipFile zip = new ZipFile(packagedJar.toFile())) {
                long matches = zip.stream()
                        .map(ZipEntry::getName)
                        .filter(name -> name.toLowerCase(java.util.Locale.ROOT).contains("simulator"))
                        .count();
                assertThat(matches).isZero();
            }
        }
    }
}

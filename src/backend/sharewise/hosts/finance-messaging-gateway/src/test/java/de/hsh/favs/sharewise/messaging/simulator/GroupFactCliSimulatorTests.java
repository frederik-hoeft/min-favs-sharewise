package de.hsh.favs.sharewise.messaging.simulator;

import static org.assertj.core.api.Assertions.assertThat;

import com.sun.net.httpserver.HttpExchange;
import de.hsh.favs.sharewise.messaging.GatewayTestMaterial;
import de.hsh.favs.sharewise.messaging.MockFinance;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Unit tests for {@link GroupFactCliSimulator} and production JAR hygiene (D6, INV-6).
 */
class GroupFactCliSimulatorTests {

    @TempDir
    static Path directory;
    private static GatewayTestMaterial material;

    private MockFinance server;
    private final AtomicInteger statusCode = new AtomicInteger(200);

    @BeforeAll
    static void provision() throws Exception {
        material = GatewayTestMaterial.provision(directory);
    }

    @BeforeEach
    void setUp() throws Exception {
        statusCode.set(200);
        server = MockFinance.start(material.https(), this::handle);
    }

    @AfterEach
    void tearDown() {
        server.close();
    }

    private void handle(HttpExchange exchange) throws IOException {
        if (statusCode.get() == 200) {
            MockFinance.commit(exchange);
        } else {
            MockFinance.problem(exchange, statusCode.get(), "finance_shard_unavailable");
        }
    }

    private String[] arguments(String... further) {
        return material.simulatorArguments(server.baseUrl(), further);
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
                arguments("--concurrency", "3", "--input", inputFile.toString(), "--fail-on-non-ack"),
                new ByteArrayInputStream(new byte[0]),
                new PrintStream(outBytes, true, StandardCharsets.UTF_8),
                new PrintStream(errBytes, true, StandardCharsets.UTF_8));

        String output = outBytes.toString(StandardCharsets.UTF_8);
        assertThat(exitCode).isZero();
        assertThat(errBytes.toString(StandardCharsets.UTF_8)).isEmpty();
        assertThat(output).contains("summary total=3 ack=3 retry=0 dlq=0");
        assertThat(output).doesNotContain("eyJ");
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
                arguments("--fail-on-non-ack"),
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
    void forwardsOverflowingIntegerInObjectEnvelopeToDecoderInsteadOfFailingEnvelopeParse() {
        String jsonLines = """
                {"type":"groups.member-added.v1","messageId":"01936f8a-7b1c-7d2e-8f3a-012345678903","body":{"eventId":"01936f8a-7b1c-7d2e-8f3a-012345678903","groupId":"01936f8a-7b1c-7d2e-8f3a-0123456789a1","userId":"550e8400-e29b-41d4-a716-446655440000","membershipRevision":9223372036854775808,"occurredAt":"2026-12-25T12:00:00Z"}}
                """;

        ByteArrayOutputStream outBytes = new ByteArrayOutputStream();
        ByteArrayOutputStream errBytes = new ByteArrayOutputStream();
        int exitCode = GroupFactCliSimulator.run(
                arguments("--fail-on-non-ack"),
                new ByteArrayInputStream(jsonLines.getBytes(StandardCharsets.UTF_8)),
                new PrintStream(outBytes, true, StandardCharsets.UTF_8),
                new PrintStream(errBytes, true, StandardCharsets.UTF_8));

        String output = outBytes.toString(StandardCharsets.UTF_8);
        assertThat(exitCode).isEqualTo(1);
        assertThat(errBytes.toString(StandardCharsets.UTF_8)).isEmpty();
        assertThat(output).doesNotContain("invalid_envelope_json");
        assertThat(output).contains("decision=DLQ http_status=none reason=invalid_membership_revision");
        assertThat(output).contains("summary total=1 ack=0 retry=0 dlq=1");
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

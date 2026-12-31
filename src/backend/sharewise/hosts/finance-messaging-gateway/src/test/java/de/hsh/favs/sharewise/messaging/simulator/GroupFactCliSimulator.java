package de.hsh.favs.sharewise.messaging.simulator;

import de.hsh.favs.sharewise.messaging.DeliveryDecision;
import de.hsh.favs.sharewise.messaging.FinanceProjectionHttpClient;
import de.hsh.favs.sharewise.messaging.IncomingGroupMessage;
import de.hsh.favs.sharewise.messaging.MessagingGatewayConfiguration;
import de.hsh.favs.sharewise.messaging.MessagingGatewayProperties;
import de.hsh.favs.sharewise.messaging.ProjectionDeliveryService;
import de.hsh.favs.sharewise.messaging.StrictGroupFactDecoder;
import de.hsh.favs.sharewise.shared.infra.http.InterServiceHttpClient;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.PrintStream;
import java.io.StringWriter;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;
import tools.jackson.core.JacksonException;
import tools.jackson.core.JsonGenerator;
import tools.jackson.core.JsonParser;
import tools.jackson.core.JsonToken;
import tools.jackson.core.ObjectReadContext;
import tools.jackson.core.ObjectWriteContext;
import tools.jackson.core.json.JsonFactory;

/**
 * Test-only command-line simulator replaying JSON-lines AMQP message representations through
 * the real {@link ProjectionDeliveryService} (D6, INV-6).
 *
 * <p>Lives strictly under {@code src/test/java} so it is physically absent from the production JAR.
 */
public final class GroupFactCliSimulator {

    private static final JsonFactory JSON_FACTORY = JsonFactory.builder().build();

    private record CliOptions(
            URI targetUrl,
            Path inputPath,
            int concurrency,
            Duration connectTimeout,
            Duration requestTimeout,
            Path transportTrustAnchor,
            MessagingGatewayProperties.Credential credential,
            boolean failOnNonAck) {
    }

    private record EnvelopeParseResult(IncomingGroupMessage message, String errorReason) {
    }

    private GroupFactCliSimulator() {
    }

    public static void main(String[] args) {
        int exitCode = run(args, System.in, System.out, System.err);
        if (exitCode != 0) {
            System.exit(exitCode);
        }
    }

    public static int run(String[] args, InputStream stdin, PrintStream stdout, PrintStream stderr) {
        CliOptions options;
        try {
            options = parseArgs(args);
        } catch (IllegalArgumentException ex) {
            stderr.println("error: " + ex.getMessage());
            printUsage(stderr);
            return 2;
        }

        List<String> lines;
        try {
            lines = readLines(options.inputPath(), stdin);
        } catch (IOException ex) {
            stderr.println("error: failed to read input: " + ex.getMessage());
            return 2;
        }

        try (InterServiceHttpClient transport = MessagingGatewayConfiguration.transport(options.targetUrl(),
                options.transportTrustAnchor(), options.credential(), options.connectTimeout(),
                options.requestTimeout(), options.concurrency())) {
            return replay(options, lines, transport, stdout, stderr);
        } catch (IllegalArgumentException | IllegalStateException ex) {
            stderr.println("error: " + ex.getMessage());
            return 2;
        }
    }

    private static int replay(CliOptions options, List<String> lines, InterServiceHttpClient transport,
            PrintStream stdout, PrintStream stderr) {
        ProjectionDeliveryService service = new ProjectionDeliveryService(
                new StrictGroupFactDecoder(), new FinanceProjectionHttpClient(transport));
        AtomicInteger ackCount = new AtomicInteger(0);
        AtomicInteger retryCount = new AtomicInteger(0);
        AtomicInteger dlqCount = new AtomicInteger(0);
        Object printLock = new Object();

        ExecutorService executor = Executors.newFixedThreadPool(options.concurrency());
        try {
            List<Future<Void>> tasks = new ArrayList<>();
            for (int i = 0; i < lines.size(); i++) {
                int lineNumber = i + 1;
                String rawLine = lines.get(i);
                if (rawLine.isBlank()) {
                    continue;
                }
                tasks.add(executor.submit(() -> {
                    processLine(lineNumber, rawLine, service, stdout, printLock, ackCount, retryCount, dlqCount);
                    return null;
                }));
            }
            for (Future<Void> task : tasks) {
                task.get();
            }
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            stderr.println("error: interrupted during replay");
            return 2;
        } catch (ExecutionException ex) {
            stderr.println("error: replay task failed: " + ex.getCause().getMessage());
            return 2;
        } finally {
            executor.shutdownNow();
        }

        int acks = ackCount.get();
        int retries = retryCount.get();
        int dlqs = dlqCount.get();
        int total = acks + retries + dlqs;
        synchronized (printLock) {
            stdout.println("summary total=" + total + " ack=" + acks + " retry=" + retries + " dlq=" + dlqs);
        }
        if (options.failOnNonAck() && (retries > 0 || dlqs > 0)) {
            return 1;
        }
        return 0;
    }

    private static void processLine(
            int lineNumber,
            String rawLine,
            ProjectionDeliveryService service,
            PrintStream stdout,
            Object printLock,
            AtomicInteger ackCount,
            AtomicInteger retryCount,
            AtomicInteger dlqCount) {
        long startNanos = System.nanoTime();
        EnvelopeParseResult parsed = parseEnvelope(rawLine);
        DeliveryDecision decision;
        if (parsed.errorReason() != null) {
            decision = new DeliveryDecision.DeadLetter(null, parsed.errorReason());
        } else {
            decision = service.deliver(parsed.message());
        }
        long elapsedMillis = (System.nanoTime() - startNanos) / 1_000_000L;

        String label;
        String statusText;
        String reason;
        switch (decision) {
            case DeliveryDecision.Acknowledge ack -> {
                ackCount.incrementAndGet();
                label = "ACK";
                statusText = String.valueOf(ack.httpStatus());
                reason = ack.outcome();
            }
            case DeliveryDecision.RetryTransient retry -> {
                retryCount.incrementAndGet();
                label = "RETRY";
                statusText = retry.httpStatus() == null ? "none" : String.valueOf(retry.httpStatus());
                reason = retry.reason();
            }
            case DeliveryDecision.DeadLetter dlq -> {
                dlqCount.incrementAndGet();
                label = "DLQ";
                statusText = dlq.httpStatus() == null ? "none" : String.valueOf(dlq.httpStatus());
                reason = dlq.reason();
            }
        }
        synchronized (printLock) {
            stdout.println("line=" + lineNumber
                    + " decision=" + label
                    + " http_status=" + statusText
                    + " reason=" + reason
                    + " elapsed_ms=" + elapsedMillis);
        }
    }

    private static EnvelopeParseResult parseEnvelope(String rawLine) {
        String type = null;
        String messageId = null;
        String contentType = "application/json";
        String appId = "sharewise-groups";
        String userId = null;
        Map<String, Object> headers = new LinkedHashMap<>();
        byte[] body = new byte[0];

        try (JsonParser parser = JSON_FACTORY.createParser(ObjectReadContext.empty(), rawLine)) {
            if (parser.nextToken() != JsonToken.START_OBJECT) {
                return new EnvelopeParseResult(null, "invalid_envelope_json");
            }
            while (true) {
                JsonToken token = parser.nextToken();
                if (token == JsonToken.END_OBJECT) {
                    break;
                }
                if (token != JsonToken.PROPERTY_NAME) {
                    return new EnvelopeParseResult(null, "invalid_envelope_json");
                }
                String name = parser.currentName();
                JsonToken valueToken = parser.nextToken();
                switch (name) {
                    case "type" -> type = valueToken == JsonToken.VALUE_NULL ? null : requireString(parser, valueToken);
                    case "messageId" -> messageId = valueToken == JsonToken.VALUE_NULL ? null : requireString(parser, valueToken);
                    case "contentType" -> contentType = valueToken == JsonToken.VALUE_NULL ? null : requireString(parser, valueToken);
                    case "appId" -> appId = valueToken == JsonToken.VALUE_NULL ? null : requireString(parser, valueToken);
                    case "userId" -> userId = valueToken == JsonToken.VALUE_NULL ? null : requireString(parser, valueToken);
                    case "headers" -> {
                        if (valueToken == JsonToken.START_OBJECT) {
                            while (parser.nextToken() != JsonToken.END_OBJECT) {
                                String headerKey = parser.currentName();
                                JsonToken headerValueToken = parser.nextToken();
                                Object headerVal = switch (headerValueToken) {
                                    case VALUE_STRING -> parser.getString();
                                    case VALUE_NUMBER_INT -> parser.getLongValue();
                                    case VALUE_TRUE -> Boolean.TRUE;
                                    case VALUE_FALSE -> Boolean.FALSE;
                                    case VALUE_NULL -> null;
                                    default -> {
                                        parser.skipChildren();
                                        yield "<nested>";
                                    }
                                };
                                headers.put(headerKey, headerVal);
                            }
                        } else if (valueToken != JsonToken.VALUE_NULL) {
                            return new EnvelopeParseResult(null, "invalid_envelope_headers");
                        }
                    }
                    case "body" -> {
                        if (valueToken == JsonToken.VALUE_STRING) {
                            body = parser.getString().getBytes(StandardCharsets.UTF_8);
                        } else if (valueToken == JsonToken.START_OBJECT || valueToken == JsonToken.START_ARRAY) {
                            body = serializeCurrentValue(parser, valueToken).getBytes(StandardCharsets.UTF_8);
                        } else if (valueToken == JsonToken.VALUE_NULL) {
                            body = new byte[0];
                        } else {
                            return new EnvelopeParseResult(null, "invalid_envelope_body");
                        }
                    }
                    default -> parser.skipChildren();
                }
            }
        } catch (JacksonException | IllegalArgumentException ex) {
            return new EnvelopeParseResult(null, "invalid_envelope_json");
        }
        return new EnvelopeParseResult(
                new IncomingGroupMessage(type, messageId, contentType, appId, userId, headers, body),
                null);
    }

    private static String requireString(JsonParser parser, JsonToken valueToken) {
        if (valueToken != JsonToken.VALUE_STRING) {
            throw new IllegalArgumentException("Expected string property");
        }
        return parser.getString();
    }

    private static String serializeCurrentValue(JsonParser parser, JsonToken startToken) {
        StringWriter writer = new StringWriter(256);
        try (JsonGenerator generator = JSON_FACTORY.createGenerator(ObjectWriteContext.empty(), writer)) {
            copyValue(parser, startToken, generator);
        }
        return writer.toString();
    }

    private static void copyValue(JsonParser parser, JsonToken token, JsonGenerator generator) {
        switch (token) {
            case START_OBJECT -> {
                generator.writeStartObject();
                while (true) {
                    JsonToken next = parser.nextToken();
                    if (next == JsonToken.END_OBJECT) {
                        generator.writeEndObject();
                        return;
                    }
                    generator.writeName(parser.currentName());
                    copyValue(parser, parser.nextToken(), generator);
                }
            }
            case START_ARRAY -> {
                generator.writeStartArray();
                while (true) {
                    JsonToken next = parser.nextToken();
                    if (next == JsonToken.END_ARRAY) {
                        generator.writeEndArray();
                        return;
                    }
                    copyValue(parser, next, generator);
                }
            }
            case VALUE_STRING -> generator.writeString(parser.getString());
            case VALUE_NUMBER_INT -> generator.writeNumber(parser.getNumberValueDeferred() instanceof Long l
                    ? l
                    : Long.parseLong(parser.getString()));
            case VALUE_NUMBER_FLOAT -> generator.writeNumber(parser.getString());
            case VALUE_TRUE -> generator.writeBoolean(true);
            case VALUE_FALSE -> generator.writeBoolean(false);
            case VALUE_NULL -> generator.writeNull();
            default -> throw new IllegalArgumentException("Unexpected JSON token: " + token);
        }
    }

    private static List<String> readLines(Path inputPath, InputStream stdin) throws IOException {
        if (inputPath != null) {
            return Files.readAllLines(inputPath, StandardCharsets.UTF_8);
        }
        List<String> lines = new ArrayList<>();
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(stdin, StandardCharsets.UTF_8))) {
            String line;
            while ((line = reader.readLine()) != null) {
                lines.add(line);
            }
        }
        return lines;
    }

    private static CliOptions parseArgs(String[] args) {
        URI targetUrl = null;
        Path inputPath = null;
        int concurrency = 1;
        Duration connectTimeout = Duration.ofSeconds(2);
        Duration requestTimeout = Duration.ofSeconds(13);
        Path transportTrustAnchor = null;
        Path credentialTrustAnchor = null;
        Path signingCertificate = null;
        Path signingKey = null;
        boolean failOnNonAck = false;

        for (int i = 0; i < args.length; i++) {
            String arg = args[i];
            switch (arg) {
                case "--target-url" -> targetUrl = URI.create(nextValue(args, ++i, "--target-url"));
                case "--input" -> inputPath = Path.of(nextValue(args, ++i, "--input"));
                case "--concurrency" -> concurrency = parsePositiveInt(nextValue(args, ++i, "--concurrency"), "--concurrency");
                case "--connect-timeout-ms" -> connectTimeout = Duration.ofMillis(
                        parsePositiveInt(nextValue(args, ++i, "--connect-timeout-ms"), "--connect-timeout-ms"));
                case "--request-timeout-ms" -> requestTimeout = Duration.ofMillis(
                        parsePositiveInt(nextValue(args, ++i, "--request-timeout-ms"), "--request-timeout-ms"));
                case "--transport-trust-anchor" -> transportTrustAnchor = Path.of(nextValue(args, ++i, arg));
                case "--credential-trust-anchor" -> credentialTrustAnchor = Path.of(nextValue(args, ++i, arg));
                case "--signing-certificate" -> signingCertificate = Path.of(nextValue(args, ++i, arg));
                case "--signing-key" -> signingKey = Path.of(nextValue(args, ++i, arg));
                case "--fail-on-non-ack" -> failOnNonAck = true;
                default -> throw new IllegalArgumentException("Unknown argument: " + arg);
            }
        }

        if (targetUrl == null) {
            throw new IllegalArgumentException("--target-url is required");
        }
        if (transportTrustAnchor == null) {
            throw new IllegalArgumentException("--transport-trust-anchor is required");
        }
        return new CliOptions(
                targetUrl,
                inputPath,
                concurrency,
                connectTimeout,
                requestTimeout,
                transportTrustAnchor,
                new MessagingGatewayProperties.Credential(
                        null, credentialTrustAnchor, signingCertificate, signingKey),
                failOnNonAck);
    }

    private static String nextValue(String[] args, int index, String flag) {
        if (index >= args.length) {
            throw new IllegalArgumentException("Missing value for " + flag);
        }
        return args[index];
    }

    private static int parsePositiveInt(String raw, String flag) {
        try {
            int value = Integer.parseInt(raw);
            if (value <= 0) {
                throw new IllegalArgumentException(flag + " must be positive: " + raw);
            }
            return value;
        } catch (NumberFormatException ex) {
            throw new IllegalArgumentException(flag + " must be an integer: " + raw);
        }
    }

    private static void printUsage(PrintStream err) {
        err.println("Usage: GroupFactCliSimulator --target-url <URI> [--input <file>] [--concurrency <N>] "
                + "[--connect-timeout-ms <ms>] [--request-timeout-ms <ms>] [--fail-on-non-ack] "
                + "--transport-trust-anchor <pem> --credential-trust-anchor <pem> "
                + "--signing-certificate <pem> --signing-key <pem>");
    }
}

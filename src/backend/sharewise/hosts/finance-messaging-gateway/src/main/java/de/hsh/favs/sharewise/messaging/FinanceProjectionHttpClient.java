package de.hsh.favs.sharewise.messaging;

import java.io.IOException;
import java.io.InputStream;
import java.io.StringWriter;
import java.net.ConnectException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CharsetDecoder;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Supplier;
import java.util.regex.Pattern;
import javax.net.ssl.SSLException;
import tools.jackson.core.JacksonException;
import tools.jackson.core.JsonGenerator;
import tools.jackson.core.JsonParser;
import tools.jackson.core.JsonToken;
import tools.jackson.core.ObjectReadContext;
import tools.jackson.core.ObjectWriteContext;
import tools.jackson.core.StreamReadFeature;
import tools.jackson.core.json.JsonFactory;

/**
 * JDK {@link HttpClient} adapter sending decoded Group facts to the single configured Finance
 * projection target (either the modulith or P9.6a's internal port) per D3 and D4.
 * No shard awareness, no circuit breaker, no redirects and no automatic retries.
 */
public final class FinanceProjectionHttpClient {

    public static final String PROJECTION_PATH_PREFIX = "/api/finance/v1/groups/";
    public static final String PROJECTION_INTERNAL_EVENTS_SEGMENT = "/internal/events/";
    public static final String OUTCOME_COMMITTED = "COMMITTED";
    public static final String OUTCOME_NO_OP = "NO_OP";

    private static final int MAX_SUCCESS_BODY_BYTES = 4096;
    private static final int MAX_ERROR_BODY_BYTES = 8192;
    private static final Set<String> SUCCESS_FIELDS = Set.of("eventId", "groupId", "outcome");
    private static final Pattern SAFE_PROBLEM_CODE = Pattern.compile("^[a-z0-9_.-]{1,64}$");

    private static final JsonFactory JSON_FACTORY = JsonFactory.builder()
            .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
            .build();

    private final URI normalizedBaseUri;
    private final Duration readTimeout;
    private final ServiceCredentialProvider credentialProvider;
    private final Supplier<HttpClient> httpClientSupplier;

    public FinanceProjectionHttpClient(
            URI financeBaseUri,
            Duration connectTimeout,
            Duration readTimeout,
            boolean allowPlaintextTarget,
            ServiceCredentialProvider credentialProvider) {
        this(
                financeBaseUri,
                readTimeout,
                allowPlaintextTarget,
                credentialProvider,
                buildDefaultHttpClient(connectTimeout));
    }

    public FinanceProjectionHttpClient(
            URI financeBaseUri,
            Duration readTimeout,
            boolean allowPlaintextTarget,
            ServiceCredentialProvider credentialProvider,
            HttpClient httpClient) {
        this(
                financeBaseUri,
                readTimeout,
                allowPlaintextTarget,
                credentialProvider,
                () -> Objects.requireNonNull(httpClient, "httpClient"));
        Objects.requireNonNull(httpClient, "httpClient");
    }

    public FinanceProjectionHttpClient(
            URI financeBaseUri,
            Duration readTimeout,
            boolean allowPlaintextTarget,
            ServiceCredentialProvider credentialProvider,
            Supplier<HttpClient> httpClientSupplier) {
        this.normalizedBaseUri = validateAndNormalizeBaseUri(financeBaseUri, allowPlaintextTarget);
        if (readTimeout == null || readTimeout.isZero() || readTimeout.isNegative()) {
            throw new IllegalArgumentException("readTimeout must be positive: " + readTimeout);
        }
        this.readTimeout = readTimeout;
        this.credentialProvider = Objects.requireNonNull(credentialProvider, "credentialProvider");
        this.httpClientSupplier = Objects.requireNonNull(httpClientSupplier, "httpClientSupplier");
    }

    private static HttpClient buildDefaultHttpClient(Duration connectTimeout) {
        if (connectTimeout == null || connectTimeout.isZero() || connectTimeout.isNegative()) {
            throw new IllegalArgumentException("connectTimeout must be positive: " + connectTimeout);
        }
        return HttpClient.newBuilder()
                .version(HttpClient.Version.HTTP_1_1)
                .followRedirects(HttpClient.Redirect.NEVER)
                .connectTimeout(connectTimeout)
                .build();
    }

    static URI validateAndNormalizeBaseUri(URI baseUri, boolean allowPlaintextTarget) {
        if (baseUri == null) {
            throw new IllegalArgumentException("financeBaseUri must not be null");
        }
        String scheme = baseUri.getScheme();
        if (scheme == null || (!"https".equals(scheme) && !"http".equals(scheme))) {
            throw new IllegalArgumentException("financeBaseUri scheme must be https (or http when plaintext is allowed): " + baseUri);
        }
        if ("http".equals(scheme) && !allowPlaintextTarget) {
            throw new IllegalArgumentException(
                    "financeBaseUri uses plaintext http while allowPlaintextTarget is false");
        }
        if (baseUri.getHost() == null || baseUri.getHost().isBlank()) {
            throw new IllegalArgumentException("financeBaseUri must include a host: " + baseUri);
        }
        if (baseUri.getRawUserInfo() != null) {
            throw new IllegalArgumentException("financeBaseUri must not include userinfo");
        }
        if (baseUri.getRawQuery() != null || baseUri.getRawFragment() != null) {
            throw new IllegalArgumentException("financeBaseUri must not include query or fragment");
        }
        String text = baseUri.toString();
        while (text.endsWith("/")) {
            text = text.substring(0, text.length() - 1);
        }
        return URI.create(text);
    }

    public ProjectionAttemptResult send(GroupFact fact) {
        Objects.requireNonNull(fact, "fact");

        String token = credentialProvider.bearerToken();
        if (token == null || token.isBlank()) {
            return new ProjectionAttemptResult.TransportFailure("missing_service_credential");
        }

        String requestBody = serializeFact(fact);
        URI targetUri = URI.create(
                normalizedBaseUri.toString()
                        + PROJECTION_PATH_PREFIX
                        + fact.groupId()
                        + PROJECTION_INTERNAL_EVENTS_SEGMENT
                        + fact.projectionSubPath());

        HttpRequest request = HttpRequest.newBuilder(targetUri)
                .timeout(readTimeout)
                .header("Content-Type", "application/json")
                .header("Accept", "application/json")
                .header("Authorization", "Bearer " + token)
                .POST(HttpRequest.BodyPublishers.ofString(requestBody, StandardCharsets.UTF_8))
                .build();

        HttpResponse<InputStream> response;
        try {
            response = httpClientSupplier.get().send(request, HttpResponse.BodyHandlers.ofInputStream());
        } catch (HttpTimeoutException ex) {
            return new ProjectionAttemptResult.TransportFailure("timeout");
        } catch (SSLException ex) {
            return new ProjectionAttemptResult.TransportFailure("tls_failure");
        } catch (ConnectException ex) {
            return new ProjectionAttemptResult.TransportFailure("connect_failure");
        } catch (IOException ex) {
            return new ProjectionAttemptResult.TransportFailure("io_failure");
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            return new ProjectionAttemptResult.TransportFailure("interrupted");
        }

        int status = response.statusCode();
        int readLimit = status == 200 ? MAX_SUCCESS_BODY_BYTES : MAX_ERROR_BODY_BYTES;
        byte[] responseBytes;
        try (InputStream bodyStream = response.body()) {
            responseBytes = bodyStream == null ? new byte[0] : bodyStream.readNBytes(readLimit + 1);
        } catch (IOException ex) {
            return new ProjectionAttemptResult.TransportFailure("response_read_failure");
        }

        if (status == 200) {
            if (responseBytes.length > MAX_SUCCESS_BODY_BYTES) {
                return new ProjectionAttemptResult.InvalidSuccessResponse(status, "oversized_success_body");
            }
            return parseAndCorrelateSuccess(fact, status, responseBytes);
        }
        if (status >= 200 && status < 300) {
            return new ProjectionAttemptResult.InvalidSuccessResponse(status, "unexpected_2xx_status");
        }

        String problemCode = extractProblemCode(responseBytes, MAX_ERROR_BODY_BYTES);
        return new ProjectionAttemptResult.HttpRejected(status, problemCode);
    }

    private ProjectionAttemptResult parseAndCorrelateSuccess(GroupFact fact, int status, byte[] responseBytes) {
        if (responseBytes.length == 0) {
            return new ProjectionAttemptResult.InvalidSuccessResponse(status, "empty_success_body");
        }
        String jsonText = decodeStrictUtf8(responseBytes);
        if (jsonText == null) {
            return new ProjectionAttemptResult.InvalidSuccessResponse(status, "invalid_success_utf8");
        }

        Map<String, String> fields = new LinkedHashMap<>();
        try (JsonParser parser = JSON_FACTORY.createParser(ObjectReadContext.empty(), jsonText)) {
            if (parser.nextToken() != JsonToken.START_OBJECT) {
                return new ProjectionAttemptResult.InvalidSuccessResponse(status, "malformed_success_body");
            }
            while (true) {
                JsonToken token = parser.nextToken();
                if (token == JsonToken.END_OBJECT) {
                    break;
                }
                if (token != JsonToken.PROPERTY_NAME) {
                    return new ProjectionAttemptResult.InvalidSuccessResponse(status, "malformed_success_body");
                }
                String fieldName = parser.currentName();
                if (!SUCCESS_FIELDS.contains(fieldName)) {
                    return new ProjectionAttemptResult.InvalidSuccessResponse(status, "unknown_success_property");
                }
                if (fields.containsKey(fieldName)) {
                    return new ProjectionAttemptResult.InvalidSuccessResponse(status, "duplicate_success_property");
                }
                if (parser.nextToken() != JsonToken.VALUE_STRING) {
                    return new ProjectionAttemptResult.InvalidSuccessResponse(status, "invalid_success_field_type");
                }
                fields.put(fieldName, parser.getString());
            }
            if (parser.nextToken() != null) {
                return new ProjectionAttemptResult.InvalidSuccessResponse(status, "trailing_success_content");
            }
        } catch (JacksonException ex) {
            return new ProjectionAttemptResult.InvalidSuccessResponse(status, "malformed_success_body");
        }

        String eventId = fields.get("eventId");
        String groupId = fields.get("groupId");
        String outcome = fields.get("outcome");
        if (eventId == null || groupId == null || outcome == null) {
            return new ProjectionAttemptResult.InvalidSuccessResponse(status, "missing_success_field");
        }
        if (!fact.eventId().equals(eventId)) {
            return new ProjectionAttemptResult.InvalidSuccessResponse(status, "event_id_mismatch");
        }
        if (!fact.groupId().equals(groupId)) {
            return new ProjectionAttemptResult.InvalidSuccessResponse(status, "group_id_mismatch");
        }
        if (!OUTCOME_COMMITTED.equals(outcome) && !OUTCOME_NO_OP.equals(outcome)) {
            return new ProjectionAttemptResult.InvalidSuccessResponse(status, "unknown_outcome");
        }
        return new ProjectionAttemptResult.Succeeded(status, outcome);
    }

    private String extractProblemCode(byte[] responseBytes, int maxBytes) {
        if (responseBytes.length == 0 || responseBytes.length > maxBytes) {
            return null;
        }
        String jsonText = decodeStrictUtf8(responseBytes);
        if (jsonText == null) {
            return null;
        }
        try (JsonParser parser = JSON_FACTORY.createParser(ObjectReadContext.empty(), jsonText)) {
            if (parser.nextToken() != JsonToken.START_OBJECT) {
                return null;
            }
            while (true) {
                JsonToken token = parser.nextToken();
                if (token == JsonToken.END_OBJECT || token == null) {
                    return null;
                }
                if (token != JsonToken.PROPERTY_NAME) {
                    return null;
                }
                String fieldName = parser.currentName();
                JsonToken valueToken = parser.nextToken();
                if ("code".equals(fieldName)) {
                    if (valueToken != JsonToken.VALUE_STRING) {
                        return null;
                    }
                    String code = parser.getString();
                    return code != null && SAFE_PROBLEM_CODE.matcher(code).matches() ? code : null;
                }
                parser.skipChildren();
            }
        } catch (JacksonException ex) {
            return null;
        }
    }

    private static String decodeStrictUtf8(byte[] bytes) {
        try {
            CharsetDecoder decoder = StandardCharsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT);
            return decoder.decode(ByteBuffer.wrap(bytes)).toString();
        } catch (CharacterCodingException ex) {
            return null;
        }
    }

    private static String serializeFact(GroupFact fact) {
        StringWriter writer = new StringWriter(256);
        try (JsonGenerator generator = JSON_FACTORY.createGenerator(ObjectWriteContext.empty(), writer)) {
            generator.writeStartObject();
            generator.writeStringProperty("eventId", fact.eventId());
            generator.writeStringProperty("groupId", fact.groupId());
            switch (fact) {
                case GroupFact.GroupCreatedFact ignored -> {
                    // No additional fields.
                }
                case GroupFact.MemberAddedFact added -> {
                    generator.writeStringProperty("userId", added.userId());
                    generator.writeNumberProperty("membershipRevision", added.membershipRevision());
                }
                case GroupFact.MemberRemovedFact removed -> {
                    generator.writeStringProperty("userId", removed.userId());
                    generator.writeNumberProperty("membershipRevision", removed.membershipRevision());
                }
            }
            generator.writeStringProperty("occurredAt", fact.occurredAt().toString());
            generator.writeEndObject();
        }
        return writer.toString();
    }
}

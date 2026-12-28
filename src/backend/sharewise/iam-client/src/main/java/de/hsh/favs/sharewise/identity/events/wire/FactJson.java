package de.hsh.favs.sharewise.identity.events.wire;

import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.HashSet;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;
import tools.jackson.core.JacksonException;
import tools.jackson.core.StreamReadFeature;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * Strict JSON rules shared by all fact codecs (P9.3a, D2).
 *
 * <p>Decoding fails closed with {@link MalformedFactException} on: a Java type header
 * ({@code __TypeId__} and its relatives), a body above {@link #MAX_BODY_BYTES}, a body that is not
 * strict UTF-8 (including a byte order mark or UTF-16/32), invalid JSON, duplicate or trailing tokens, a non-object
 * document, unknown or missing fields, a wrong content type or logical type, a message ID that
 * differs from {@code eventId}, noncanonical UUIDs, a non-UTC or unparsable {@code occurredAt},
 * and any revision that is not a JSON integer in {@code [1, 2^63-1]}. No scalar is coerced. The
 * content type must be exactly {@code application/json}, without parameters.
 */
public final class FactJson {

    /** Upper bound for an encoded fact body. */
    public static final int MAX_BODY_BYTES = 4096;

    private static final Pattern CANONICAL_UUID =
        Pattern.compile("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}");

    private static final Set<String> JAVA_TYPE_HEADERS =
        Set.of("__TypeId__", "__ContentTypeId__", "__KeyTypeId__");

    private static final JsonMapper JSON = JsonMapper.builder()
        .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
        .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
        .build();

    private FactJson() {
    }

    /** Starts an encoded body with the common fields. */
    public static ObjectNode body(UUID eventId) {
        ObjectNode node = JSON.createObjectNode();
        node.put("eventId", eventId.toString());
        return node;
    }

    /** Finishes an encoded fact; {@code occurredAt} is appended last. */
    public static WireFact encode(String type, UUID eventId, ObjectNode body, Instant occurredAt) {
        body.put("occurredAt", occurredAt.toString());
        return new WireFact(type, eventId.toString(), WireFact.CONTENT_TYPE, JSON.writeValueAsBytes(body));
    }

    /**
     * Checks the envelope and returns the body, which contains exactly {@code fields}.
     *
     * @throws MalformedFactException if any rule is violated
     */
    public static JsonNode decode(WireFact fact, String expectedType, Set<String> fields) {
        Objects.requireNonNull(fact, "fact");
        if (!expectedType.equals(fact.type())) {
            throw new MalformedFactException("unsupported type " + fact.type());
        }
        if (!WireFact.CONTENT_TYPE.equals(fact.contentType())) {
            throw new MalformedFactException("unsupported content type " + fact.contentType());
        }
        for (String header : fact.headers()) {
            if (JAVA_TYPE_HEADERS.contains(header)) {
                throw new MalformedFactException("Java type header " + header + " is not allowed");
            }
        }
        byte[] bytes = fact.body();
        if (bytes.length > MAX_BODY_BYTES) {
            throw new MalformedFactException("body exceeds " + MAX_BODY_BYTES + " bytes");
        }
        String text = strictUtf8(bytes);
        JsonNode body;
        try {
            body = JSON.readTree(text);
        } catch (JacksonException e) {
            throw new MalformedFactException("body is not valid JSON");
        }
        if (body == null || !body.isObject()) {
            throw new MalformedFactException("body is not a JSON object");
        }
        Set<String> present = new HashSet<>();
        for (Map.Entry<String, JsonNode> property : body.properties()) {
            present.add(property.getKey());
        }
        if (!present.equals(fields)) {
            throw new MalformedFactException("body fields " + present + " differ from " + fields);
        }
        UUID eventId = uuid(body, "eventId");
        if (fact.messageId() != null && !fact.messageId().equals(eventId.toString())) {
            throw new MalformedFactException("message_id differs from eventId");
        }
        return body;
    }

    private static String strictUtf8(byte[] bytes) {
        String text;
        try {
            text = StandardCharsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(bytes))
                .toString();
        } catch (CharacterCodingException e) {
            throw new MalformedFactException("body is not valid UTF-8");
        }
        if (text.startsWith("\uFEFF")) {
            throw new MalformedFactException("body starts with a byte order mark");
        }
        return text;
    }

    /** Reads a canonical lowercase UUID string. */
    public static UUID uuid(JsonNode body, String field) {
        JsonNode node = body.get(field);
        if (node == null || !node.isString() || !CANONICAL_UUID.matcher(node.asString()).matches()) {
            throw new MalformedFactException(field + " is not a canonical UUID");
        }
        return UUID.fromString(node.asString());
    }

    /** Reads an ISO-8601 UTC instant ending in {@code Z}. */
    public static Instant instant(JsonNode body, String field) {
        JsonNode node = body.get(field);
        if (node == null || !node.isString() || !node.asString().endsWith("Z")) {
            throw new MalformedFactException(field + " is not a UTC instant");
        }
        try {
            return Instant.parse(node.asString());
        } catch (DateTimeParseException e) {
            throw new MalformedFactException(field + " is not a UTC instant");
        }
    }

    /** Reads a JSON integer in {@code [1, 2^63-1]} without loss or coercion. */
    public static long positiveLong(JsonNode body, String field) {
        JsonNode node = body.get(field);
        if (node == null || !(node.isInt() || node.isLong()) || node.longValue() < 1) {
            throw new MalformedFactException(field + " is not a positive 64-bit JSON integer");
        }
        return node.longValue();
    }
}

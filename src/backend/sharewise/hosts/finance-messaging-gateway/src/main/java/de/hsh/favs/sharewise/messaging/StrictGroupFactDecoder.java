package de.hsh.favs.sharewise.messaging;

import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CharsetDecoder;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import tools.jackson.core.JacksonException;
import tools.jackson.core.JsonParser;
import tools.jackson.core.JsonToken;
import tools.jackson.core.ObjectReadContext;
import tools.jackson.core.StreamReadFeature;
import tools.jackson.core.json.JsonFactory;

/**
 * Strict, non-polymorphic decoder for AMQP Group fact messages (D2, INV-5).
 * Enforces explicit logical type dispatch, requires {@code application/json}, rejects Java type headers, caps body size
 * at 4 KiB, enforces strict UTF-8, rejects unknown/duplicate properties and scalar coercion,
 * and validates canonical UUIDs (UUIDv7 for {@code groupId}) and lossless positive 64-bit
 * integer {@code membershipRevision}.
 */
public final class StrictGroupFactDecoder {

    public static final int MAX_BODY_BYTES = 4096;
    private static final String EXPECTED_CONTENT_TYPE = "application/json";
    /** Headers with which Spring AMQP converters select Java types, in lower case. */
    private static final Set<String> FORBIDDEN_TYPE_HEADERS = Set.of(
            "__typeid__", "__contenttypeid__", "__keytypeid__");

    private static final Set<String> GROUP_CREATED_FIELDS = Set.of("eventId", "groupId", "occurredAt");
    private static final Set<String> MEMBERSHIP_FIELDS = Set.of(
            "eventId", "groupId", "userId", "membershipRevision", "occurredAt");

    /** Positive base-10 integer without sign, leading zeros, decimal point or exponent notation. */
    private static final Pattern STRICT_POSITIVE_INTEGER = Pattern.compile("^[1-9][0-9]{0,18}$");

    private static final JsonFactory JSON_FACTORY = JsonFactory.builder()
            .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
            .build();

    public DecodeResult decode(IncomingGroupMessage message) {
        if (message == null) {
            return new DecodeResult.Invalid("null_message");
        }
        for (String headerName : message.headers().keySet()) {
            if (headerName != null && FORBIDDEN_TYPE_HEADERS.contains(headerName.toLowerCase(Locale.ROOT))) {
                return new DecodeResult.Invalid("forbidden_type_header");
            }
        }
        if (!EXPECTED_CONTENT_TYPE.equals(message.contentType())) {
            return new DecodeResult.Invalid("unsupported_content_type");
        }
        String logicalType = message.type();
        if (logicalType == null
                || (!GroupFact.TYPE_GROUP_CREATED_V1.equals(logicalType)
                        && !GroupFact.TYPE_MEMBER_ADDED_V1.equals(logicalType)
                        && !GroupFact.TYPE_MEMBER_REMOVED_V1.equals(logicalType))) {
            return new DecodeResult.Invalid("unknown_event_type");
        }

        byte[] rawBody = message.body();
        if (rawBody.length == 0) {
            return new DecodeResult.Invalid("empty_body");
        }
        if (rawBody.length > MAX_BODY_BYTES) {
            return new DecodeResult.Invalid("oversized_body");
        }

        String jsonText;
        try {
            CharsetDecoder utf8Decoder = StandardCharsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT);
            jsonText = utf8Decoder.decode(ByteBuffer.wrap(rawBody)).toString();
        } catch (CharacterCodingException ex) {
            return new DecodeResult.Invalid("invalid_utf8");
        }

        boolean expectsMembership = !GroupFact.TYPE_GROUP_CREATED_V1.equals(logicalType);
        Set<String> allowedFields = expectsMembership ? MEMBERSHIP_FIELDS : GROUP_CREATED_FIELDS;

        Map<String, String> stringFields = new LinkedHashMap<>();
        Long membershipRevision = null;

        try (JsonParser parser = JSON_FACTORY.createParser(ObjectReadContext.empty(), jsonText)) {
            JsonToken first = parser.nextToken();
            if (first != JsonToken.START_OBJECT) {
                return new DecodeResult.Invalid("malformed_json");
            }
            while (true) {
                JsonToken token = parser.nextToken();
                if (token == JsonToken.END_OBJECT) {
                    break;
                }
                if (token != JsonToken.PROPERTY_NAME) {
                    return new DecodeResult.Invalid("malformed_json");
                }
                String fieldName = parser.currentName();
                if (!allowedFields.contains(fieldName)) {
                    return new DecodeResult.Invalid("unknown_property");
                }
                JsonToken valueToken = parser.nextToken();
                if ("membershipRevision".equals(fieldName)) {
                    if (membershipRevision != null) {
                        return new DecodeResult.Invalid("duplicate_property");
                    }
                    if (valueToken != JsonToken.VALUE_NUMBER_INT) {
                        return new DecodeResult.Invalid("invalid_membership_revision");
                    }
                    String rawNumber = parser.getString();
                    if (rawNumber == null || !STRICT_POSITIVE_INTEGER.matcher(rawNumber).matches()) {
                        return new DecodeResult.Invalid("invalid_membership_revision");
                    }
                    try {
                        long parsed = Long.parseLong(rawNumber);
                        if (parsed < 1L) {
                            return new DecodeResult.Invalid("invalid_membership_revision");
                        }
                        membershipRevision = parsed;
                    } catch (NumberFormatException ex) {
                        return new DecodeResult.Invalid("invalid_membership_revision");
                    }
                } else {
                    if (stringFields.containsKey(fieldName)) {
                        return new DecodeResult.Invalid("duplicate_property");
                    }
                    if (valueToken != JsonToken.VALUE_STRING) {
                        return new DecodeResult.Invalid("invalid_field_type");
                    }
                    stringFields.put(fieldName, parser.getString());
                }
            }
            if (parser.nextToken() != null) {
                return new DecodeResult.Invalid("trailing_content");
            }
        } catch (JacksonException ex) {
            String messageText = ex.getMessage();
            if (messageText != null && messageText.contains("Duplicate")) {
                return new DecodeResult.Invalid("duplicate_property");
            }
            return new DecodeResult.Invalid("malformed_json");
        }

        String eventId = stringFields.get("eventId");
        String groupId = stringFields.get("groupId");
        String occurredAtRaw = stringFields.get("occurredAt");
        if (eventId == null || groupId == null || occurredAtRaw == null) {
            return new DecodeResult.Invalid("missing_field");
        }
        if (expectsMembership && (!stringFields.containsKey("userId") || membershipRevision == null)) {
            return new DecodeResult.Invalid("missing_field");
        }

        if (!CanonicalIds.isCanonicalUuid(eventId)) {
            return new DecodeResult.Invalid("invalid_event_id");
        }
        if (message.messageId() != null && !message.messageId().equals(eventId)) {
            return new DecodeResult.Invalid("message_id_mismatch");
        }
        if (!CanonicalIds.isCanonicalUuidV7(groupId)) {
            return new DecodeResult.Invalid("invalid_group_id");
        }

        if (!occurredAtRaw.endsWith("Z")) {
            return new DecodeResult.Invalid("invalid_occurred_at");
        }
        Instant occurredAt;
        try {
            occurredAt = Instant.parse(occurredAtRaw);
        } catch (DateTimeParseException ex) {
            return new DecodeResult.Invalid("invalid_occurred_at");
        }

        if (!expectsMembership) {
            return new DecodeResult.Decoded(new GroupFact.GroupCreatedFact(eventId, groupId, occurredAt));
        }

        String userId = stringFields.get("userId");
        if (!CanonicalIds.isCanonicalUuid(userId)) {
            return new DecodeResult.Invalid("invalid_user_id");
        }
        if (GroupFact.TYPE_MEMBER_ADDED_V1.equals(logicalType)) {
            return new DecodeResult.Decoded(
                    new GroupFact.MemberAddedFact(eventId, groupId, userId, membershipRevision, occurredAt));
        }
        return new DecodeResult.Decoded(
                new GroupFact.MemberRemovedFact(eventId, groupId, userId, membershipRevision, occurredAt));
    }
}

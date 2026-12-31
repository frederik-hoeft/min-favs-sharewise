package de.hsh.favs.sharewise.messaging;

import static org.assertj.core.api.Assertions.assertThat;

import de.hsh.favs.sharewise.testsupport.messaging.GoldenFactVectors;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * Unit tests for {@link StrictGroupFactDecoder}, {@link CanonicalIds} and {@link IncomingGroupMessage}
 * covering P96B-T01 and P96B-T02.
 */
class StrictGroupFactDecoderTests {

    private static final String EVENT_ID = "01936f8a-7b1c-7d2e-8f3a-0123456789a1";
    private static final String GROUP_ID_V7 = "01936f8a-7b1c-7d2e-8f3a-0123456789a5";
    private static final String USER_ID = "550e8400-e29b-41d4-a716-446655440000";
    private static final String OCCURRED_AT = "2026-12-25T12:00:00Z";
    private static final long LARGE_REVISION = Long.MAX_VALUE;

    private final StrictGroupFactDecoder decoder = new StrictGroupFactDecoder();

    private static IncomingGroupMessage msg(String type, String messageId, String json) {
        return new IncomingGroupMessage(
                type,
                messageId,
                "application/json",
                "sharewise-groups",
                "publisher-1",
                Map.of(),
                json.getBytes(StandardCharsets.UTF_8));
    }

    @Test
    void decodesAllThreeValidFactTypesAndPreservesLargeRevision() {
        String createdJson = "{\"eventId\":\"" + EVENT_ID
                + "\",\"groupId\":\"" + GROUP_ID_V7
                + "\",\"occurredAt\":\"" + OCCURRED_AT + "\"}";
        DecodeResult createdResult = decoder.decode(msg(GroupFact.TYPE_GROUP_CREATED_V1, EVENT_ID, createdJson));
        assertThat(createdResult).isInstanceOf(DecodeResult.Decoded.class);
        GroupFact created = ((DecodeResult.Decoded) createdResult).fact();
        assertThat(created).isEqualTo(new GroupFact.GroupCreatedFact(
                EVENT_ID, GROUP_ID_V7, Instant.parse(OCCURRED_AT)));

        String addedJson = "{\"eventId\":\"" + EVENT_ID
                + "\",\"groupId\":\"" + GROUP_ID_V7
                + "\",\"userId\":\"" + USER_ID
                + "\",\"membershipRevision\":" + LARGE_REVISION
                + ",\"occurredAt\":\"" + OCCURRED_AT + "\"}";
        DecodeResult addedResult = decoder.decode(msg(GroupFact.TYPE_MEMBER_ADDED_V1, EVENT_ID, addedJson));
        assertThat(addedResult).isInstanceOf(DecodeResult.Decoded.class);
        GroupFact added = ((DecodeResult.Decoded) addedResult).fact();
        assertThat(added).isInstanceOf(GroupFact.MemberAddedFact.class);
        assertThat(((GroupFact.MemberAddedFact) added).membershipRevision()).isEqualTo(LARGE_REVISION);
        assertThat(LARGE_REVISION).isGreaterThan(Integer.MAX_VALUE);

        String removedJson = "{\"eventId\":\"" + EVENT_ID
                + "\",\"groupId\":\"" + GROUP_ID_V7
                + "\",\"userId\":\"" + USER_ID
                + "\",\"membershipRevision\":42"
                + ",\"occurredAt\":\"" + OCCURRED_AT + "\"}";
        DecodeResult removedResult = decoder.decode(msg(GroupFact.TYPE_MEMBER_REMOVED_V1, null, removedJson));
        assertThat(removedResult).isInstanceOf(DecodeResult.Decoded.class);
        assertThat(((DecodeResult.Decoded) removedResult).fact())
                .isEqualTo(new GroupFact.MemberRemovedFact(
                        EVENT_ID, GROUP_ID_V7, USER_ID, 42L, Instant.parse(OCCURRED_AT)));
    }

    @Test
    void acceptsBodyAtExactFourKiBLimitAndRejectsOneByteLarger() {
        String base = "{\"eventId\":\"" + EVENT_ID
                + "\",\"groupId\":\"" + GROUP_ID_V7
                + "\",\"occurredAt\":\"" + OCCURRED_AT + "\"}";
        int paddingNeeded = StrictGroupFactDecoder.MAX_BODY_BYTES - base.length();
        String exactBody = base + " ".repeat(paddingNeeded);
        assertThat(exactBody.getBytes(StandardCharsets.UTF_8)).hasSize(StrictGroupFactDecoder.MAX_BODY_BYTES);
        assertThat(decoder.decode(msg(GroupFact.TYPE_GROUP_CREATED_V1, EVENT_ID, exactBody)))
                .isInstanceOf(DecodeResult.Decoded.class);

        String oversizedBody = exactBody + " ";
        assertThat(decoder.decode(msg(GroupFact.TYPE_GROUP_CREATED_V1, EVENT_ID, oversizedBody)))
                .isEqualTo(new DecodeResult.Invalid("oversized_body"));
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "not-json",
            "[]",
            "{\"eventId\":\"" + EVENT_ID + "\",\"groupId\":\"" + GROUP_ID_V7 + "\",\"occurredAt\":\"" + OCCURRED_AT + "\"} trailing",
            ""
    })
    void rejectsMalformedOrEmptyJson(String json) {
        assertThat(decoder.decode(msg(GroupFact.TYPE_GROUP_CREATED_V1, EVENT_ID, json)))
                .isInstanceOf(DecodeResult.Invalid.class);
    }

    @Test
    void rejectsInvalidUtf8() {
        IncomingGroupMessage invalidUtf8 = new IncomingGroupMessage(
                GroupFact.TYPE_GROUP_CREATED_V1,
                EVENT_ID,
                "application/json",
                "sharewise-groups",
                "publisher-1",
                Map.of(),
                new byte[] {(byte) 0xFF, (byte) 0xFE, '{', '}'});
        assertThat(decoder.decode(invalidUtf8)).isEqualTo(new DecodeResult.Invalid("invalid_utf8"));
    }

    @Test
    void rejectsUnknownAndDuplicatePropertiesAndMissingFields() {
        String unknown = "{\"eventId\":\"" + EVENT_ID
                + "\",\"groupId\":\"" + GROUP_ID_V7
                + "\",\"occurredAt\":\"" + OCCURRED_AT
                + "\",\"extra\":\"nope\"}";
        assertThat(decoder.decode(msg(GroupFact.TYPE_GROUP_CREATED_V1, EVENT_ID, unknown)))
                .isEqualTo(new DecodeResult.Invalid("unknown_property"));

        String duplicate = "{\"eventId\":\"" + EVENT_ID
                + "\",\"eventId\":\"" + EVENT_ID
                + "\",\"groupId\":\"" + GROUP_ID_V7
                + "\",\"occurredAt\":\"" + OCCURRED_AT + "\"}";
        assertThat(decoder.decode(msg(GroupFact.TYPE_GROUP_CREATED_V1, EVENT_ID, duplicate)))
                .isEqualTo(new DecodeResult.Invalid("duplicate_property"));

        String missingOccurredAt = "{\"eventId\":\"" + EVENT_ID
                + "\",\"groupId\":\"" + GROUP_ID_V7 + "\"}";
        assertThat(decoder.decode(msg(GroupFact.TYPE_GROUP_CREATED_V1, EVENT_ID, missingOccurredAt)))
                .isEqualTo(new DecodeResult.Invalid("missing_field"));

        String missingRevision = "{\"eventId\":\"" + EVENT_ID
                + "\",\"groupId\":\"" + GROUP_ID_V7
                + "\",\"userId\":\"" + USER_ID
                + "\",\"occurredAt\":\"" + OCCURRED_AT + "\"}";
        assertThat(decoder.decode(msg(GroupFact.TYPE_MEMBER_ADDED_V1, EVENT_ID, missingRevision)))
                .isEqualTo(new DecodeResult.Invalid("missing_field"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"0", "-1", "\"1\"", "1.0", "1e2", "1E0", "9223372036854775808", "true", "null"})
    void rejectsInvalidMembershipRevisionRepresentations(String rawRevision) {
        String json = "{\"eventId\":\"" + EVENT_ID
                + "\",\"groupId\":\"" + GROUP_ID_V7
                + "\",\"userId\":\"" + USER_ID
                + "\",\"membershipRevision\":" + rawRevision
                + ",\"occurredAt\":\"" + OCCURRED_AT + "\"}";
        assertThat(decoder.decode(msg(GroupFact.TYPE_MEMBER_ADDED_V1, EVENT_ID, json)))
                .isEqualTo(new DecodeResult.Invalid("invalid_membership_revision"));
    }

    @Test
    void rejectsLeadingZeroMembershipRevisionAsMalformedJson() {
        String json = "{\"eventId\":\"" + EVENT_ID
                + "\",\"groupId\":\"" + GROUP_ID_V7
                + "\",\"userId\":\"" + USER_ID
                + "\",\"membershipRevision\":01"
                + ",\"occurredAt\":\"" + OCCURRED_AT + "\"}";
        assertThat(decoder.decode(msg(GroupFact.TYPE_MEMBER_ADDED_V1, EVENT_ID, json)))
                .isEqualTo(new DecodeResult.Invalid("malformed_json"));
    }

    @Test
    void rejectsNonV7GroupIdUppercaseIdsAndInvalidOccurredAt() {
        String uuidV4Group = "{\"eventId\":\"" + EVENT_ID
                + "\",\"groupId\":\"" + USER_ID
                + "\",\"occurredAt\":\"" + OCCURRED_AT + "\"}";
        assertThat(decoder.decode(msg(GroupFact.TYPE_GROUP_CREATED_V1, EVENT_ID, uuidV4Group)))
                .isEqualTo(new DecodeResult.Invalid("invalid_group_id"));

        String uppercaseGroup = "{\"eventId\":\"" + EVENT_ID
                + "\",\"groupId\":\"" + GROUP_ID_V7.toUpperCase(java.util.Locale.ROOT)
                + "\",\"occurredAt\":\"" + OCCURRED_AT + "\"}";
        assertThat(decoder.decode(msg(GroupFact.TYPE_GROUP_CREATED_V1, EVENT_ID, uppercaseGroup)))
                .isEqualTo(new DecodeResult.Invalid("invalid_group_id"));

        String badOffset = "{\"eventId\":\"" + EVENT_ID
                + "\",\"groupId\":\"" + GROUP_ID_V7
                + "\",\"occurredAt\":\"2026-12-25T12:00:00+02:00\"}";
        assertThat(decoder.decode(msg(GroupFact.TYPE_GROUP_CREATED_V1, EVENT_ID, badOffset)))
                .isEqualTo(new DecodeResult.Invalid("invalid_occurred_at"));
    }

    @Test
    void rejectsTypeIdHeaderUnknownTypeUnsupportedContentTypeAndMessageIdMismatch() {
        String validJson = "{\"eventId\":\"" + EVENT_ID
                + "\",\"groupId\":\"" + GROUP_ID_V7
                + "\",\"occurredAt\":\"" + OCCURRED_AT + "\"}";

        Map<String, Object> forbiddenHeaders = new HashMap<>();
        forbiddenHeaders.put("__TypeId__", "de.hsh.favs.sharewise.groups.events.GroupCreatedV1");
        forbiddenHeaders.put("nullable-header", null);
        IncomingGroupMessage withTypeId = new IncomingGroupMessage(
                GroupFact.TYPE_GROUP_CREATED_V1,
                EVENT_ID,
                "application/json",
                "sharewise-groups",
                "publisher-1",
                forbiddenHeaders,
                validJson.getBytes(StandardCharsets.UTF_8));
        assertThat(decoder.decode(withTypeId)).isEqualTo(new DecodeResult.Invalid("forbidden_type_header"));

        assertThat(decoder.decode(msg("groups.group-created.v2", EVENT_ID, validJson)))
                .isEqualTo(new DecodeResult.Invalid("unknown_event_type"));
        assertThat(decoder.decode(msg("de.hsh.favs.sharewise.groups.events.GroupCreatedV1", EVENT_ID, validJson)))
                .isEqualTo(new DecodeResult.Invalid("unknown_event_type"));

        IncomingGroupMessage wrongContentType = new IncomingGroupMessage(
                GroupFact.TYPE_GROUP_CREATED_V1,
                EVENT_ID,
                "text/plain",
                "sharewise-groups",
                "publisher-1",
                Map.of(),
                validJson.getBytes(StandardCharsets.UTF_8));
        assertThat(decoder.decode(wrongContentType)).isEqualTo(new DecodeResult.Invalid("unsupported_content_type"));

        String otherEventId = "01936f8a-7b1c-7d2e-8f3a-0123456789ff";
        assertThat(decoder.decode(msg(GroupFact.TYPE_GROUP_CREATED_V1, otherEventId, validJson)))
                .isEqualTo(new DecodeResult.Invalid("message_id_mismatch"));
    }

    @Test
    void incomingMessageDefensivelyCopiesBodyAndRedactsToString() {
        byte[] source = "secret-payload".getBytes(StandardCharsets.UTF_8);
        IncomingGroupMessage message = new IncomingGroupMessage(
                GroupFact.TYPE_GROUP_CREATED_V1,
                EVENT_ID,
                "application/json",
                "sharewise-groups",
                "broker-user-secret",
                Map.of("x-secret", "val"),
                source);
        source[0] = 'X';
        assertThat(new String(message.body(), StandardCharsets.UTF_8)).isEqualTo("secret-payload");
        assertThat(message.toString())
                .doesNotContain("secret-payload")
                .doesNotContain("broker-user-secret")
                .doesNotContain("x-secret")
                .doesNotContain(EVENT_ID);
    }

    static List<GoldenFactVectors.Vector> groupVectors() {
        return GoldenFactVectors.forOwner("groups");
    }

    /** The producer's shared vectors (P9.3a D2): both sides accept and reject the same messages. */
    @ParameterizedTest
    @MethodSource("groupVectors")
    void agreesWithTheBrokersGoldenVectors(GoldenFactVectors.Vector vector) {
        Map<String, Object> headers = new HashMap<>();
        vector.headers().forEach(name -> headers.put(name, "value"));
        DecodeResult result = decoder.decode(new IncomingGroupMessage(vector.type(), vector.messageId(),
                vector.contentType(), "sharewise-groups", "publisher-1", headers, vector.body()));
        assertThat(result instanceof DecodeResult.Decoded).as(result.toString()).isEqualTo(vector.valid());
    }

    @Test
    void rejectsAMissingContentTypeAndEveryJavaTypeHeader() {
        String json = "{\"eventId\":\"" + EVENT_ID + "\",\"groupId\":\"" + GROUP_ID_V7
                + "\",\"occurredAt\":\"" + OCCURRED_AT + "\"}";
        byte[] body = json.getBytes(StandardCharsets.UTF_8);
        assertThat(decoder.decode(new IncomingGroupMessage(GroupFact.TYPE_GROUP_CREATED_V1, EVENT_ID, null,
                "sharewise-groups", "publisher-1", Map.of(), body)))
                .isEqualTo(new DecodeResult.Invalid("unsupported_content_type"));
        for (String header : List.of("__TypeId__", "__ContentTypeId__", "__KeyTypeId__")) {
            assertThat(decoder.decode(new IncomingGroupMessage(GroupFact.TYPE_GROUP_CREATED_V1, EVENT_ID,
                    "application/json", "sharewise-groups", "publisher-1", Map.of(header, "x"), body)))
                    .isEqualTo(new DecodeResult.Invalid("forbidden_type_header"));
        }
    }
}

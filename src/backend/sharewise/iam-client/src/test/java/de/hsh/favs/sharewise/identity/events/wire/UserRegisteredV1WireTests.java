package de.hsh.favs.sharewise.identity.events.wire;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import de.hsh.favs.sharewise.identity.events.UserRegisteredV1;
import de.hsh.favs.sharewise.testsupport.messaging.GoldenFactVectors;
import de.hsh.favs.sharewise.testsupport.messaging.GoldenFactVectors.Vector;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

/** P93A-T14: the IAM registration fact round-trips and the golden vectors hold. */
class UserRegisteredV1WireTests {

    static List<Vector> vectors() {
        return GoldenFactVectors.forOwner("iam");
    }

    @Test
    void encodesTheD2EnvelopeAndRoundTrips() {
        UserRegisteredV1 event = new UserRegisteredV1(UUID.randomUUID(), UUID.randomUUID(),
            Instant.parse("2026-12-27T08:00:00.123456Z"));

        WireFact fact = UserRegisteredV1Wire.encode(event);

        assertEquals("iam.user-registered.v1", fact.type());
        assertEquals(event.eventId().toString(), fact.messageId());
        assertEquals("application/json", fact.contentType());
        assertEquals(event, UserRegisteredV1Wire.decode(fact));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("vectors")
    void goldenVector(Vector vector) {
        WireFact fact = new WireFact(vector.type(), vector.messageId(), vector.contentType(), vector.body(),
            vector.headers());
        if (vector.valid()) {
            UserRegisteredV1 decoded = UserRegisteredV1Wire.decode(fact);
            assertArrayEquals(vector.body(), UserRegisteredV1Wire.encode(decoded).body());
        } else {
            assertThrows(MalformedFactException.class, () -> UserRegisteredV1Wire.decode(fact));
        }
    }

    @Test
    void rejectsOversizedBodies() {
        String padding = "x".repeat(FactJson.MAX_BODY_BYTES);
        byte[] body = ("{\"eventId\":\"" + padding + "\"}").getBytes(StandardCharsets.UTF_8);

        assertThrows(MalformedFactException.class, () -> UserRegisteredV1Wire.decode(
            new WireFact(UserRegisteredV1Wire.TYPE, null, WireFact.CONTENT_TYPE, body)));
    }

    @Test
    void acceptsAWellFormedBodyOfExactlyTheMaximumSize() {
        UserRegisteredV1 event = new UserRegisteredV1(UUID.randomUUID(), UUID.randomUUID(),
            Instant.parse("2026-12-27T08:00:00Z"));
        String encoded = new String(UserRegisteredV1Wire.encode(event).body(), StandardCharsets.UTF_8);
        String padded = encoded.substring(0, encoded.length() - 1)
            + " ".repeat(FactJson.MAX_BODY_BYTES - encoded.length()) + "}";

        assertEquals(event, UserRegisteredV1Wire.decode(new WireFact(UserRegisteredV1Wire.TYPE,
            null, WireFact.CONTENT_TYPE, padded.getBytes(StandardCharsets.UTF_8))));
    }

    @Test
    void rejectsInvalidUtf8BeforeParsing() {
        byte[] body = {'{', '"', (byte) 0xC3, (byte) 0x28, '"', ':', '1', '}'};

        MalformedFactException failure = assertThrows(MalformedFactException.class,
            () -> UserRegisteredV1Wire.decode(
                new WireFact(UserRegisteredV1Wire.TYPE, null, WireFact.CONTENT_TYPE, body)));
        assertEquals("body is not valid UTF-8", failure.getMessage());
    }

    @Test
    void wireFactIsAValueWithADefensiveBodyCopy() {
        byte[] body = "{}".getBytes(StandardCharsets.UTF_8);
        WireFact fact = new WireFact("t", "m", WireFact.CONTENT_TYPE, body);
        body[0] = 'x';
        fact.body()[1] = 'x';

        assertEquals(new WireFact("t", "m", WireFact.CONTENT_TYPE, "{}".getBytes(StandardCharsets.UTF_8)), fact);
    }
}

package de.hsh.favs.sharewise.identity.events.wire;

import de.hsh.favs.sharewise.identity.events.UserRegisteredV1;
import java.util.Set;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

/** Wire codec for {@code iam.user-registered.v1} (P9.3a, D2). */
public final class UserRegisteredV1Wire {

    /** Logical type and routing key. */
    public static final String TYPE = "iam.user-registered.v1";

    private static final Set<String> FIELDS = Set.of("eventId", "userId", "occurredAt");

    private UserRegisteredV1Wire() {
    }

    public static WireFact encode(UserRegisteredV1 event) {
        ObjectNode body = FactJson.body(event.eventId());
        body.put("userId", event.userId().toString());
        return FactJson.encode(TYPE, event.eventId(), body, event.occurredAt());
    }

    /** @throws MalformedFactException if the message violates the wire contract */
    public static UserRegisteredV1 decode(WireFact fact) {
        JsonNode body = FactJson.decode(fact, TYPE, FIELDS);
        return new UserRegisteredV1(FactJson.uuid(body, "eventId"), FactJson.uuid(body, "userId"),
            FactJson.instant(body, "occurredAt"));
    }
}

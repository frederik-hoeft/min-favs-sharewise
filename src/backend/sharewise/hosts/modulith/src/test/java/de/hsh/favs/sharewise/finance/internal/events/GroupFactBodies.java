package de.hsh.favs.sharewise.finance.internal.events;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

/**
 * Request paths and JSON bodies of the projection routes. The invalid bodies are shared, so that the
 * decoding tests and the HTTP tests against PostgreSQL reject the same inputs.
 */
public final class GroupFactBodies {

    public static final String OCCURRED_AT = "2026-11-26T12:00:00.123456Z";

    private GroupFactBodies() {
    }

    public static String path(UUID group, String route) {
        return FinanceProjectionProtocol.EVENTS.replace("{groupId}", group.toString()) + route;
    }

    public static String created(UUID event, UUID group) {
        return "{\"eventId\":\"%s\",\"groupId\":\"%s\",\"occurredAt\":\"%s\"}".formatted(event, group, OCCURRED_AT);
    }

    public static String membership(UUID event, UUID group, UUID user, long revision) {
        return membership(event.toString(), group.toString(), user.toString(), Long.toString(revision),
            "\"" + OCCURRED_AT + "\"");
    }

    /** The body padded with insignificant whitespace to exactly the given number of bytes. */
    public static String padded(String body, int bytes) {
        return body + " ".repeat(bytes - body.length());
    }

    /** Every invalid form of an otherwise valid membership fact, by description. */
    public static Map<String, String> invalidMemberships(UUID group, UUID user) {
        String event = "01900000-0000-7000-8000-0000000000ab";
        String at = "\"" + OCCURRED_AT + "\"";
        String valid = membership(event, group.toString(), user.toString(), "5", at);
        Map<String, String> bodies = new LinkedHashMap<>();
        bodies.put("empty body", "");
        bodies.put("truncated JSON", valid.substring(0, valid.length() - 1));
        bodies.put("not JSON", "eventId=" + event);
        bodies.put("JSON null", "null");
        bodies.put("empty string", "\"\"");
        bodies.put("array", "[" + valid + "]");
        bodies.put("second value", valid + "{}");
        bodies.put("trailing token", valid + "]");
        bodies.put("unknown field", valid.replace("{", "{\"role\":\"ADMIN\","));
        bodies.put("duplicate field", valid.replace("{", "{\"eventId\":\"" + event + "\","));
        bodies.put("deeply nested", "[".repeat(4000));
        for (String field : new String[] {"eventId", "groupId", "userId", "membershipRevision", "occurredAt"}) {
            String entry = "\"" + field + "\":(\"[^\"]*\"|[0-9]+),?";
            bodies.put("missing " + field, valid.replaceFirst(entry, "").replace(",}", "}"));
            bodies.put("null " + field, valid.replaceFirst("(\"" + field + "\"):(\"[^\"]*\"|[0-9]+)", "$1:null"));
        }
        bodies.put("uppercase event ID", membership(event.toUpperCase(), group.toString(), user.toString(), "5", at));
        bodies.put("unhyphenated user ID",
            membership(event, group.toString(), user.toString().replace("-", ""), "5", at));
        bodies.put("malformed group ID", membership(event, "group", user.toString(), "5", at));
        bodies.put("another group", membership(event, UUID.randomUUID().toString(), user.toString(), "5", at));
        for (String revision : new String[] {"0", "-1", "\"5\"", "\"\"", "5.0", "5.5", "1e3", "true", "[5]",
                "9223372036854775808"}) {
            bodies.put("revision " + revision,
                membership(event, group.toString(), user.toString(), revision, at));
        }
        for (String instant : new String[] {"\"\"", "\"yesterday\"", "\"2026-11-26\"", "\"2026-11-26T12:00:00\"",
                "\"2026-11-26T12:00:00+00:00\"", "\"2026-11-26T13:00:00+01:00\"", "\"2026-13-26T12:00:00Z\"",
                "1764158400"}) {
            bodies.put("occurredAt " + instant,
                membership(event, group.toString(), user.toString(), "5", instant));
        }
        return bodies;
    }

    private static String membership(String event, String group, String user, String revision, String occurredAt) {
        return "{\"eventId\":\"%s\",\"groupId\":\"%s\",\"userId\":\"%s\",\"membershipRevision\":%s,\"occurredAt\":%s}"
            .formatted(event, group, user, revision, occurredAt);
    }
}

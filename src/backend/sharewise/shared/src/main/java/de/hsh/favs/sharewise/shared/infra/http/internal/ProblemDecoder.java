package de.hsh.favs.sharewise.shared.infra.http.internal;

import de.hsh.favs.sharewise.shared.infra.web.ApiProblems;
import de.hsh.favs.sharewise.shared.infra.web.internal.StrictJson;
import java.util.Optional;
import org.springframework.http.MediaType;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Single-pass RFC 9457 problem-document decode for error responses. */
final class ProblemDecoder {
    private static final JsonMapper JSON = StrictJson.mapper();

    private ProblemDecoder() {
    }

    static ProblemDocument read(JdkHttpExchange.WireResponse wire) {
        Optional<MediaType> type = WireMetadata.contentType(wire.contentType());
        if (type.filter(MediaType.APPLICATION_PROBLEM_JSON::equalsTypeAndSubtype).isEmpty()) {
            return new ProblemDocument.None();
        }
        byte[] body = wire.body();
        if (body == null || body.length == 0) {
            return new ProblemDocument.None();
        }
        try {
            JsonNode root = JSON.readTree(body);
            if (root == null || !root.isObject() || !rfc9457MembersValid(root, wire.status())) {
                return new ProblemDocument.Malformed();
            }
            if (!root.has(ApiProblems.CODE_PROPERTY)) {
                return new ProblemDocument.Valid(Optional.empty());
            }
            JsonNode code = root.get(ApiProblems.CODE_PROPERTY);
            if (code == null || !code.isString()) {
                return new ProblemDocument.Malformed();
            }
            String value = code.asString();
            if (value == null || value.isBlank()) {
                return new ProblemDocument.Malformed();
            }
            return new ProblemDocument.Valid(Optional.of(value));
        } catch (RuntimeException invalid) {
            return new ProblemDocument.Malformed();
        }
    }

    private static boolean rfc9457MembersValid(JsonNode root, int httpStatus) {
        if (root.has("status")) {
            JsonNode status = root.get("status");
            if (status == null || !status.isIntegralNumber() || status.asInt() != httpStatus) {
                return false;
            }
        }
        return stringMemberWhenPresent(root, "type")
            && stringMemberWhenPresent(root, "title")
            && stringMemberWhenPresent(root, "detail")
            && stringMemberWhenPresent(root, "instance");
    }

    private static boolean stringMemberWhenPresent(JsonNode root, String name) {
        if (!root.has(name)) {
            return true;
        }
        JsonNode value = root.get(name);
        return value != null && value.isString();
    }

    sealed interface ProblemDocument {
        record None() implements ProblemDocument {}
        record Valid(Optional<String> code) implements ProblemDocument {}
        record Malformed() implements ProblemDocument {}
    }
}

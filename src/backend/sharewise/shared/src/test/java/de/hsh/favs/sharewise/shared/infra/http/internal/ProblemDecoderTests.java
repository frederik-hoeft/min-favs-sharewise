package de.hsh.favs.sharewise.shared.infra.http.internal;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.util.Optional;
import org.junit.jupiter.api.Test;

class ProblemDecoderTests {
    @Test
    void matchingRfc9457MembersYieldAValidCode() {
        ProblemDecoder.ProblemDocument document = ProblemDecoder.read(wire(404,
            "{\"status\":404,\"title\":\"Missing\",\"code\":\"group_not_found\"}"));
        ProblemDecoder.ProblemDocument.Valid valid = assertInstanceOf(ProblemDecoder.ProblemDocument.Valid.class, document);
        assertEquals(Optional.of("group_not_found"), valid.code());
    }

    @Test
    void contradictoryStatusIsMalformed() {
        ProblemDecoder.ProblemDocument document = ProblemDecoder.read(wire(404,
            "{\"status\":503,\"title\":42,\"code\":\"group_not_found\"}"));
        assertInstanceOf(ProblemDecoder.ProblemDocument.Malformed.class, document);
    }

    @Test
    void nonProblemJsonIsNone() {
        ProblemDecoder.ProblemDocument document = ProblemDecoder.read(
            new JdkHttpExchange.WireResponse(404, "{\"code\":\"group_not_found\"}".getBytes(StandardCharsets.UTF_8),
                false, Optional.of("text/plain")));
        assertInstanceOf(ProblemDecoder.ProblemDocument.None.class, document);
    }

    @Test
    void blankCodeIsMalformed() {
        ProblemDecoder.ProblemDocument document = ProblemDecoder.read(wire(503, "{\"code\":\"  \"}"));
        assertInstanceOf(ProblemDecoder.ProblemDocument.Malformed.class, document);
    }

    @Test
    void extensionMembersRemainValid() {
        ProblemDecoder.ProblemDocument document = ProblemDecoder.read(wire(404,
            "{\"code\":\"group_not_found\",\"fieldErrors\":[\"x\"]}"));
        ProblemDecoder.ProblemDocument.Valid valid = assertInstanceOf(ProblemDecoder.ProblemDocument.Valid.class, document);
        assertTrue(valid.code().isPresent());
    }

    private static JdkHttpExchange.WireResponse wire(int status, String json) {
        return new JdkHttpExchange.WireResponse(status, json.getBytes(StandardCharsets.UTF_8), false,
            Optional.of("application/problem+json"));
    }
}

package de.hsh.favs.sharewise.shared.infra.http.internal;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;

class WireMetadataTests {
    @Test
    void absentAndValidMediaTypesAreNotProtocolViolations() {
        assertFalse(WireMetadata.invalidContentType(Optional.empty()));
        assertFalse(WireMetadata.invalidContentType(Optional.of("text/plain")));
        assertEquals(Optional.of(MediaType.APPLICATION_PROBLEM_JSON),
            WireMetadata.contentType(Optional.of("application/problem+json")));
        assertFalse(WireMetadata.protocolViolation(
            new JdkHttpExchange.WireResponse(503, new byte[0], false, Optional.of("text/plain"))));
        assertFalse(WireMetadata.protocolViolation(
            new JdkHttpExchange.WireResponse(503, new byte[0], false, Optional.empty())));
    }

    @Test
    void presentBlankOrUnparseableContentTypeIsAProtocolViolation() {
        assertTrue(WireMetadata.invalidContentType(Optional.of("")));
        assertTrue(WireMetadata.invalidContentType(Optional.of(" ")));
        assertTrue(WireMetadata.invalidContentType(Optional.of("application/problem+json, text/plain")));
        assertTrue(WireMetadata.protocolViolation(
            new JdkHttpExchange.WireResponse(503, new byte[0], false, Optional.of(""))));
        assertTrue(WireMetadata.protocolViolation(new JdkHttpExchange.WireResponse(503, new byte[0], false,
            Optional.of("application/problem+json, text/plain"))));
        assertTrue(WireMetadata.protocolViolation(
            new JdkHttpExchange.WireResponse(503, new byte[0], false, Optional.empty(), true)));
    }
}

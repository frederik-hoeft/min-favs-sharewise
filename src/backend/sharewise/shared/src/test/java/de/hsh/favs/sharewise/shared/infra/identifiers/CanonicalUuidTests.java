package de.hsh.favs.sharewise.shared.infra.identifiers;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class CanonicalUuidTests {
    private static final UUID ID = UUID.fromString("12345678-1234-4123-8123-1234567890ab");

    @Test
    void parseAcceptsOnlyLowercaseHyphenatedRoundTrip() {
        assertEquals(Optional.of(ID), CanonicalUuid.parse(ID.toString()));
        assertTrue(CanonicalUuid.parse(ID.toString().toUpperCase()).isEmpty());
        assertTrue(CanonicalUuid.parse(ID.toString().replace("-", "")).isEmpty());
        assertTrue(CanonicalUuid.parse("1-2-3-4-5").isEmpty());
        assertTrue(CanonicalUuid.parse("not-a-uuid").isEmpty());
        assertTrue(CanonicalUuid.parse(null).isEmpty());
    }
}

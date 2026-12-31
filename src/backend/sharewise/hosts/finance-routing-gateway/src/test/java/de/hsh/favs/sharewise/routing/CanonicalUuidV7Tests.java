package de.hsh.favs.sharewise.routing;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;

class CanonicalUuidV7Tests {

    @ParameterizedTest
    @ValueSource(strings = {
            "01900000-0000-7000-8000-000000000000",
            "01900000-0000-7fff-9abc-def012345678",
            "ffffffff-ffff-7fff-afff-ffffffffffff",
            "12345678-9abc-7def-b012-3456789abcdf"
    })
    void acceptsCanonicalLowercaseRfc9562UuidV7(String value) {
        assertTrue(CanonicalUuidV7.isValid(value));
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {
            "01900000-0000-7000-8000-00000000000A",
            "01900000-0000-4000-8000-000000000000",
            "01900000-0000-1000-8000-000000000000",
            "01900000-0000-7000-7000-000000000000",
            "01900000-0000-7000-c000-000000000000",
            "01900000000070008000000000000000",
            "01900000-0000-7000-8000-00000000000",
            "01900000-0000-7000-8000-0000000000000",
            "not-a-uuid"
    })
    void rejectsNonCanonicalOrNonV7Values(String value) {
        assertFalse(CanonicalUuidV7.isValid(value));
    }

    @Test
    void acceptsAllFourRfcVariantNibbles() {
        assertTrue(CanonicalUuidV7.isValid("01900000-0000-7000-8000-000000000001"));
        assertTrue(CanonicalUuidV7.isValid("01900000-0000-7000-9000-000000000001"));
        assertTrue(CanonicalUuidV7.isValid("01900000-0000-7000-a000-000000000001"));
        assertTrue(CanonicalUuidV7.isValid("01900000-0000-7000-b000-000000000001"));
    }
}

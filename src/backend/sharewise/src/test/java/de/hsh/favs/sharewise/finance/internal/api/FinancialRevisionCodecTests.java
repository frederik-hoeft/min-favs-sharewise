package de.hsh.favs.sharewise.finance.internal.api;

import static org.junit.jupiter.api.Assertions.*;

import de.hsh.favs.sharewise.finance.internal.group.FinancialRevision;
import org.junit.jupiter.api.Test;

class FinancialRevisionCodecTests {
    @Test
    void canonicalLiteralEncodingsAndOrdering() {
        long[] values = {0, 1, 255, 256, 4294967296L, Long.MAX_VALUE};
        String[] tokens = {"0000000000000000", "0000000000000001", "00000000000000ff",
                "0000000000000100", "0000000100000000", "7fffffffffffffff"};
        for (int i = 0; i < values.length; i++) {
            FinancialRevision revision = new FinancialRevision(values[i]);
            assertEquals(tokens[i], FinancialRevisionCodec.encode(revision));
            assertEquals(revision, FinancialRevisionCodec.decode(tokens[i]));
            if (i > 0) {
                assertTrue(revision.compareTo(FinancialRevisionCodec.decode(tokens[i - 1])) > 0);
                assertTrue(tokens[i].compareTo(tokens[i - 1]) > 0);
                assertEquals(revision, revision.requirePositive());
            }
        }
        assertThrows(IllegalArgumentException.class, () -> FinancialRevisionCodec.decode(tokens[0]).requirePositive());
    }

    @Test
    void rejectsNoncanonicalOrOutOfRangeCoordinates() {
        for (String token : new String[]{null, "0", "00000000000000001", "00000000000000FF", "8000000000000000",
                "-000000000000001", "0x00000000000001", " 000000000000001", "000000000000000g", "0000000000000001\n"}) {
            assertThrows(IllegalArgumentException.class, () -> FinancialRevisionCodec.decode(token));
        }
        assertThrows(IllegalArgumentException.class, () -> new FinancialRevision(-1));
    }
}

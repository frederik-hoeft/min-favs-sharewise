package de.hsh.favs.sharewise.shared.infra.identifiers;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Random;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class UuidComparatorsTests {
    @Test
    void comparesBothHalvesAsUnsigned() {
        UUID low = new UUID(0, 0);
        UUID beforeLowBoundary = new UUID(0, Long.MAX_VALUE);
        UUID afterLowBoundary = new UUID(0, Long.MIN_VALUE);
        UUID beforeHighBoundary = new UUID(Long.MAX_VALUE, -1);
        UUID afterHighBoundary = new UUID(Long.MIN_VALUE, 0);
        UUID highest = new UUID(-1, -1);
        List<UUID> expected = List.of(low, beforeLowBoundary, afterLowBoundary,
                beforeHighBoundary, afterHighBoundary, highest);
        assertEquals(expected, List.of(highest, afterHighBoundary, afterLowBoundary, low,
                beforeHighBoundary, beforeLowBoundary).stream().sorted(UuidComparators.CANONICAL).toList());
        assertEquals(0, UuidComparators.CANONICAL.compare(low, new UUID(0, 0)));
        assertTrue(UuidComparators.CANONICAL.compare(afterLowBoundary, beforeLowBoundary) > 0);
        assertTrue(UuidComparators.CANONICAL.compare(afterHighBoundary, beforeHighBoundary) > 0);
    }

    @Test
    void agreesWithLexicalOrderingForDeterministicUuidSample() {
        Random random = new Random(9562L);
        List<UUID> ids = new ArrayList<>();
        for (int i = 0; i < 2048; i++) {
            ids.add(new UUID(random.nextLong(), random.nextLong()));
            // Exercise the second half even when the first halves are equal.
            ids.add(new UUID(0, random.nextLong()));
        }
        assertEquals(ids.stream().sorted(Comparator.comparing(UUID::toString)).toList(),
                ids.stream().sorted(UuidComparators.CANONICAL).toList());
    }
}

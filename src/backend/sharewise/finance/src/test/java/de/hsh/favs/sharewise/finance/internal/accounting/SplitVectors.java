package de.hsh.favs.sharewise.finance.internal.accounting;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.util.List;
import tools.jackson.databind.json.JsonMapper;

/** The mathematical split corpus shared with TypeScript; these are not REST DTOs. */
public final class SplitVectors {

    private SplitVectors() {
    }

    public record Vector(String name, String totalAmountMinor, List<String> participantIds, String strategy,
                         List<Share> allocations, List<Share> expected, String error) {}

    public record Share(String participantId, String amountMinor) {}

    private record Corpus(int version, List<Vector> cases) {}

    public static List<Vector> load() {
        String resources = System.getProperty("sharewise.test.resources");
        assertNotNull(resources, "Shared test resources directory required");
        Path file = Path.of(resources, "finance/split-vectors.json").normalize();
        Corpus corpus = JsonMapper.builder().build().readValue(file.toFile(), Corpus.class);
        assertEquals(2, corpus.version());
        assertTrue(corpus.cases().size() >= 34);
        return corpus.cases();
    }
}

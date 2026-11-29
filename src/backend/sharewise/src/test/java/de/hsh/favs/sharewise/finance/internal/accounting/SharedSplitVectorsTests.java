package de.hsh.favs.sharewise.finance.internal.accounting;

import static org.junit.jupiter.api.Assertions.*;

import de.hsh.favs.sharewise.shared.result.Result;
import java.math.BigInteger;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.stream.Stream;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.TestFactory;
import tools.jackson.databind.json.JsonMapper;

/** Uses the same mathematical corpus as TypeScript; these are not REST DTOs. */
class SharedSplitVectorsTests {
    private record Corpus(int version, List<Vector> cases) {}
    private record Vector(String name, String totalAmountMinor, List<String> participantIds, String strategy,
                          List<Share> allocations, List<Share> expected, String error) {}
    private record Share(String participantId, String amountMinor) {}

    @TestFactory
    Stream<DynamicTest> sharedCases() {
        String basedir = System.getProperty("basedir");
        assertNotNull(basedir, "Maven test module directory required");
        Path file = Path.of(basedir, "../../../docs/internal/tasks/p4.4-finance-workspace/split-vectors.json").normalize();
        Corpus corpus = JsonMapper.builder().build().readValue(file.toFile(), Corpus.class);
        assertEquals(2, corpus.version());
        assertTrue(corpus.cases().size() >= 29);
        return corpus.cases().stream().map(vector -> DynamicTest.dynamicTest(vector.name(), () -> verify(vector)));
    }

    private static void verify(Vector vector) {
        Result<List<Allocation>, SplitIssue> actual = execute(vector);
        if (vector.error() != null) {
            assertNull(vector.expected());
            assertEquals(Result.err(SplitIssue.valueOf(vector.error().toUpperCase(Locale.ROOT))), actual);
        } else {
            assertNotNull(vector.expected());
            List<Share> shares = actual.fold(allocations -> allocations.stream().map(a ->
                    new Share(a.participantId().toString(), Integer.toString(a.amount().value()))).toList(),
                    issue -> { throw new AssertionError(issue); });
            assertEquals(vector.expected(), shares);
        }
    }

    private static Result<List<Allocation>, SplitIssue> execute(Vector vector) {
        Money total;
        try { total = parseMoney(vector.totalAmountMinor()); }
        catch (IllegalArgumentException ex) { return Result.err(SplitIssue.INVALID_TOTAL); }
        List<UUID> ids;
        try { ids = vector.participantIds().stream().map(SharedSplitVectorsTests::parseUuid).toList(); }
        catch (IllegalArgumentException ex) { return Result.err(SplitIssue.INVALID_PARTICIPANTS); }
        SplitConfiguration configuration;
        if ("equal".equals(vector.strategy())) {
            configuration = new SplitConfiguration.Equal();
        } else if ("fixed".equals(vector.strategy())) {
            List<AllocationCandidate> candidates = new ArrayList<>();
            for (Share share : vector.allocations()) {
                UUID id;
                Money amount;
                try { id = parseUuid(share.participantId()); }
                catch (IllegalArgumentException ex) { return Result.err(SplitIssue.INVALID_ALLOCATIONS); }
                try { amount = parseMoney(share.amountMinor()); }
                catch (IllegalArgumentException ex) { return Result.err(SplitIssue.INVALID_SHARE); }
                candidates.add(new AllocationCandidate(id, amount));
            }
            configuration = new SplitConfiguration.Fixed(candidates);
        } else {
            throw new AssertionError("Unknown vector strategy " + vector.strategy());
        }
        return SplitCalculator.calculateSplit(total, ids, configuration);
    }

    private static Money parseMoney(String text) {
        if (!text.matches("0|-?[1-9][0-9]*")) throw new IllegalArgumentException("Noncanonical amount");
        return Money.ofMinor(new BigInteger(text));
    }

    private static UUID parseUuid(String text) {
        UUID uuid = UUID.fromString(text);
        if (!uuid.toString().equals(text)) throw new IllegalArgumentException("Noncanonical UUID");
        return uuid;
    }
}

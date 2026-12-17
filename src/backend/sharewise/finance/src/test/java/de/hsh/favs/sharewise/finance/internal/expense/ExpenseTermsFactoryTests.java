package de.hsh.favs.sharewise.finance.internal.expense;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import de.hsh.favs.sharewise.finance.internal.accounting.Allocation;
import de.hsh.favs.sharewise.finance.internal.accounting.AllocationCandidate;
import de.hsh.favs.sharewise.finance.internal.accounting.ExpenseAmount;
import de.hsh.favs.sharewise.finance.internal.accounting.Money;
import de.hsh.favs.sharewise.finance.internal.accounting.SplitCalculator;
import de.hsh.favs.sharewise.finance.internal.accounting.SplitConfiguration;
import de.hsh.favs.sharewise.finance.internal.accounting.SplitVectors;
import de.hsh.favs.sharewise.finance.internal.expense.ExpenseTermsFactory.Correction;
import de.hsh.favs.sharewise.finance.internal.group.FinancialRevision;
import de.hsh.favs.sharewise.finance.internal.history.SplitStrategy;
import de.hsh.favs.sharewise.shared.result.Result;
import de.hsh.favs.sharewise.shared.validation.ValidationError;
import de.hsh.favs.sharewise.shared.validation.ValidationErrors;
import java.math.BigInteger;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Stream;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestFactory;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;

/** EXM-I03 to I05, I08 / EXM-T04: request validation with the field paths of the wire contract. */
class ExpenseTermsFactoryTests {

    private static final String A = "20000000-0000-4000-8000-000000000001";
    private static final String B = "20000000-0000-4000-8000-000000000002";
    private static final String C = "20000000-0000-4000-8000-00000000000c";
    private static final long MAX = 2147483647L;
    private static final BigInteger HUGE = BigInteger.TEN.pow(400);

    /**
     * Vectors without a counterpart in an expense request: noninteger amounts fail JSON decoding, and
     * a fixed request cannot name participants apart from its shares.
     */
    private static final List<String> NOT_REPRESENTABLE = List.of(
        "fractional total", "noncanonical total", "missing fixed share", "extra fixed share", "duplicate fixed share",
        "fractional share", "precedence: duplicate participants before missing fixed shares",
        "precedence: unselected participant before negative share",
        "precedence: duplicate fixed participant before its negative share",
        "precedence: negative first share before later duplicate");

    private final ExpenseTermsFactory factory = new ExpenseTermsFactory();

    @Test
    void equalRequestYieldsNormalizedTermsAndCalculatedShares() {
        assertEquals(Result.ok(new ExpenseTerms(new ExpenseName("Lunch"),
                Optional.of(new ExpenseDescription("At the lake\nwith tip")),
                new ExpenseSplit(SplitStrategy.EQUAL, new ExpenseAmount(1001), List.of(allocation(A, 501), allocation(B, 500))))),
            factory.createFrom(new ExpenseInput(" Lunch ", " At the lake\nwith tip ", integer(1001), "equal",
                List.of(B, A), null)));
    }

    @Test
    void fixedRequestKeepsItsSharesIncludingZero() {
        assertEquals(Result.ok(new ExpenseTerms(new ExpenseName("Lunch"), Optional.empty(),
                new ExpenseSplit(SplitStrategy.FIXED, new ExpenseAmount((int) MAX),
                    List.of(allocation(A, 0), allocation(B, (int) MAX))))),
            factory.createFrom(fixed(MAX, share(B, MAX), share(A, 0))));
    }

    @TestFactory
    Stream<DynamicTest> sharedSplitVectors() {
        List<SplitVectors.Vector> vectors = SplitVectors.load();
        List<String> names = vectors.stream().map(SplitVectors.Vector::name).toList();
        assertTrue(names.containsAll(NOT_REPRESENTABLE), "Stale exclusions");
        return vectors.stream().filter(vector -> !NOT_REPRESENTABLE.contains(vector.name()))
            .map(vector -> DynamicTest.dynamicTest(vector.name(), () -> verify(vector)));
    }

    private void verify(SplitVectors.Vector vector) {
        boolean equal = vector.strategy().equals("equal");
        Result<ExpenseTerms, ValidationErrors> actual = factory.createFrom(new ExpenseInput("Vector", null,
            new BigInteger(vector.totalAmountMinor()), vector.strategy(), equal ? vector.participantIds() : null,
            equal ? null : vector.allocations().stream()
                .map(share -> new ExpenseInput.Share(share.participantId(), new BigInteger(share.amountMinor()))).toList()));
        if (vector.error() == null) {
            List<SplitVectors.Share> shares = terms(actual).split().shares().stream().map(share -> new SplitVectors.Share(
                share.participantId().toString(), Integer.toString(share.amount().value()))).toList();
            assertEquals(vector.expected(), shares);
            return;
        }
        String field = switch (vector.error()) {
            case "invalid_total" -> "totalAmountMinor";
            case "invalid_participants" -> "participantIds";
            case "invalid_share" -> "allocations[";
            case "nonconservation" -> "allocations:sum_mismatch";
            default -> throw new AssertionError("Unexpected vector error " + vector.error());
        };
        List<String> errors = errors(actual);
        assertTrue(errors.stream().anyMatch(error -> error.startsWith(field)), errors::toString);
    }

    /** Detection and calculator accept exactly the same splits, so validated input never fails afterwards. */
    @Test
    void acceptsExactlyTheSplitsThatTheCalculatorAccepts() {
        List<Long> totals = List.of(-1L, 0L, 1L, 2L, MAX, MAX + 1);
        List<ExpenseInput.Share> elements = new ArrayList<>();
        for (String participant : List.of(A, B)) {
            for (long amount : new long[] {-1, 0, 1, MAX, MAX + 1}) {
                elements.add(share(participant, amount));
            }
        }
        List<List<ExpenseInput.Share>> lists = new ArrayList<>(List.of(List.of()));
        for (ExpenseInput.Share first : elements) {
            lists.add(List.of(first));
            for (ExpenseInput.Share second : elements) {
                lists.add(List.of(first, second));
            }
        }
        int accepted = 0;
        for (long total : totals) {
            for (List<ExpenseInput.Share> list : lists) {
                List<UUID> participants = list.stream().map(share -> UUID.fromString(share.participantId())).toList();
                List<AllocationCandidate> candidates = list.stream().map(share -> new AllocationCandidate(
                    UUID.fromString(share.participantId()), Money.ofMinor(share.amountMinor()))).toList();
                boolean fixedValid = SplitCalculator.calculateSplit(Money.ofMinor(total), participants,
                    new SplitConfiguration.Fixed(candidates)).isSuccess();
                assertEquals(fixedValid, factory.createFrom(fixed(total, list.toArray(ExpenseInput.Share[]::new))).isSuccess(),
                    () -> "fixed " + total + " " + list);
                boolean equalValid = SplitCalculator.calculateSplit(Money.ofMinor(total), participants,
                    new SplitConfiguration.Equal()).isSuccess();
                assertEquals(equalValid, factory.createFrom(equal(total,
                        list.stream().map(ExpenseInput.Share::participantId).toArray(String[]::new))).isSuccess(),
                    () -> "equal " + total + " " + list);
                accepted += (fixedValid ? 1 : 0) + (equalValid ? 1 : 0);
            }
        }
        assertTrue(accepted > 0);
    }

    @Test
    void totalsOutsideTheRangeAreFieldErrorsHoweverLarge() {
        for (BigInteger total : List.of(integer(0), integer(-1), integer(MAX + 1), HUGE, HUGE.negate(),
                BigInteger.TWO.pow(32).add(BigInteger.ONE), BigInteger.TWO.pow(64).add(BigInteger.ONE))) {
            assertErrors(new ExpenseInput("Lunch", null, total, "equal", List.of(A), null), "totalAmountMinor:out_of_range");
        }
        assertErrors(new ExpenseInput("Lunch", null, null, "equal", List.of(A), null), "totalAmountMinor:required");
        assertTrue(factory.createFrom(equal(1, A)).isSuccess());
        assertTrue(factory.createFrom(equal(MAX, A)).isSuccess());
    }

    @Test
    void sharesOutsideTheRangeAreReportedAtTheirRequestIndex() {
        assertErrors(new ExpenseInput("Lunch", null, integer(1), "fixed", null, List.of(share(B, -1), share(A, 0),
                new ExpenseInput.Share(C, HUGE))),
            "allocations[0].amountMinor:out_of_range", "allocations[2].amountMinor:out_of_range");
        assertErrors(fixed(MAX, share(A, MAX + 1)), "allocations[0].amountMinor:out_of_range");
        // 2^64 + 1 would be a valid share of 1 if it were narrowed.
        assertErrors(new ExpenseInput("Lunch", null, integer(1), "fixed", null,
                List.of(new ExpenseInput.Share(A, BigInteger.TWO.pow(64).add(BigInteger.ONE)))),
            "allocations[0].amountMinor:out_of_range");
    }

    @Test
    void sharesMustSumToTheTotal() {
        assertErrors(fixed(100, share(A, 60), share(B, 39)), "allocations:sum_mismatch");
        assertErrors(fixed(100, share(A, 60), share(B, 41)), "allocations:sum_mismatch");
        assertErrors(fixed(MAX, share(A, MAX), share(B, MAX)), "allocations:sum_mismatch");
        assertErrors(new ExpenseInput(" ", null, integer(100), "fixed", null, List.of(share(A, 1))),
            "name:required", "allocations:sum_mismatch");
    }

    @Test
    void theSumIsNotJudgedWhileTheTotalOrAShareIsInvalid() {
        assertErrors(fixed(0, share(A, 60)), "totalAmountMinor:out_of_range");
        assertErrors(fixed(100, share(A, 60), share(A, 60)), "allocations[1].participantId:duplicate");
    }

    @Test
    void missingAndEmptyListsAreRequired() {
        assertErrors(equal(100), "participantIds:required");
        assertErrors(new ExpenseInput("Lunch", null, integer(100), "equal", null, null), "participantIds:required");
        assertErrors(fixed(100), "allocations:required");
        assertErrors(new ExpenseInput("Lunch", null, integer(100), "fixed", null, null), "allocations:required");
    }

    @Test
    void aListOfTheOtherStrategyIsNeverIgnored() {
        assertErrors(new ExpenseInput("Lunch", null, integer(100), "equal", List.of(A), List.of(share(A, 100))),
            "allocations:not_allowed");
        assertErrors(new ExpenseInput("Lunch", null, integer(100), "fixed", List.of(A), List.of(share(A, 100))),
            "participantIds:not_allowed");
        assertErrors(new ExpenseInput("Lunch", null, integer(100), "equal", List.of(A), List.of()),
            "allocations:not_allowed");
        assertErrors(new ExpenseInput("Lunch", null, integer(100), "equal", null, List.of(share(A, 100))),
            "allocations:not_allowed", "participantIds:required");
        assertErrors(new ExpenseInput("Lunch", null, integer(100), "fixed", List.of(A), null),
            "participantIds:not_allowed", "allocations:required");
    }

    /** The other strategy's list is an error of the request, but it does not hide a mismatched sum (EXM-I08). */
    @Test
    void aListOfTheOtherStrategyDoesNotPreventCheckingTheSum() {
        assertErrors(new ExpenseInput("Lunch", null, integer(100), "fixed", List.of(A), List.of(share(A, 60))),
            "participantIds:not_allowed", "allocations:sum_mismatch");
        assertErrors(new ExpenseInput(" ", "\t", integer(100), "fixed", List.of("x"),
                List.of(share(A, 60), share(B, 41))),
            "name:required", "description:control_character", "participantIds:not_allowed", "allocations:sum_mismatch");
        assertErrors(new ExpenseInput("Lunch", null, integer(100), "fixed", List.of(A),
                List.of(share(A, 60), share("x", 40))),
            "participantIds:not_allowed", "allocations[1].participantId:invalid");
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(strings = {"", "EQUAL", "Equal", " equal", "percentage"})
    void anUnknownStrategyIsRejectedAndMalformedElementsAreStillReported(String strategy) {
        String expected = "splitStrategy:" + (strategy == null ? "required" : "invalid");
        assertErrors(new ExpenseInput("Lunch", null, integer(100), strategy, List.of(A), null), expected);
        assertErrors(new ExpenseInput("Lunch", null, integer(100), strategy, null, null), expected);
        assertErrors(new ExpenseInput("Lunch", null, integer(100), strategy, List.of("x"), List.of(share(A, -1))),
            expected, "participantIds[0]:invalid", "allocations[0].amountMinor:out_of_range");
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "x", "1-1-1-1-1", "20000000-0000-4000-8000-00000000000C",
        " 20000000-0000-4000-8000-00000000000c", "{20000000-0000-4000-8000-00000000000c}",
        "2000000000004000800000000000000c", "20000000-0000-4000-8000-00000000000c0"})
    void onlyCanonicalParticipantIdsAreAccepted(String participant) {
        assertErrors(equal(100, A, participant), "participantIds[1]:invalid");
        assertErrors(fixed(100, share(A, 50), share(participant, 50)), "allocations[1].participantId:invalid");
    }

    @Test
    void duplicatesAreReportedAtEveryRepetition() {
        assertErrors(equal(100, A, B, A, A), "participantIds[2]:duplicate", "participantIds[3]:duplicate");
        assertErrors(fixed(100, share(A, 50), share(B, 0), share(A, 50)), "allocations[2].participantId:duplicate");
    }

    @Test
    void missingElementsAreReportedAtTheirPosition() {
        assertErrors(new ExpenseInput("Lunch", null, integer(100), "equal", Arrays.asList(A, null), null),
            "participantIds[1]:required");
        assertErrors(new ExpenseInput("Lunch", null, integer(100), "fixed", null,
                Arrays.asList(null, new ExpenseInput.Share(null, null), share(A, 100))),
            "allocations[0]:required", "allocations[1].participantId:required", "allocations[1].amountMinor:required");
    }

    @Test
    void everyDetectableErrorIsReportedAtOnce() {
        assertErrors(new ExpenseInput(" ", "Tab\there", HUGE, "fixed", List.of(A),
                List.of(share("x", -1), share(B, 1), share(B, MAX + 1))),
            "name:required", "description:control_character", "totalAmountMinor:out_of_range",
            "participantIds:not_allowed", "allocations[0].participantId:invalid", "allocations[0].amountMinor:out_of_range",
            "allocations[2].participantId:duplicate", "allocations[2].amountMinor:out_of_range");
        assertErrors(new ExpenseInput(null, null, null, null, null, null),
            "name:required", "totalAmountMinor:required", "splitStrategy:required");
    }

    @Test
    void onlyTheFirstHundredErrorsAreReportedAndPropertyErrorsComeFirst() {
        List<String> hundred = errors(factory.createFrom(new ExpenseInput("Lunch", null, integer(1), "equal",
            Collections.nCopies(100, "x"), null)));
        assertEquals(100, hundred.size());
        assertEquals("participantIds[99]:invalid", hundred.getLast());

        List<String> limited = errors(factory.createFrom(new ExpenseInput(" ", "\t", integer(0), "fixed", List.of(),
            Collections.nCopies(200_000, new ExpenseInput.Share(null, null)))));
        assertEquals(100, limited.size());
        assertEquals(List.of("name:required", "description:control_character", "totalAmountMinor:out_of_range",
            "participantIds:not_allowed", "allocations[0].participantId:required", "allocations[0].amountMinor:required"),
            limited.subList(0, 6));
        assertEquals("allocations[47].amountMinor:required", limited.getLast());
    }

    @Test
    void aCorrectionReportsAnInvalidExpectedRevisionFirstAndWithinTheLimit() {
        ValidationError revision = new ValidationError("expectedRevision", "required", "Enter the expected revision.");
        Result<Correction, ValidationErrors> rejected = factory.correctionFrom(Result.err(revision),
            new ExpenseInput("Lunch", null, integer(1), "equal", Collections.nCopies(150, "x"), null));
        List<String> reported = rejected.fold(
            correction -> { throw new AssertionError("Unexpectedly accepted: " + correction); },
            errors -> errors.errors().stream().map(error -> error.field() + ":" + error.code()).toList());
        assertEquals(100, reported.size());
        assertEquals("expectedRevision:required", reported.getFirst());
        assertEquals("participantIds[98]:invalid", reported.getLast());

        FinancialRevision expected = new FinancialRevision(3);
        Correction accepted = factory.correctionFrom(Result.ok(expected), equal(1, A))
            .fold(correction -> correction, errors -> { throw new AssertionError(errors); });
        assertEquals(new Correction(expected, terms(factory.createFrom(equal(1, A)))), accepted);
        assertEquals(List.of("name:required"), errors(factory.correctionFrom(Result.ok(expected),
            new ExpenseInput(null, null, integer(1), "equal", List.of(A), null)).map(Correction::terms)));
    }

    /** The limit applies to errors, not to participants: a large valid list, or an error behind it, is unaffected. */
    @Test
    void theErrorLimitDoesNotLimitParticipants() {
        List<String> participants = new ArrayList<>();
        for (int index = 0; index < 20_000; index++) {
            participants.add(new UUID(0, index).toString());
        }
        assertEquals(20_000, terms(factory.createFrom(new ExpenseInput("Lunch", null, integer(1), "equal",
            participants, null))).split().shares().size());
        participants.add("x");
        assertErrors(new ExpenseInput("Lunch", null, integer(1), "equal", participants, null),
            "participantIds[20000]:invalid");
    }

    @Test
    void textViolationsUseTheirFieldAndCode() {
        assertErrors(new ExpenseInput("n".repeat(129), "d".repeat(1025), integer(1), "equal", List.of(A), null),
            "name:too_long", "description:too_long");
        assertErrors(new ExpenseInput("Na\tme", "A‮B", integer(1), "equal", List.of(A), null),
            "name:control_character", "description:unsupported_character");
        assertErrors(new ExpenseInput("...", " ", integer(1), "equal", List.of(A), null), "name:unsupported_character");
    }

    @Test
    void messagesNeverRepeatRequestContent() {
        String secret = "confidential";
        Result<ExpenseTerms, ValidationErrors> rejected = factory.createFrom(new ExpenseInput(secret + "\t", secret + "\t",
            new BigInteger("98765432109876"), secret, List.of(secret), List.of(share(secret, 98765432109876L))));
        assertFalse(rejected.toString().contains(secret), rejected::toString);
        assertFalse(rejected.toString().contains("98765432109876"), rejected::toString);
    }

    private void assertErrors(ExpenseInput input, String... expected) {
        assertEquals(List.of(expected), errors(factory.createFrom(input)));
    }

    private static List<String> errors(Result<ExpenseTerms, ValidationErrors> result) {
        return result.fold(
            terms -> { throw new AssertionError("Unexpectedly accepted: " + terms); },
            errors -> errors.errors().stream().map(error -> error.field() + ":" + error.code()).toList());
    }

    private static ExpenseTerms terms(Result<ExpenseTerms, ValidationErrors> result) {
        return result.fold(terms -> terms, errors -> { throw new AssertionError(errors); });
    }

    private static ExpenseInput equal(long total, String... participants) {
        return new ExpenseInput("Lunch", null, integer(total), "equal", List.of(participants), null);
    }

    private static ExpenseInput fixed(long total, ExpenseInput.Share... shares) {
        return new ExpenseInput("Lunch", null, integer(total), "fixed", null, List.of(shares));
    }

    private static ExpenseInput.Share share(String participant, long amount) {
        return new ExpenseInput.Share(participant, integer(amount));
    }

    private static Allocation allocation(String participant, int amount) {
        return new Allocation(UUID.fromString(participant), new ExpenseAmount(amount));
    }

    private static BigInteger integer(long value) {
        return BigInteger.valueOf(value);
    }
}

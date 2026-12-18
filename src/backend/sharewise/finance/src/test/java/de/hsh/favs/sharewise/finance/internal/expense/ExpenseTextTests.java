package de.hsh.favs.sharewise.finance.internal.expense;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import de.hsh.favs.sharewise.shared.result.Result;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;

/** EXM-I01, EXM-I02 / EXM-T03: normalization and validation of expense texts. */
class ExpenseTextTests {

    /** One code point, two UTF-16 units. */
    private static final String SUPPLEMENTARY_LETTER = "𐐀";

    @Test
    void nameIsTrimmed() {
        assertEquals(Result.ok(new ExpenseName("Dinner + drinks 50 €")), ExpenseName.parse("  Dinner + drinks 50 € "));
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(strings = {"", "   ", "\t\n", "　"})
    void missingOrBlankNameIsRequired(String raw) {
        assertEquals(Result.err(ExpenseTextViolation.REQUIRED), ExpenseName.parse(raw));
    }

    @Test
    void nameLengthCountsCodePointsAfterTrimming() {
        String maximum = SUPPLEMENTARY_LETTER.repeat(128);
        assertEquals(256, maximum.length());
        assertEquals(Result.ok(new ExpenseName(maximum)), ExpenseName.parse(" " + maximum + " "));
        assertEquals(Result.err(ExpenseTextViolation.TOO_LONG), ExpenseName.parse(maximum + SUPPLEMENTARY_LETTER));
        assertEquals(Result.ok(new ExpenseName("x".repeat(128))), ExpenseName.parse("x".repeat(128)));
        assertEquals(Result.err(ExpenseTextViolation.TOO_LONG), ExpenseName.parse("x".repeat(129)));
    }

    @ParameterizedTest
    @ValueSource(strings = {"Line\nbreak", "Line\r\nbreak", "Tab\there", "\tName", "Name\n", "Name ", "Nul\u0000",
        "Delete\u007f", "C1\u0085"})
    void nameRejectsControlCharactersEvenWhereTrimmingWouldHideThem(String raw) {
        assertEquals(Result.err(ExpenseTextViolation.CONTROL_CHARACTER), ExpenseName.parse(raw));
    }

    @ParameterizedTest
    @ValueSource(strings = {"Trip​", "A‮B", "﻿Name", "😀", "ㅤ", "...", " ", "͏", "́A",
        " ́A", "Lone\ud800"})
    void nameRejectsInvisibleBidirectionalAndUnsupportedText(String raw) {
        assertEquals(Result.err(ExpenseTextViolation.UNSUPPORTED_CHARACTER), ExpenseName.parse(raw));
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(strings = {"", "  ", "\n ", "\r\n"})
    void missingOrBlankDescriptionIsAbsent(String raw) {
        assertEquals(Result.ok(Optional.empty()), ExpenseDescription.parse(raw));
    }

    @Test
    void descriptionIsTrimmedAllowsLineBreaksAndNeedsNoLetter() {
        assertEquals(Result.ok(Optional.of(new ExpenseDescription("First line\nSecond\r\nThird"))),
            ExpenseDescription.parse("  First line\nSecond\r\nThird \n"));
        assertEquals(Result.ok(Optional.of(new ExpenseDescription("..."))), ExpenseDescription.parse("..."));
    }

    @Test
    void descriptionLengthCountsCodePointsAfterTrimming() {
        String maximum = SUPPLEMENTARY_LETTER.repeat(1024);
        assertEquals(Result.ok(Optional.of(new ExpenseDescription(maximum))), ExpenseDescription.parse("\n" + maximum + " "));
        assertEquals(Result.err(ExpenseTextViolation.TOO_LONG), ExpenseDescription.parse(maximum + SUPPLEMENTARY_LETTER));
    }

    @ParameterizedTest
    @ValueSource(strings = {"Tab\there", "\t", "Note\t", "\tNote", "Lone\rreturn", "Nul\u0000", "Escape\u001b"})
    void descriptionRejectsOtherControlCharacters(String raw) {
        assertEquals(Result.err(ExpenseTextViolation.CONTROL_CHARACTER), ExpenseDescription.parse(raw));
    }

    @ParameterizedTest
    @ValueSource(strings = {"Note​", "A‮B", "😀", "⁦", "Line\ń"})
    void descriptionRejectsInvisibleBidirectionalAndUnsupportedText(String raw) {
        assertEquals(Result.err(ExpenseTextViolation.UNSUPPORTED_CHARACTER), ExpenseDescription.parse(raw));
    }

    @Test
    void constructorsRejectUnnormalizedOrInvalidValues() {
        assertThrows(IllegalArgumentException.class, () -> new ExpenseName(" padded "));
        assertThrows(IllegalArgumentException.class, () -> new ExpenseName(""));
        assertThrows(IllegalArgumentException.class, () -> new ExpenseName("x".repeat(129)));
        assertThrows(NullPointerException.class, () -> new ExpenseName(null));
        assertThrows(IllegalArgumentException.class, () -> new ExpenseDescription("padded "));
        assertThrows(IllegalArgumentException.class, () -> new ExpenseDescription(""));
        assertThrows(IllegalArgumentException.class, () -> new ExpenseDescription("Tab\there"));
        assertThrows(NullPointerException.class, () -> new ExpenseDescription(null));
    }
}

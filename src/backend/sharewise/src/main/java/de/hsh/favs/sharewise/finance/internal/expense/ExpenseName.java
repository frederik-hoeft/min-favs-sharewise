package de.hsh.favs.sharewise.finance.internal.expense;

import de.hsh.favs.sharewise.shared.result.Result;
import de.hsh.favs.sharewise.shared.validation.UnicodeTextValidator;
import java.util.Objects;
import java.util.Optional;

/**
 * A trimmed, single-line expense name of at most {@value #MAX_CODE_POINTS} Unicode code points with
 * supported Unicode text and at least one letter or number.
 *
 * @param value the normalized name
 */
record ExpenseName(String value) {

    /** Maximum length, matching the {@code varchar(128)} column, which counts characters. */
    static final int MAX_CODE_POINTS = 128;

    ExpenseName {
        Objects.requireNonNull(value, "value");
        if (!value.equals(value.strip())) {
            throw new IllegalArgumentException("Expense name must be trimmed");
        }
        Optional<ExpenseTextViolation> violation = violationOf(value, value);
        if (violation.isPresent()) {
            throw new IllegalArgumentException("Invalid expense name: " + violation.get());
        }
    }

    /** Validates the untrimmed input, so that trimming cannot hide unsupported characters. */
    static Result<ExpenseName, ExpenseTextViolation> parse(String raw) {
        String present = raw == null ? "" : raw;
        String normalized = present.strip();
        Optional<ExpenseTextViolation> violation = violationOf(present, normalized);
        if (violation.isPresent()) {
            return Result.err(violation.get());
        }
        return Result.ok(new ExpenseName(normalized));
    }

    private static Optional<ExpenseTextViolation> violationOf(String raw, String normalized) {
        if (normalized.isEmpty()) {
            return Optional.of(ExpenseTextViolation.REQUIRED);
        }
        if (normalized.codePointCount(0, normalized.length()) > MAX_CODE_POINTS) {
            return Optional.of(ExpenseTextViolation.TOO_LONG);
        }
        Optional<ExpenseTextViolation> textViolation = UnicodeTextValidator.INSTANCE.validate(raw, false)
            .map(ExpenseTextViolation::from);
        if (textViolation.isPresent()) {
            return textViolation;
        }
        return UnicodeTextValidator.INSTANCE.hasLetterOrNumber(normalized)
            ? Optional.empty()
            : Optional.of(ExpenseTextViolation.UNSUPPORTED_CHARACTER);
    }
}

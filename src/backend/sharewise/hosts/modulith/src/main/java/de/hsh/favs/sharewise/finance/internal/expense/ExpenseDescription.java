package de.hsh.favs.sharewise.finance.internal.expense;

import de.hsh.favs.sharewise.shared.result.Result;
import de.hsh.favs.sharewise.shared.validation.UnicodeTextValidator;
import java.util.Objects;
import java.util.Optional;

/**
 * A trimmed, non-empty expense description of at most {@value #MAX_CODE_POINTS} Unicode code points.
 * Line breaks ({@code \n} and {@code \r\n}) are allowed; unsupported Unicode characters are not.
 *
 * @param value the normalized description
 */
record ExpenseDescription(String value) {

    /** Maximum length, matching the {@code varchar(1024)} column, which counts characters. */
    static final int MAX_CODE_POINTS = 1024;

    ExpenseDescription {
        Objects.requireNonNull(value, "value");
        if (value.isEmpty() || !value.equals(value.strip())) {
            throw new IllegalArgumentException("Expense description must be trimmed and non-empty");
        }
        Optional<ExpenseTextViolation> violation = violationOf(value, value);
        if (violation.isPresent()) {
            throw new IllegalArgumentException("Invalid expense description: " + violation.get());
        }
    }

    /** Validates the untrimmed input; a missing or blank description is absent. */
    static Result<Optional<ExpenseDescription>, ExpenseTextViolation> parse(String raw) {
        String present = raw == null ? "" : raw;
        String normalized = present.strip();
        Optional<ExpenseTextViolation> violation = violationOf(present, normalized);
        if (violation.isPresent()) {
            return Result.err(violation.get());
        }
        return Result.ok(normalized.isEmpty() ? Optional.empty() : Optional.of(new ExpenseDescription(normalized)));
    }

    private static Optional<ExpenseTextViolation> violationOf(String raw, String normalized) {
        if (normalized.codePointCount(0, normalized.length()) > MAX_CODE_POINTS) {
            return Optional.of(ExpenseTextViolation.TOO_LONG);
        }
        return UnicodeTextValidator.INSTANCE.validate(raw, true).map(ExpenseTextViolation::from);
    }
}

package de.hsh.favs.sharewise.finance.internal.expense;

import de.hsh.favs.sharewise.shared.validation.UnicodeTextValidator;

/** The rule that a rejected expense name or description violates. */
enum ExpenseTextViolation {
    /** The value is missing or blank after trimming. */
    REQUIRED,
    /** The trimmed value exceeds the maximum number of Unicode code points. */
    TOO_LONG,
    /** The value contains a control character that the field does not allow. */
    CONTROL_CHARACTER,
    /** The value falls outside the shared free-text policy or lacks meaningful name content. */
    UNSUPPORTED_CHARACTER;

    static ExpenseTextViolation from(UnicodeTextValidator.Violation violation) {
        return switch (violation) {
            case CONTROL_CHARACTER -> CONTROL_CHARACTER;
            case UNSUPPORTED_CHARACTER -> UNSUPPORTED_CHARACTER;
        };
    }
}

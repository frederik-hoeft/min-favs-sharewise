package de.hsh.favs.sharewise.finance.internal.expense;

import de.hsh.favs.sharewise.shared.validation.ValidationError;
import de.hsh.favs.sharewise.shared.validation.ValidationErrors;
import java.util.ArrayList;
import java.util.List;

/**
 * Collects the errors of one request. All are counted, but only the first {@value #MAX_REPORTED} are
 * kept, so that a request with many invalid list elements cannot produce a far larger response.
 */
final class FieldErrors {

    static final int MAX_REPORTED = 100;

    private final List<ValidationError> reported = new ArrayList<>();
    private int count;

    void add(ValidationError error) {
        count++;
        if (reported.size() < MAX_REPORTED) {
            reported.add(error);
        }
    }

    /** The number of detected errors, including those that are not reported. */
    int count() {
        return count;
    }

    ValidationErrors toValidationErrors() {
        return new ValidationErrors(reported);
    }
}

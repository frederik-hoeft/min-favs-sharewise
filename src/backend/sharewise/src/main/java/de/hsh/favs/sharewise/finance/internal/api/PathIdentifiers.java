package de.hsh.favs.sharewise.finance.internal.api;

import de.hsh.favs.sharewise.finance.internal.validation.CanonicalUuid;
import de.hsh.favs.sharewise.shared.validation.ValidationError;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * The identifiers in a Finance route's path. Every route rejects a noncanonical spelling before its
 * operation runs, because the membership check needs the group ID; the rejection depends on the
 * request alone and reveals nothing about the group.
 */
final class PathIdentifiers {

    static final String GROUP_ID = "groupId";
    static final String EXPENSE_KEY = "expenseKey";
    static final String SETTLEMENT_KEY = "settlementKey";

    private PathIdentifiers() {
    }

    /** The identifier, or empty after adding the field's error, so that every invalid one is reported. */
    static Optional<UUID> parse(String field, String raw, List<ValidationError> errors) {
        Optional<UUID> id = CanonicalUuid.parse(raw);
        if (id.isEmpty()) {
            errors.add(new ValidationError(field, "invalid", "Expected a canonical UUID."));
        }
        return id;
    }
}

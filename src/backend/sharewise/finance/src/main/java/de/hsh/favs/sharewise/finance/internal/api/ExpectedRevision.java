package de.hsh.favs.sharewise.finance.internal.api;

import de.hsh.favs.sharewise.finance.internal.group.FinancialRevision;
import de.hsh.favs.sharewise.shared.result.Result;
import de.hsh.favs.sharewise.shared.validation.ValidationError;
import java.util.List;

/** Shared decoding for the positive expected entity revision; errors travel to the admitted operation. */
final class ExpectedRevision {
    static final String FIELD = "expectedRevision";

    private ExpectedRevision() {}

    static Result<FinancialRevision, ValidationError> decode(List<String> values, String subject) {
        return switch (values.size()) {
            case 0 -> decode((String) null, subject);
            case 1 -> decode(values.getFirst(), subject);
            default -> Result.err(invalidRevision());
        };
    }

    static Result<FinancialRevision, ValidationError> decode(String token, String subject) {
        if (token == null) {
            return Result.err(new ValidationError(FIELD, "required",
                "The version of the " + subject + " you last read is required."));
        }
        try {
            return Result.ok(FinancialRevisionCodec.decode(token).requirePositive());
        } catch (IllegalArgumentException noncanonicalOrZero) {
            return Result.err(invalidRevision());
        }
    }

    /** The expected group head of a lifecycle transition; unlike an entity version, zero is valid. */
    static Result<FinancialRevision, ValidationError> decodeHead(String token) {
        if (token == null) {
            return Result.err(new ValidationError(FIELD, "required",
                "The group revision you last reviewed is required."));
        }
        try {
            return Result.ok(FinancialRevisionCodec.decode(token));
        } catch (IllegalArgumentException noncanonical) {
            return Result.err(new ValidationError(FIELD, "invalid", "Expected a single revision token."));
        }
    }

    private static ValidationError invalidRevision() {
        return new ValidationError(FIELD, "invalid", "Expected a single positive revision token.");
    }
}

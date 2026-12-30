package de.hsh.favs.sharewise.finance.internal.events;

import de.hsh.favs.sharewise.shared.infra.identifiers.CanonicalUuid;
import de.hsh.favs.sharewise.shared.infra.web.RequestValidationException;
import de.hsh.favs.sharewise.shared.validation.ValidationError;
import de.hsh.favs.sharewise.shared.validation.ValidationErrors;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * Wire form of one V1 Group fact. The application's strict JSON mapper already rejects unknown and
 * duplicate fields, noncanonical UUIDs and coerced or out-of-range numbers; {@link #requireValid}
 * adds what decoding leaves open: absent fields, the revision's lower bound, the UTC designator and
 * the group correlation.
 */
sealed interface GroupFactRequest {

    UUID eventId();

    UUID groupId();

    /** Diagnostic only: it is validated but never influences ordering or outcome. */
    String occurredAt();

    record GroupCreated(UUID eventId, UUID groupId, String occurredAt) implements GroupFactRequest {
    }

    /** Used by both membership routes; the route determines the resulting state. */
    record MembershipChanged(UUID eventId, UUID groupId, UUID userId, Long membershipRevision, String occurredAt)
            implements GroupFactRequest {
    }

    /**
     * @param pathGroupId the path variable as text, percent-decoded by MVC but not yet validated
     * @throws RequestValidationException naming every invalid field
     */
    default void requireValid(String pathGroupId) {
        List<ValidationError> errors = new ArrayList<>();
        requirePresent("eventId", eventId(), errors);
        requirePresent("groupId", groupId(), errors);
        if (CanonicalUuid.parse(pathGroupId).isEmpty()) {
            errors.add(new ValidationError("groupId", "invalid", "Expected a canonical UUID in the path."));
        } else if (groupId() != null && !groupId().toString().equals(pathGroupId)) {
            errors.add(new ValidationError("groupId", "mismatch", "The path and the body name different groups."));
        }
        if (this instanceof MembershipChanged change) {
            requirePresent("userId", change.userId(), errors);
            requirePresent("membershipRevision", change.membershipRevision(), errors);
            if (change.membershipRevision() != null && change.membershipRevision() < 1) {
                errors.add(new ValidationError("membershipRevision", "invalid", "Expected a positive revision."));
            }
        }
        requirePresent("occurredAt", occurredAt(), errors);
        if (occurredAt() != null && !isUtcInstant(occurredAt())) {
            errors.add(new ValidationError("occurredAt", "invalid", "Expected an ISO-8601 UTC instant ending in Z."));
        }
        if (!errors.isEmpty()) {
            throw RequestValidationException.from(new ValidationErrors(errors));
        }
    }

    private static void requirePresent(String field, Object value, List<ValidationError> errors) {
        if (value == null) {
            errors.add(new ValidationError(field, "required", "This field is required."));
        }
    }

    /** {@link Instant#parse} also accepts numeric offsets, which the wire contract excludes. */
    private static boolean isUtcInstant(String text) {
        if (!text.endsWith("Z")) {
            return false;
        }
        try {
            Instant.parse(text);
            return true;
        } catch (DateTimeParseException invalid) {
            return false;
        }
    }
}

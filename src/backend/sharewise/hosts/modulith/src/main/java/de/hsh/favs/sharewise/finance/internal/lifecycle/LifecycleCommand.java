package de.hsh.favs.sharewise.finance.internal.lifecycle;

import de.hsh.favs.sharewise.finance.internal.group.FinancialRevision;
import de.hsh.favs.sharewise.shared.result.Result;
import de.hsh.favs.sharewise.shared.validation.ValidationError;
import java.util.Objects;
import java.util.UUID;

/**
 * A requested lifecycle transition as decoded from the request: the group from the path, the raw
 * target state and the decoded expected group head. Field errors are reported only after
 * administrator admission.
 */
public record LifecycleCommand(UUID groupId, String newState,
        Result<FinancialRevision, ValidationError> expectedRevision) {

    public LifecycleCommand {
        Objects.requireNonNull(groupId, "groupId");
        Objects.requireNonNull(expectedRevision, "expectedRevision");
    }
}

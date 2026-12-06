package de.hsh.favs.sharewise.finance.internal.mutation;

import de.hsh.favs.sharewise.finance.internal.group.FinancialRevision;
import java.util.Objects;
import java.util.UUID;

/** The monetary version that a successful operation committed. */
public record CommittedMutation(UUID groupId, UUID key, FinancialRevision revision) {

    public CommittedMutation {
        Objects.requireNonNull(groupId, "groupId");
        Objects.requireNonNull(key, "key");
        revision.requirePositive();
    }
}

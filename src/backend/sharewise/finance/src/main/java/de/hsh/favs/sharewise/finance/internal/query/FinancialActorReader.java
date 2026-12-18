package de.hsh.favs.sharewise.finance.internal.query;

import java.util.List;
import java.util.UUID;

/**
 * Current retained actor projection.
 * Each invocation follows the single-statement, caller-owned read contract of {@link SnapshotRead}.
 */
public interface FinancialActorReader {

    /**
     * Every retained actor of the group, active or removed, with its current state, in canonical
     * lowercase UUID order, at the group's current revision. Actor state is never versioned by a
     * financial revision, so this read takes no bound.
     */
    SnapshotRead<List<ActorReference>> currentActors(UUID groupId);
}

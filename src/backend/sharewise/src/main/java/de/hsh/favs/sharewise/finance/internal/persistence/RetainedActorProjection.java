package de.hsh.favs.sharewise.finance.internal.persistence;

import static de.hsh.favs.sharewise.finance.internal.persistence.generated.tables.Actors.ACTORS;
import static de.hsh.favs.sharewise.finance.internal.persistence.generated.tables.Groups.GROUPS;

import de.hsh.favs.sharewise.finance.internal.query.ActorReference;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.jooq.Field;
import org.jooq.Record2;
import org.jooq.Result;
import org.jooq.impl.DSL;

/** Shared retained-actor multiset and mapping, correlated with the snapshot root. */
final class RetainedActorProjection {

    private RetainedActorProjection() {}

    /** Every retained actor of the group with its stored removal flag, unordered; empty unless readable. */
    static Field<Result<Record2<UUID, Boolean>>> retainedActors(SnapshotQuery snapshot) {
        return DSL.multiset(DSL.select(ACTORS.USER_ID, ACTORS.DELETED)
                .from(ACTORS)
                .where(ACTORS.GROUP_ID.eq(GROUPS.ID).and(snapshot.readable())));
    }

    static List<ActorReference> actorReferences(Result<Record2<UUID, Boolean>> rows) {
        return new ArrayList<>(rows.map(row ->
                new ActorReference(row.value1(), PersistedStates.membershipState(row.value2()))));
    }
}

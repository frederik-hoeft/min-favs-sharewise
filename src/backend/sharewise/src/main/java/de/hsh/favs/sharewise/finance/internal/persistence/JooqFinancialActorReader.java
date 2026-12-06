package de.hsh.favs.sharewise.finance.internal.persistence;

import static de.hsh.favs.sharewise.finance.internal.persistence.RetainedActorProjection.actorReferences;
import static de.hsh.favs.sharewise.finance.internal.persistence.RetainedActorProjection.retainedActors;

import de.hsh.favs.sharewise.finance.internal.query.ActorReference;
import de.hsh.favs.sharewise.finance.internal.query.FinancialActorReader;
import de.hsh.favs.sharewise.finance.internal.query.RevisionBound;
import de.hsh.favs.sharewise.finance.internal.query.SnapshotRead;
import de.hsh.favs.sharewise.shared.infra.identifiers.UuidComparators;
import de.hsh.favs.sharewise.shared.infra.persistence.jooq.JooqAccess;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import org.jooq.Field;
import org.jooq.Record2;
import org.jooq.Result;
import org.springframework.context.annotation.Scope;
import org.springframework.stereotype.Repository;

/** Current actor projection on the shared snapshot query. */
@Repository
@Scope("operation")
class JooqFinancialActorReader implements FinancialActorReader {

    private static final Comparator<ActorReference> BY_USER =
            Comparator.comparing(ActorReference::userId, UuidComparators.CANONICAL);
    private final JooqAccess database;

    JooqFinancialActorReader(JooqAccess database) {
        this.database = Objects.requireNonNull(database, "database");
    }

    @Override
    public SnapshotRead<List<ActorReference>> currentActors(UUID groupId) {
        Objects.requireNonNull(groupId, "groupId");
        SnapshotQuery snapshot = SnapshotQuery.at(RevisionBound.current());
        Field<Result<Record2<UUID, Boolean>>> actors = retainedActors(snapshot);
        return snapshot.fetch(database.dsl(), groupId, List.of(actors), (resolved, row) -> {
            List<ActorReference> sorted = actorReferences(row.get(actors));
            sorted.sort(BY_USER);
            return List.copyOf(sorted);
        });
    }
}

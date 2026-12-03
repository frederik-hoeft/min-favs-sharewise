package de.hsh.favs.sharewise.finance.internal.persistence;

import static de.hsh.favs.sharewise.finance.internal.persistence.generated.tables.Actors.ACTORS;
import static de.hsh.favs.sharewise.finance.internal.persistence.generated.tables.Groups.GROUPS;

import de.hsh.favs.sharewise.finance.internal.query.ActorReference;
import de.hsh.favs.sharewise.finance.internal.query.FinancialReadStore;
import de.hsh.favs.sharewise.finance.internal.query.RevisionBound;
import de.hsh.favs.sharewise.finance.internal.query.SnapshotRead;
import de.hsh.favs.sharewise.shared.infra.identifiers.UuidComparators;
import de.hsh.favs.sharewise.shared.infra.persistence.jooq.JooqAccess;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import org.jooq.Field;
import org.jooq.impl.DSL;
import org.springframework.context.annotation.Scope;
import org.springframework.stereotype.Repository;

/**
 * jOOQ adapter of {@link FinancialReadStore}. Each method builds one statement on {@link SnapshotQuery}
 * and nests its projection as a multiset correlated with the root row. Orders that the contract fixes
 * are applied after the fetch, so they do not depend on how jOOQ aggregates a nested collection.
 */
@Repository
@Scope("operation")
class JooqFinancialReadStore implements FinancialReadStore {

    private static final Comparator<ActorReference> BY_USER =
            Comparator.comparing(ActorReference::userId, UuidComparators.CANONICAL);

    private final JooqAccess database;

    JooqFinancialReadStore(JooqAccess database) {
        this.database = database;
    }

    @Override
    public SnapshotRead<List<ActorReference>> currentActors(UUID groupId) {
        Objects.requireNonNull(groupId, "groupId");
        SnapshotQuery snapshot = SnapshotQuery.at(RevisionBound.current());
        Field<List<ActorReference>> actors = DSL.multiset(DSL.select(ACTORS.USER_ID, ACTORS.DELETED)
                        .from(ACTORS)
                        .where(ACTORS.GROUP_ID.eq(GROUPS.ID).and(snapshot.readable())))
                .convertFrom(rows -> canonical(rows.map(row ->
                        new ActorReference(row.value1(), PersistedStates.membershipState(row.value2())))));
        return snapshot.fetch(database.dsl(), groupId, actors);
    }

    private static List<ActorReference> canonical(List<ActorReference> actors) {
        List<ActorReference> sorted = new ArrayList<>(actors);
        sorted.sort(BY_USER);
        return List.copyOf(sorted);
    }
}

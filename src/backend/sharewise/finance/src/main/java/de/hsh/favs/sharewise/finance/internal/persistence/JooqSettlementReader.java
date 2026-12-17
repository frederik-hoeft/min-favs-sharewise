package de.hsh.favs.sharewise.finance.internal.persistence;

import static de.hsh.favs.sharewise.finance.internal.persistence.RetainedActorProjection.actorReferences;
import static de.hsh.favs.sharewise.finance.internal.persistence.RetainedActorProjection.retainedActors;
import static de.hsh.favs.sharewise.finance.internal.persistence.generated.tables.Settlements.SETTLEMENTS;

import de.hsh.favs.sharewise.finance.internal.accounting.ExpenseAmount;
import de.hsh.favs.sharewise.finance.internal.persistence.generated.tables.Settlements;
import de.hsh.favs.sharewise.finance.internal.query.ActorSets;
import de.hsh.favs.sharewise.finance.internal.query.RevisionBound;
import de.hsh.favs.sharewise.finance.internal.query.SettlementDetail;
import de.hsh.favs.sharewise.finance.internal.query.SettlementList;
import de.hsh.favs.sharewise.finance.internal.query.SettlementPayload;
import de.hsh.favs.sharewise.finance.internal.query.SettlementReader;
import de.hsh.favs.sharewise.finance.internal.query.SettlementSummary;
import de.hsh.favs.sharewise.finance.internal.query.SnapshotRead;
import de.hsh.favs.sharewise.shared.infra.persistence.jooq.JooqAccess;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;
import org.jooq.Condition;
import org.jooq.Field;
import org.jooq.Record2;
import org.jooq.Record;
import org.jooq.Result;
import org.jooq.SelectField;
import org.jooq.impl.DSL;
import org.springframework.context.annotation.Scope;
import org.springframework.stereotype.Repository;

/** Effective Settlement projections with shared snapshot, provenance and actor selection. */
@Repository
@Scope("operation")
class JooqSettlementReader implements SettlementReader {

    private final JooqAccess database;

    JooqSettlementReader(JooqAccess database) {
        this.database = Objects.requireNonNull(database, "database");
    }

    @Override
    public SnapshotRead<SettlementList> settlements(UUID groupId, RevisionBound bound, UUID callerId) {
        return readSettlements(groupId, bound, callerId, Optional.empty(), Function.identity());
    }

    @Override
    public SnapshotRead<Optional<SettlementDetail>> settlement(UUID groupId, UUID key, RevisionBound bound, UUID callerId) {
        return readSettlements(groupId, bound, callerId, Optional.of(key), list -> {
            if (list.items().size() > 1) {
                throw new IllegalStateException("Settlement " + key + " has multiple effective versions");
            }
            return list.items().stream().findFirst().map(item -> new SettlementDetail(item, list.actors()));
        });
    }

    /** List and detail need the same projection, with the key restriction applied in the database. */
    private <T> SnapshotRead<T> readSettlements(UUID groupId, RevisionBound bound, UUID callerId, Optional<UUID> key,
            Function<SettlementList, T> mapping) {
        Objects.requireNonNull(groupId, "groupId");
        Objects.requireNonNull(callerId, "callerId");
        SnapshotQuery snapshot = SnapshotQuery.at(bound);
        Settlements version = SETTLEMENTS.as("effective_settlement");
        ChangeProvenance provenance = ChangeProvenance.as("effective_change");
        List<SelectField<?>> fields = new ArrayList<>(List.of(version.KEY, version.SENDER_ID, version.RECIPIENT_ID,
                version.AMOUNT_MINOR));
        fields.addAll(provenance.fields());
        Condition condition = EffectiveVersions.settlements(version, snapshot).and(snapshot.readable());
        if (key.isPresent()) {
            condition = condition.and(version.KEY.eq(key.get()));
        }
        Field<Result<Record>> items = DSL.multiset(DSL.select(fields).from(provenance.joinedTo(version)).where(condition));
        Field<Result<Record2<UUID, Boolean>>> actors = retainedActors(snapshot);
        return snapshot.fetch(database.dsl(), groupId, List.of(items, actors), (resolved, row) -> {
            List<SettlementSummary> newestFirst = new ArrayList<>(row.get(items).map(item -> {
                UUID logicalKey = item.get(version.KEY);
                return new SettlementSummary(new SettlementPayload(logicalKey, item.get(version.SENDER_ID),
                        item.get(version.RECIPIENT_ID), ExpenseAmount.fromStored(item.get(version.AMOUNT_MINOR))),
                        provenance.metadata(item, "settlement " + logicalKey));
            }));
            newestFirst.sort(Comparator.comparing((SettlementSummary item) -> item.change().revision()).reversed());
            List<UUID> referenced = newestFirst.stream().flatMap(item -> item.referencedActors().stream()).toList();
            return mapping.apply(new SettlementList(newestFirst,
                ActorSets.select(actorReferences(row.get(actors)), referenced, callerId)));
        });
    }
}

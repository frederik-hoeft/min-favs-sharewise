package de.hsh.favs.sharewise.finance.internal.persistence;

import static de.hsh.favs.sharewise.finance.internal.persistence.generated.tables.ChangeRecords.CHANGE_RECORDS;
import static de.hsh.favs.sharewise.finance.internal.persistence.generated.tables.Groups.GROUPS;

import de.hsh.favs.sharewise.finance.internal.group.FinancialGroup;
import de.hsh.favs.sharewise.finance.internal.group.FinancialGroupLookup;
import de.hsh.favs.sharewise.finance.internal.group.FinancialGroupState;
import de.hsh.favs.sharewise.finance.internal.group.FinancialRevision;
import de.hsh.favs.sharewise.finance.internal.persistence.generated.enums.ChangeSubject;
import de.hsh.favs.sharewise.finance.internal.persistence.generated.enums.GroupState;
import de.hsh.favs.sharewise.finance.internal.query.FinancialSnapshot;
import de.hsh.favs.sharewise.finance.internal.query.FinancialView;
import de.hsh.favs.sharewise.finance.internal.query.RevisionBound;
import de.hsh.favs.sharewise.finance.internal.query.SnapshotRead;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.function.BiFunction;
import org.jooq.Condition;
import org.jooq.DSLContext;
import org.jooq.Field;
import org.jooq.Record;
import org.jooq.SelectField;
import org.jooq.impl.DSL;

/**
 * The snapshot part shared by every Finance read statement: it selects the group's root row,
 * resolves the requested revision and derives the business lifecycle at that revision, and the
 * caller adds its projection to the same statement, correlated with the root row. Every revision-aware
 * read, including balances and Settlement reads, builds on this part, so that all of them resolve a
 * bound and a lifecycle by the same rule.
 *
 * <p>The resolved revision is the explicit bound, or the root's current revision when there is none.
 * The lifecycle is the new state of the latest group journal entry at or before it, or {@code open}
 * if there is none; the same rule applies at the head, where it equals the root's materialized state.
 * A projection restricted by {@link #readable()} computes nothing for a provisioning root or a bound
 * above the head, which the read then reports without a resolution.
 */
final class SnapshotQuery {

    private final RevisionBound bound;
    private final Field<Long> revision;
    private final Field<GroupState> lifecycle;
    private final Condition readable;

    private SnapshotQuery(RevisionBound bound) {
        this.bound = Objects.requireNonNull(bound, "bound");
        this.revision = bound.maximum().<Field<Long>>map(maximum -> DSL.val(maximum.value()))
                .orElse(GROUPS.CURRENT_REVISION);
        Field<GroupState> latestTransition = DSL.field(DSL.select(CHANGE_RECORDS.NEW_STATE)
                .from(CHANGE_RECORDS)
                .where(CHANGE_RECORDS.GROUP_ID.eq(GROUPS.ID)
                        .and(CHANGE_RECORDS.SUBJECT.eq(ChangeSubject.group))
                        .and(CHANGE_RECORDS.REVISION.le(revision)))
                .orderBy(CHANGE_RECORDS.REVISION.desc())
                .limit(1));
        this.lifecycle = DSL.coalesce(latestTransition, DSL.inline(GroupState.open));
        this.readable = GROUPS.STATE.ne(GroupState.provisioning).and(revision.le(GROUPS.CURRENT_REVISION));
    }

    static SnapshotQuery at(RevisionBound bound) {
        return new SnapshotQuery(bound);
    }

    /** The resolved revision, for restricting a projection to the snapshot; correlated with the root row. */
    Field<Long> revision() {
        return revision;
    }

    /** Holds when the root is ready and the bound lies within its head; correlated with the root row. */
    Condition readable() {
        return readable;
    }

    /**
     * Executes the one statement: the root row with its resolved snapshot and the projection's fields,
     * each correlated with {@code GROUPS}. The mapping turns the row into the projection at the resolved
     * snapshot only for a ready root and a bound within its head; it runs after the fetch, so a stored value that violates
     * the data contract fails there rather than inside jOOQ's result handling.
     */
    <T> SnapshotRead<T> fetch(DSLContext db, UUID groupId, List<? extends SelectField<?>> projection,
            BiFunction<FinancialSnapshot, Record, T> mapping) {
        Objects.requireNonNull(db, "db");
        Objects.requireNonNull(groupId, "groupId");
        Objects.requireNonNull(mapping, "mapping");
        Field<Long> resolvedRevision = revision.as("snapshot_revision");
        Field<GroupState> resolvedState = lifecycle.as("snapshot_state");
        List<SelectField<?>> fields = new ArrayList<>(List.of(GROUPS.ID, GROUPS.STATE, GROUPS.CURRENT_REVISION,
                resolvedRevision, resolvedState));
        fields.addAll(projection);
        return db.select(fields)
                .from(GROUPS)
                .where(GROUPS.ID.eq(groupId))
                .fetchOptional()
                .map(row -> read(row, resolvedRevision, resolvedState, mapping))
                .orElseGet(() -> new SnapshotRead<>(new FinancialGroupLookup(Optional.empty()), Optional.empty()));
    }

    private <T> SnapshotRead<T> read(Record row, Field<Long> resolvedRevision, Field<GroupState> resolvedState,
            BiFunction<FinancialSnapshot, Record, T> mapping) {
        FinancialGroup root = new FinancialGroup(row.get(GROUPS.ID), PersistedStates.groupState(row.get(GROUPS.STATE)),
                new FinancialRevision(row.get(GROUPS.CURRENT_REVISION)));
        FinancialGroupLookup lookup = new FinancialGroupLookup(Optional.of(root));
        if (root.state() == FinancialGroupState.PROVISIONING || bound.exceeds(root.currentRevision())) {
            return new SnapshotRead<>(lookup, Optional.empty());
        }
        FinancialSnapshot snapshot = new FinancialSnapshot(root.id(), new FinancialRevision(row.get(resolvedRevision)),
                PersistedStates.groupState(row.get(resolvedState)));
        return new SnapshotRead<>(lookup, Optional.of(new FinancialView<>(snapshot, mapping.apply(snapshot, row))));
    }
}

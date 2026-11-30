package de.hsh.favs.sharewise.finance.internal.persistence;

import static de.hsh.favs.sharewise.finance.internal.persistence.generated.tables.Groups.GROUPS;

import de.hsh.favs.sharewise.finance.internal.group.FinancialGroup;
import de.hsh.favs.sharewise.finance.internal.group.FinancialGroupLookup;
import de.hsh.favs.sharewise.finance.internal.group.FinancialGroupState;
import de.hsh.favs.sharewise.finance.internal.group.FinancialGroupStore;
import de.hsh.favs.sharewise.finance.internal.group.FinancialRevision;
import de.hsh.favs.sharewise.finance.internal.persistence.generated.enums.GroupState;
import de.hsh.favs.sharewise.shared.infra.persistence.jooq.JooqAccess;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import org.jooq.DSLContext;
import org.jooq.Record3;
import org.springframework.context.annotation.Scope;
import org.springframework.stereotype.Repository;

/**
 * jOOQ adapter of {@link FinancialGroupStore}. As a {@code @Repository}, its argument and state exceptions
 * reach callers translated by Spring as {@code InvalidDataAccessApiUsageException}; the port
 * documents the caller-visible contract.
 */
@Repository
@Scope("operation")
class JooqFinancialGroupStore implements FinancialGroupStore {

    private final JooqAccess database;

    JooqFinancialGroupStore(JooqAccess database) {
        this.database = database;
    }

    @Override
    public FinancialGroup ensureAndLock(UUID groupId) {
        Objects.requireNonNull(groupId, "groupId");
        DSLContext db = database.dsl();
        db.insertInto(GROUPS).columns(GROUPS.ID).values(groupId)
                .onConflict(GROUPS.ID).doNothing().execute();
        // A separate statement observes the committed winner of a concurrent insert
        // under READ COMMITTED without updating the existing row merely to lock it.
        return lock(db, groupId).orElseThrow(() ->
                new IllegalStateException("Ensured Finance group is missing: " + groupId));
    }

    @Override
    public FinancialGroupLookup lockExisting(UUID groupId) {
        Objects.requireNonNull(groupId, "groupId");
        return new FinancialGroupLookup(lock(database.dsl(), groupId));
    }

    @Override
    public FinancialGroup activate(FinancialGroup locked) {
        Objects.requireNonNull(locked, "locked");
        if (locked.state() != FinancialGroupState.PROVISIONING) {
            throw new IllegalArgumentException("Only a provisioning Finance group can be activated: " + locked.id());
        }
        // The state guard makes a stale snapshot fail instead of reopening a closed or archived root.
        return database.dsl().update(GROUPS).set(GROUPS.STATE, GroupState.open)
                .where(GROUPS.ID.eq(locked.id()).and(GROUPS.STATE.eq(GroupState.provisioning)))
                .returningResult(GROUPS.ID, GROUPS.STATE, GROUPS.CURRENT_REVISION)
                .fetchOptional(JooqFinancialGroupStore::snapshot)
                .orElseThrow(() -> new IllegalStateException(
                        "Finance group is missing or no longer provisioning: " + locked.id()));
    }

    @Override
    public FinancialGroup advanceRevision(FinancialGroup locked) {
        Objects.requireNonNull(locked, "locked");
        DSLContext db = database.dsl();
        if (locked.state() == FinancialGroupState.PROVISIONING) {
            throw new IllegalArgumentException("Cannot advance a provisioning Finance group: " + locked.id());
        }
        FinancialRevision next = locked.currentRevision().next();
        return db.update(GROUPS).set(GROUPS.CURRENT_REVISION, next.value())
                .where(GROUPS.ID.eq(locked.id())
                        .and(GROUPS.STATE.eq(databaseState(locked.state())))
                        .and(GROUPS.CURRENT_REVISION.eq(locked.currentRevision().value())))
                .returningResult(GROUPS.ID, GROUPS.STATE, GROUPS.CURRENT_REVISION)
                .fetchOptional(JooqFinancialGroupStore::snapshot)
                .orElseThrow(() -> new IllegalStateException("Finance group no longer matches locked snapshot: " + locked));
    }

    private static GroupState databaseState(FinancialGroupState state) {
        return switch (state) {
            case PROVISIONING -> GroupState.provisioning;
            case OPEN -> GroupState.open;
            case CLOSED -> GroupState.closed;
            case ARCHIVED -> GroupState.archived;
        };
    }

    private static Optional<FinancialGroup> lock(DSLContext db, UUID groupId) {
        return db.select(GROUPS.ID, GROUPS.STATE, GROUPS.CURRENT_REVISION)
                .from(GROUPS).where(GROUPS.ID.eq(groupId)).forUpdate()
                .fetchOptional(JooqFinancialGroupStore::snapshot);
    }

    private static FinancialGroup snapshot(Record3<UUID, GroupState, Long> row) {
        return new FinancialGroup(row.value1(), state(row.value2()), new FinancialRevision(row.value3()));
    }

    private static FinancialGroupState state(GroupState state) {
        return switch (state) {
            case provisioning -> FinancialGroupState.PROVISIONING;
            case open -> FinancialGroupState.OPEN;
            case closed -> FinancialGroupState.CLOSED;
            case archived -> FinancialGroupState.ARCHIVED;
        };
    }
}

package de.hsh.favs.sharewise.finance.internal.persistence;

import static de.hsh.favs.sharewise.finance.internal.persistence.generated.tables.Expenses.EXPENSES;
import static de.hsh.favs.sharewise.finance.internal.persistence.generated.tables.Groups.GROUPS;
import static de.hsh.favs.sharewise.finance.internal.persistence.generated.tables.Settlements.SETTLEMENTS;

import de.hsh.favs.sharewise.finance.internal.persistence.generated.tables.Expenses;
import de.hsh.favs.sharewise.finance.internal.persistence.generated.tables.Settlements;
import java.util.Objects;
import java.util.UUID;
import org.jooq.Condition;
import org.jooq.Field;
import org.jooq.Table;
import org.jooq.impl.DSL;

/**
 * Effective-version selection (QRY-B03), shared by every read of current or historical entity state,
 * including balances: for each logical key of the snapshot's group, the version with the greatest
 * revision at or before the resolved revision, and only if that version is not a removal.
 *
 * <p>Selection precedes the deletion filter: a key whose selected version is a tombstone has no
 * effective version, and an earlier live version is never substituted for it. The condition is
 * correlated with the root row of {@link SnapshotQuery} and uses the primary key
 * {@code (group_id, key, revision)} for both the candidate versions and the later-version probe.
 */
final class EffectiveVersions {

    private EffectiveVersions() {
    }

    /** Holds for exactly the effective version of each expense key; {@code version} must be an alias of its own. */
    static Condition expenses(Expenses version, SnapshotQuery snapshot) {
        Objects.requireNonNull(version, "version");
        Expenses later = EXPENSES.as(version.getName() + "_later");
        return effective(fields(version), fields(later), snapshot);
    }

    /** Holds for exactly the effective version of each Settlement key; use a distinct alias. */
    static Condition settlements(Settlements version, SnapshotQuery snapshot) {
        Objects.requireNonNull(version, "version");
        Settlements later = SETTLEMENTS.as(version.getName() + "_later");
        return effective(fields(version), fields(later), snapshot);
    }

    private static VersionFields fields(Expenses table) {
        return new VersionFields(table, table.GROUP_ID, table.KEY, table.REVISION, table.DELETED);
    }

    private static VersionFields fields(Settlements table) {
        return new VersionFields(table, table.GROUP_ID, table.KEY, table.REVISION, table.DELETED);
    }

    private static Condition effective(VersionFields version, VersionFields later, SnapshotQuery snapshot) {
        Objects.requireNonNull(snapshot, "snapshot");
        Field<Long> revision = snapshot.revision();
        return version.groupId().eq(GROUPS.ID)
                .and(version.revision().le(revision))
                .andNotExists(DSL.selectOne()
                        .from(later.table())
                        .where(later.groupId().eq(version.groupId())
                                .and(later.key().eq(version.key()))
                                .and(later.revision().gt(version.revision()))
                                .and(later.revision().le(revision))))
                .and(version.deleted().isFalse());
    }

    private record VersionFields(Table<?> table, Field<UUID> groupId, Field<UUID> key, Field<Long> revision,
            Field<Boolean> deleted) {}
}

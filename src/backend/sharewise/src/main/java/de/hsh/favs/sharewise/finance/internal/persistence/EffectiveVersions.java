package de.hsh.favs.sharewise.finance.internal.persistence;

import static de.hsh.favs.sharewise.finance.internal.persistence.generated.tables.Expenses.EXPENSES;
import static de.hsh.favs.sharewise.finance.internal.persistence.generated.tables.Groups.GROUPS;

import de.hsh.favs.sharewise.finance.internal.persistence.generated.tables.Expenses;
import java.util.Objects;
import org.jooq.Condition;
import org.jooq.Field;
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
        Objects.requireNonNull(snapshot, "snapshot");
        Field<Long> revision = snapshot.revision();
        Expenses later = EXPENSES.as(version.getName() + "_later");
        return version.GROUP_ID.eq(GROUPS.ID)
                .and(version.REVISION.le(revision))
                .andNotExists(DSL.selectOne()
                        .from(later)
                        .where(later.GROUP_ID.eq(version.GROUP_ID)
                                .and(later.KEY.eq(version.KEY))
                                .and(later.REVISION.gt(version.REVISION))
                                .and(later.REVISION.le(revision))))
                .and(version.DELETED.isFalse());
    }
}

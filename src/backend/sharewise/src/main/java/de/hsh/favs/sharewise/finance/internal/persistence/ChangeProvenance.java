package de.hsh.favs.sharewise.finance.internal.persistence;

import static de.hsh.favs.sharewise.finance.internal.persistence.generated.tables.ChangeRecords.CHANGE_RECORDS;

import de.hsh.favs.sharewise.finance.internal.group.FinancialRevision;
import de.hsh.favs.sharewise.finance.internal.persistence.generated.tables.ChangeRecords;
import de.hsh.favs.sharewise.finance.internal.persistence.generated.tables.Expenses;
import de.hsh.favs.sharewise.finance.internal.persistence.generated.tables.Settlements;
import de.hsh.favs.sharewise.finance.internal.persistence.generated.enums.ChangeSubject;
import de.hsh.favs.sharewise.finance.internal.query.ChangeMetadata;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import org.jooq.Field;
import org.jooq.Record;
import org.jooq.Table;

/**
 * Exact change metadata (QRY-B04): the journal entry recorded at the selected version's own
 * {@code (group_id, revision)}, joined in the same statement as the version, never the creation or the
 * latest entry of its key. The entry must also name the version's key, so a misattributed entry at that
 * revision is not mistaken for its provenance.
 *
 * <p>The join is outer so that a version without its journal entry, which violates the write
 * invariant of exactly one entry per version, fails the read instead of silently dropping the version.
 */
final class ChangeProvenance {

    private final ChangeRecords entry;

    private ChangeProvenance(ChangeRecords entry) {
        this.entry = entry;
    }

    /** Provenance through a journal alias of its own, distinct from every other table of the statement. */
    static ChangeProvenance as(String alias) {
        return new ChangeProvenance(CHANGE_RECORDS.as(Objects.requireNonNull(alias, "alias")));
    }

    /** The journal alias, for a statement that reads the journal entries themselves. */
    ChangeRecords entry() {
        return entry;
    }

    /** The expense versions with their journal entries, by the primary key {@code (group_id, revision)}. */
    Table<Record> joinedTo(Expenses version) {
        Objects.requireNonNull(version, "version");
        return joinedTo(version, version.GROUP_ID, version.REVISION, version.KEY, entry.EXPENSE_KEY, ChangeSubject.expense);
    }

    /** Settlement versions joined to the exact journal coordinate and subject key. */
    Table<Record> joinedTo(Settlements version) {
        Objects.requireNonNull(version, "version");
        return joinedTo(version, version.GROUP_ID, version.REVISION, version.KEY, entry.SETTLEMENT_KEY, ChangeSubject.settlement);
    }

    private Table<Record> joinedTo(Table<?> version, Field<UUID> groupId, Field<Long> revision, Field<UUID> key,
            Field<UUID> reference, ChangeSubject subject) {
        return version.leftJoin(entry).on(entry.GROUP_ID.eq(groupId)
                .and(entry.REVISION.eq(revision)).and(entry.SUBJECT.eq(subject)).and(reference.eq(key)));
    }

    /** The entry's fields that {@link #metadata} maps. */
    List<Field<?>> fields() {
        return List.of(entry.ACTOR_ID, entry.REVISION, entry.CREATED_AT);
    }

    /**
     * The metadata of a row that selected {@link #fields()}, for the version the diagnostic names. A
     * version without its entry is a data-contract error ({@code IllegalStateException}).
     */
    ChangeMetadata metadata(Record row, String version) {
        UUID actor = row.get(entry.ACTOR_ID);
        Long revision = row.get(entry.REVISION);
        OffsetDateTime createdAt = row.get(entry.CREATED_AT);
        if (actor == null || revision == null || createdAt == null) {
            throw new IllegalStateException("Financial version " + version + " has no journal entry at its revision");
        }
        return new ChangeMetadata(actor, new FinancialRevision(revision), createdAt.toInstant());
    }
}

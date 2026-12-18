package de.hsh.favs.sharewise.finance.internal.persistence;


import de.hsh.favs.sharewise.finance.internal.query.FinancialSnapshot;
import de.hsh.favs.sharewise.finance.internal.query.Journal;
import de.hsh.favs.sharewise.finance.internal.query.JournalEntry;
import de.hsh.favs.sharewise.finance.internal.query.JournalReader;
import de.hsh.favs.sharewise.finance.internal.query.RevisionBound;
import de.hsh.favs.sharewise.finance.internal.query.SnapshotRead;
import de.hsh.favs.sharewise.shared.infra.persistence.jooq.JooqAccess;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.function.BiFunction;
import org.jooq.Condition;
import org.jooq.Field;
import org.jooq.Record;
import org.jooq.Result;
import org.jooq.impl.DSL;
import org.springframework.context.annotation.Scope;
import org.springframework.stereotype.Repository;

/** One journal projection for complete and subject-restricted history. */
@Repository
@Scope("operation")
class JooqJournalReader implements JournalReader {

    private static final Comparator<JournalEntry> NEWEST_ENTRY_FIRST =
            Comparator.comparing((JournalEntry entry) -> entry.change().revision()).reversed();

    private final JooqAccess database;

    JooqJournalReader(JooqAccess database) {
        this.database = Objects.requireNonNull(database, "database");
    }

    @Override
    public SnapshotRead<Journal> journal(UUID groupId, RevisionBound bound) {
        Objects.requireNonNull(groupId, "groupId");
        Objects.requireNonNull(bound, "bound");
        SnapshotQuery snapshot = SnapshotQuery.at(bound);
        JournalQuery journal = new JournalQuery(snapshot);
        return readJournal(snapshot, groupId, journal, journal.all(),
                (resolved, entries) -> entries.requireCompleteAt(resolved.revision()));
    }

    @Override
    public SnapshotRead<Journal> expenseHistory(UUID groupId, UUID key, RevisionBound bound) {
        Objects.requireNonNull(groupId, "groupId");
        Objects.requireNonNull(key, "key");
        Objects.requireNonNull(bound, "bound");
        SnapshotQuery snapshot = SnapshotQuery.at(bound);
        JournalQuery journal = new JournalQuery(snapshot);
        return readJournal(snapshot, groupId, journal, journal.expense(key), (resolved, entries) -> entries);
    }

    @Override
    public SnapshotRead<Journal> settlementHistory(UUID groupId, UUID key, RevisionBound bound) {
        Objects.requireNonNull(groupId, "groupId");
        Objects.requireNonNull(key, "key");
        Objects.requireNonNull(bound, "bound");
        SnapshotQuery snapshot = SnapshotQuery.at(bound);
        JournalQuery journal = new JournalQuery(snapshot);
        return readJournal(snapshot, groupId, journal, journal.settlement(key), (resolved, entries) -> entries);
    }

    /** The journal entries satisfying the condition, newest first, checked by the given rule. */
    private SnapshotRead<Journal> readJournal(SnapshotQuery snapshot, UUID groupId, JournalQuery journal,
            Condition condition, BiFunction<FinancialSnapshot, Journal, Journal> check) {
        Field<Result<Record>> entries = DSL.multiset(DSL.select(journal.fields())
                .from(journal.source())
                .where(condition));
        return snapshot.fetch(database.dsl(), groupId, List.of(entries), (resolved, row) -> {
            List<JournalEntry> newestFirst = new ArrayList<>(row.get(entries).map(journal::entry));
            newestFirst.sort(NEWEST_ENTRY_FIRST);
            return check.apply(resolved, new Journal(newestFirst));
        });
    }
}

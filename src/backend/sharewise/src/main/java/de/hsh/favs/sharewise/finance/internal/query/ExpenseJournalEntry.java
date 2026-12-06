package de.hsh.favs.sharewise.finance.internal.query;

import de.hsh.favs.sharewise.finance.internal.accounting.ExpenseAmount;
import de.hsh.favs.sharewise.finance.internal.history.ChangeKind;
import java.util.Objects;
import java.util.UUID;

/**
 * A journal entry recording an expense version. The payload comes from exactly the version the entry
 * references, including the tombstone of a removal, never from the effective or latest version, so a
 * renamed expense keeps its old name at its old entries.
 */
public record ExpenseJournalEntry(ChangeMetadata change, ChangeKind kind, Payload expense) implements JournalEntry {

    public ExpenseJournalEntry {
        Objects.requireNonNull(change, "change");
        Objects.requireNonNull(kind, "kind");
        Objects.requireNonNull(expense, "expense");
    }

    /** The compact presentation data of the referenced version; its name is returned as stored. */
    public record Payload(UUID key, String name, UUID payerId, ExpenseAmount total) {

        public Payload {
            Objects.requireNonNull(key, "key");
            Objects.requireNonNull(name, "name");
            Objects.requireNonNull(payerId, "payerId");
            Objects.requireNonNull(total, "total");
            if (total.value() == 0) {
                throw new IllegalArgumentException("Expense total must be positive: " + key);
            }
        }
    }
}

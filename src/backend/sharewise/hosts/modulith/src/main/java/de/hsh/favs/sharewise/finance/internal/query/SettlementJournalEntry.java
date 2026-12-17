package de.hsh.favs.sharewise.finance.internal.query;

import de.hsh.favs.sharewise.finance.internal.history.ChangeKind;
import java.util.Objects;

/** A journal entry with the terms of exactly the referenced Settlement version, including a tombstone. */
public record SettlementJournalEntry(ChangeMetadata change, ChangeKind kind, SettlementPayload settlement)
        implements JournalEntry {

    public SettlementJournalEntry {
        Objects.requireNonNull(change, "change");
        Objects.requireNonNull(kind, "kind");
        Objects.requireNonNull(settlement, "settlement");
    }
}

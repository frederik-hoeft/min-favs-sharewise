package de.hsh.favs.sharewise.finance.internal.query;

import de.hsh.favs.sharewise.finance.internal.group.FinancialGroupState;
import java.util.Objects;

/**
 * A journal entry recording a lifecycle transition of the group, always of kind update, with the
 * resulting business state. The preceding state follows from the preceding group entry, or is
 * {@code open} if there is none; provisioning is never a recorded state.
 */
public record GroupJournalEntry(ChangeMetadata change, FinancialGroupState newState) implements JournalEntry {

    public GroupJournalEntry {
        Objects.requireNonNull(change, "change");
        Objects.requireNonNull(newState, "newState");
        if (newState == FinancialGroupState.PROVISIONING) {
            throw new IllegalArgumentException("A lifecycle entry cannot record provisioning: " + change);
        }
    }
}

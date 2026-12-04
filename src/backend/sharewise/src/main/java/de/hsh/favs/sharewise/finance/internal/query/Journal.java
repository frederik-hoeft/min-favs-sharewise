package de.hsh.favs.sharewise.finance.internal.query;

import de.hsh.favs.sharewise.finance.internal.group.FinancialRevision;
import java.util.List;
import java.util.Objects;

/**
 * Journal entries in strictly descending revision order: the general journal of a group, or the
 * history of one entity restricted from it, whose revisions need not be consecutive.
 */
public record Journal(List<JournalEntry> entries) {

    public Journal {
        entries = List.copyOf(Objects.requireNonNull(entries, "entries"));
        for (int index = 1; index < entries.size(); index++) {
            if (entries.get(index - 1).change().revision().compareTo(entries.get(index).change().revision()) <= 0) {
                throw new IllegalArgumentException("Journal entries must be in descending revision order");
            }
        }
    }

    /**
     * Returns this journal if it is the complete prefix at the given revision: exactly one entry for
     * every revision from it down to one, so none at zero. With strictly descending positive revisions,
     * that holds exactly when the first entry is at the revision and there are as many entries. Any other count means that a write
     * invariant was violated, and the journal is not presented with a gap (QRY-J03): a data-contract
     * error ({@code IllegalStateException}).
     */
    public Journal requireCompleteAt(FinancialRevision revision) {
        Objects.requireNonNull(revision, "revision");
        boolean startsAtRevision = entries.isEmpty() || entries.getFirst().change().revision().equals(revision);
        if (!startsAtRevision || entries.size() != revision.value()) {
            throw new IllegalStateException("The journal at revision " + revision.value() + " has "
                    + entries.size() + " entries");
        }
        return this;
    }
}

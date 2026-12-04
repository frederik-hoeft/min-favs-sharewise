package de.hsh.favs.sharewise.finance.internal.history;

import de.hsh.favs.sharewise.finance.internal.group.FinancialRevision;
import java.util.Objects;
import java.util.UUID;

/**
 * An expense journal subject: the complete new version and the operation that produced it.
 * The kind is {@link ChangeKind#DELETE} exactly for a deleted version; any other combination
 * throws {@code IllegalArgumentException}.
 */
public record ExpenseChange(ExpenseVersion version, ChangeKind kind) implements MonetaryChange {

    public ExpenseChange {
        Objects.requireNonNull(version, "version");
        Objects.requireNonNull(kind, "kind");
        if ((kind == ChangeKind.DELETE) != version.deleted()) {
            throw new IllegalArgumentException("Journal kind " + kind + " contradicts deleted=" + version.deleted());
        }
    }

    @Override
    public UUID groupId() { return version.groupId(); }

    @Override
    public UUID key() { return version.key(); }

    @Override
    public FinancialRevision revision() { return version.revision(); }

    @Override
    public void requireAuthor(UUID actorId) {
        if (!version.payerId().equals(actorId)) {
            throw new IllegalStateException("Expense " + version.key() + " is paid by another actor than the caller");
        }
    }
}

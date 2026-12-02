package de.hsh.favs.sharewise.finance.internal.history;

import java.util.Objects;

/**
 * An expense journal subject: the complete new version and the operation that produced it.
 * The kind is {@link ChangeKind#DELETE} exactly for a deleted version; any other combination
 * throws {@code IllegalArgumentException}.
 */
public record ExpenseChange(ExpenseVersion version, ChangeKind kind) implements FinancialChange {

    public ExpenseChange {
        Objects.requireNonNull(version, "version");
        Objects.requireNonNull(kind, "kind");
        if ((kind == ChangeKind.DELETE) != version.deleted()) {
            throw new IllegalArgumentException("Journal kind " + kind + " contradicts deleted=" + version.deleted());
        }
    }
}

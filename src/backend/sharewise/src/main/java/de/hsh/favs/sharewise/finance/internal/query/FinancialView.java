package de.hsh.favs.sharewise.finance.internal.query;

import java.util.Objects;

/**
 * A view of a group's financial state: a projection together with the committed snapshot it
 * describes, both observed by one read statement. A view exists only for a ready root and a bound
 * within its head, so its snapshot is never provisioning; it is the successful result of every
 * Finance read operation.
 */
public record FinancialView<T>(FinancialSnapshot snapshot, T projection) {

    public FinancialView {
        Objects.requireNonNull(snapshot, "snapshot");
        Objects.requireNonNull(projection, "projection");
    }
}

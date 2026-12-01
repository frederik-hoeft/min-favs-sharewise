package de.hsh.favs.sharewise.finance.internal.expense;

import java.math.BigInteger;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Untrusted expense content as sent by a client, independent of the transport. Every value may be
 * missing or invalid, and lists may contain {@code null} elements; their order is the request order.
 */
public record ExpenseInput(
        String name,
        String description,
        BigInteger totalAmountMinor,
        String splitStrategy,
        List<String> participantIds,
        List<Share> allocations) {

    public ExpenseInput {
        participantIds = immutableCopy(participantIds);
        allocations = immutableCopy(allocations);
    }

    public record Share(String participantId, BigInteger amountMinor) {
    }

    /** {@link List#copyOf} would reject the {@code null} elements that validation has to report. */
    private static <T> List<T> immutableCopy(List<T> list) {
        return list == null ? null : Collections.unmodifiableList(new ArrayList<>(list));
    }
}

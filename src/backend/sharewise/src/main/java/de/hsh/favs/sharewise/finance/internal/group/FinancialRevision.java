package de.hsh.favs.sharewise.finance.internal.group;

/** A nonnegative group-local financial coordinate, independent of the allocator. */
public record FinancialRevision(long value) implements Comparable<FinancialRevision> {
    public FinancialRevision {
        if (value < 0) {
            throw new IllegalArgumentException("Financial revision must be nonnegative");
        }
    }

    public FinancialRevision requirePositive() {
        if (value == 0) {
            throw new IllegalArgumentException("Entity revision must be positive");
        }
        return this;
    }

    @Override
    public int compareTo(FinancialRevision other) {
        return Long.compare(value, other.value);
    }
}

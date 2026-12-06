package de.hsh.favs.sharewise.shared.infra.identifiers;

import java.util.Comparator;
import java.util.UUID;

/** Shared, allocation-free UUID ordering for canonical identifier representations. */
public final class UuidComparators {
    private UuidComparators() {}

    /** Equivalent to ascending lexical order of canonical lowercase UUID strings. */
    public static final Comparator<UUID> CANONICAL = (left, right) -> {
        int high = Long.compareUnsigned(left.getMostSignificantBits(), right.getMostSignificantBits());
        return high != 0 ? high : Long.compareUnsigned(left.getLeastSignificantBits(), right.getLeastSignificantBits());
    };
}

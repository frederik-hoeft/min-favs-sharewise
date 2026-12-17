package de.hsh.favs.sharewise.finance.internal.query;

import de.hsh.favs.sharewise.finance.internal.group.FinancialRevision;
import java.util.Objects;
import java.util.Optional;

/**
 * The financial revision a read describes: the group's current revision when no maximum
 * is given, otherwise exactly the given one. Zero is a valid explicit bound; a maximum above the
 * group's head makes the read invalid rather than selecting the head.
 */
public record RevisionBound(Optional<FinancialRevision> maximum) {

    private static final RevisionBound CURRENT = new RevisionBound(Optional.empty());

    public RevisionBound {
        Objects.requireNonNull(maximum, "maximum");
    }

    /** The group's current revision, whatever it is when the read executes. */
    public static RevisionBound current() {
        return CURRENT;
    }

    /** Exactly the given revision, as visible in the caller's segment. */
    public static RevisionBound at(FinancialRevision revision) {
        return new RevisionBound(Optional.of(Objects.requireNonNull(revision, "revision")));
    }

    /** Whether this bound lies above the given head, so that no snapshot matches it. */
    public boolean exceeds(FinancialRevision head) {
        Objects.requireNonNull(head, "head");
        return maximum.map(revision -> revision.compareTo(head) > 0).orElse(false);
    }
}

package de.hsh.favs.sharewise.finance.internal.projection;

import de.hsh.favs.sharewise.finance.internal.actor.FinancialActor;
import java.util.Objects;

/**
 * Decision of {@link MembershipTransitionPolicy}, carrying the snapshots its branch needs. Only
 * {@link Insert} and {@link Supersede} imply a write.
 */
sealed interface MembershipTransition {

    /** Retain a previously unknown actor. */
    record Insert(FinancialActor actor) implements MembershipTransition {
        public Insert {
            Objects.requireNonNull(actor, "actor");
        }
    }

    /** Replace the retained actor by a newer revision. */
    record Supersede(FinancialActor current, FinancialActor next) implements MembershipTransition {
        public Supersede {
            Objects.requireNonNull(current, "current");
            Objects.requireNonNull(next, "next");
        }
    }

    /** The received revision is not newer than the retained one, whose state stands. */
    record Unchanged(FinancialActor current, FinancialActor received) implements MembershipTransition {
        public Unchanged {
            Objects.requireNonNull(current, "current");
            Objects.requireNonNull(received, "received");
        }

        /** Whether both facts claim the same revision with different states: a producer defect. */
        boolean isStateMismatch() {
            return current.upstreamRevision() == received.upstreamRevision() && current.state() != received.state();
        }
    }
}

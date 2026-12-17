package de.hsh.favs.sharewise.finance.internal.lifecycle;

import de.hsh.favs.sharewise.finance.internal.group.FinancialGroupState;
import java.util.Objects;
import java.util.Optional;

/** The allowed lifecycle transitions of an activated group; no persistence or authorization. */
final class LifecyclePolicy {

    private LifecyclePolicy() {
    }

    /**
     * The failure that forbids moving from {@code current} to {@code target}, or empty if allowed. The
     * operation rejects an archived group before it compares the expected head; the policy repeats
     * that terminal rule so it holds on its own.
     * Close and reopen are the reversible transitions; archival from open or closed is terminal. The
     * policy decides only the state change: archival's authority and balance conditions are checked by
     * the operation. Provisioning is technical: the caller rejects it as not ready before.
     */
    static Optional<LifecycleFailure> check(FinancialGroupState current, FinancialGroupState target) {
        Objects.requireNonNull(current, "current");
        Objects.requireNonNull(target, "target");
        if (current == FinancialGroupState.PROVISIONING || target == FinancialGroupState.PROVISIONING) {
            throw new IllegalArgumentException("Provisioning is not a lifecycle state");
        }
        if (current == FinancialGroupState.ARCHIVED) {
            return Optional.of(new LifecycleFailure.GroupArchived());
        }
        boolean allowed = switch (target) {
            case OPEN -> current == FinancialGroupState.CLOSED;
            case CLOSED -> current == FinancialGroupState.OPEN;
            case ARCHIVED -> true;
            case PROVISIONING -> throw new IllegalStateException("Rejected above");
        };
        return allowed ? Optional.empty() : Optional.of(new LifecycleFailure.InvalidTransition());
    }
}

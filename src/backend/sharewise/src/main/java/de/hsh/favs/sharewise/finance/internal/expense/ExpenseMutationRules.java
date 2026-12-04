package de.hsh.favs.sharewise.finance.internal.expense;

import de.hsh.favs.sharewise.finance.internal.actor.FinancialActorStore;
import de.hsh.favs.sharewise.finance.internal.actor.MembershipState;
import de.hsh.favs.sharewise.finance.internal.group.FinancialGroupState;
import de.hsh.favs.sharewise.finance.internal.group.FinancialRevision;
import de.hsh.favs.sharewise.finance.internal.history.ExpenseVersion;
import de.hsh.favs.sharewise.finance.internal.history.FinancialHistoryStore;
import de.hsh.favs.sharewise.finance.internal.mutation.MonetaryFailure;
import de.hsh.favs.sharewise.finance.internal.mutation.MonetaryMutationProtocol.LockedGroup;
import de.hsh.favs.sharewise.shared.result.Result;
import java.util.HashSet;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.context.annotation.Scope;
import org.springframework.stereotype.Component;

/** Expense-specific locked decisions, preserving lifecycle, caller and participant precedence. */
@Component
@Scope("operation")
class ExpenseMutationRules {

    private final FinancialActorStore actors;
    private final FinancialHistoryStore history;

    ExpenseMutationRules(FinancialActorStore actors, FinancialHistoryStore history) {
        this.actors = Objects.requireNonNull(actors, "actors");
        this.history = Objects.requireNonNull(history, "history");
    }

    Optional<MonetaryFailure> creationFailure(LockedGroup group, Set<UUID> participants) {
        if (group.root().state() != FinancialGroupState.OPEN) {
            return Optional.of(new MonetaryFailure.GroupNotOpen());
        }
        Set<UUID> required = new HashSet<>(participants);
        required.add(group.caller());
        Map<UUID, MembershipState> states = actors.findStates(group.root().id(), required);
        Optional<MonetaryFailure> caller = callerFailure(group, states);
        return caller.isPresent() ? caller : participantFailure(participants, Set.of(), states);
    }

    private Optional<MonetaryFailure> editFailure(LockedGroup group) {
        if (group.root().state() != FinancialGroupState.OPEN) {
            return Optional.of(new MonetaryFailure.GroupNotOpen());
        }
        return callerFailure(group, actors.findStates(group.root().id(), Set.of(group.caller())));
    }

    private static Optional<MonetaryFailure> callerFailure(LockedGroup group, Map<UUID, MembershipState> states) {
        return switch (states.get(group.caller())) {
            case null -> Optional.of(new MonetaryFailure.ActorNotReady());
            case REMOVED -> Optional.of(new MonetaryFailure.ActorInactive());
            case ACTIVE -> Optional.empty();
        };
    }

    private static Optional<MonetaryFailure> participantFailure(Set<UUID> participants, Set<UUID> preceding,
            Map<UUID, MembershipState> states) {
        return switch (ParticipantEligibility.of(participants, preceding, states)) {
            case ELIGIBLE -> Optional.empty();
            case NOT_READY -> Optional.of(new MonetaryFailure.ActorNotReady());
            case INACTIVE -> Optional.of(new MonetaryFailure.ActorInactive());
        };
    }

    /**
     * Whether the actors of the locked group permit the participants of a new version. Participants
     * of the preceding version may stay in any state; every other one must be an active actor. Only
     * newly required actors other than the already-validated caller are looked up.
     */
    Optional<MonetaryFailure> ineligibleParticipants(LockedGroup group, Set<UUID> participants,
            Set<UUID> preceding) {
        Objects.requireNonNull(group, "group");
        Set<UUID> retained = new HashSet<>(preceding);
        retained.add(group.caller());
        Set<UUID> required = ParticipantEligibility.mustBeActive(participants, retained);
        if (required.isEmpty()) {
            return Optional.empty();
        }
        return participantFailure(participants, retained, actors.findStates(group.root().id(), required));
    }

    /**
     * The latest version of an expense that the caller may correct or remove: it exists in the group
     * and is not removed, the caller paid it, and it is the version the caller expected. A removed
     * expense is not found whatever the expected revision, and a caller who did not pay it learns
     * nothing about its versions.
     */
    Result<ExpenseVersion, MonetaryFailure> editableVersion(LockedGroup group, UUID key,
            FinancialRevision expectedRevision) {
        Objects.requireNonNull(group, "group");
        Objects.requireNonNull(expectedRevision, "expectedRevision");
        Optional<MonetaryFailure> rejected = editFailure(group);
        if (rejected.isPresent()) {
            return Result.err(rejected.get());
        }
        Optional<ExpenseVersion> latest = history.latestExpenseVersion(group.root().id(), key);
        if (latest.isEmpty() || latest.get().deleted()) {
            return Result.err(new MonetaryFailure.ExpenseNotFound());
        }
        if (!latest.get().payerId().equals(group.caller())) {
            return Result.err(new MonetaryFailure.PayerRequired());
        }
        if (!latest.get().revision().equals(expectedRevision)) {
            return Result.err(new MonetaryFailure.ExpenseVersionConflict());
        }
        return Result.ok(latest.get());
    }
}

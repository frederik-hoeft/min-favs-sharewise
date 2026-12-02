package de.hsh.favs.sharewise.finance.internal.expense;

import de.hsh.favs.sharewise.finance.internal.actor.FinancialActor;
import de.hsh.favs.sharewise.finance.internal.actor.FinancialActorStore;
import de.hsh.favs.sharewise.finance.internal.actor.MembershipState;
import de.hsh.favs.sharewise.finance.internal.group.FinancialGroup;
import de.hsh.favs.sharewise.finance.internal.group.FinancialGroupFailure;
import de.hsh.favs.sharewise.finance.internal.group.FinancialGroupState;
import de.hsh.favs.sharewise.finance.internal.group.FinancialGroupStore;
import de.hsh.favs.sharewise.finance.internal.group.FinancialRevision;
import de.hsh.favs.sharewise.finance.internal.history.ExpenseChange;
import de.hsh.favs.sharewise.finance.internal.history.ExpenseVersion;
import de.hsh.favs.sharewise.finance.internal.history.FinancialHistoryStore;
import de.hsh.favs.sharewise.groups.GroupAuthorizationContext;
import de.hsh.favs.sharewise.groups.GroupAuthorizationFailure;
import de.hsh.favs.sharewise.groups.GroupRole;
import de.hsh.favs.sharewise.identity.IdentityContext;
import de.hsh.favs.sharewise.shared.infra.transactions.Transactions;
import de.hsh.favs.sharewise.shared.result.Result;
import de.hsh.favs.sharewise.shared.validation.ValidationErrors;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Supplier;
import org.springframework.context.annotation.Scope;
import org.springframework.stereotype.Component;

/**
 * The protocol every expense mutation follows, so that its order of checks exists once:
 * membership evidence, then input validation, then one write segment that locks the group's
 * existing root and checks readiness, the open state and the caller's actor before the
 * operation's own rule decides under the same lock. Only when the rule accepts does the segment
 * advance the revision once and append the change with the caller as journal author; every
 * expected failure rolls the segment back before anything is written.
 *
 * <p>Unexpected failures, including a violated write invariant, propagate from the segment and
 * roll it back. A failed commit has an uncertain outcome and is never reported as a result.
 */
@Component
@Scope("operation")
class ExpenseMutationProtocol {

    private final IdentityContext identity;
    private final GroupAuthorizationContext authorization;
    private final Transactions transactions;
    private final FinancialGroupStore groups;
    private final FinancialActorStore actors;
    private final FinancialHistoryStore history;

    ExpenseMutationProtocol(IdentityContext identity, GroupAuthorizationContext authorization,
            Transactions transactions, FinancialGroupStore groups, FinancialActorStore actors,
            FinancialHistoryStore history) {
        this.identity = Objects.requireNonNull(identity, "identity");
        this.authorization = Objects.requireNonNull(authorization, "authorization");
        this.transactions = Objects.requireNonNull(transactions, "transactions");
        this.groups = Objects.requireNonNull(groups, "groups");
        this.actors = Objects.requireNonNull(actors, "actors");
        this.history = Objects.requireNonNull(history, "history");
    }

    /**
     * Runs one expense mutation of the group.
     *
     * @param validation validates the operation's input; called only after admission
     * @param rule       decides the operation under the root lock, after the shared checks passed
     */
    <I> Result<CommittedExpense, ExpenseFailure> mutate(UUID groupId,
            Supplier<Result<I, ValidationErrors>> validation, Rule<I> rule) {
        Objects.requireNonNull(groupId, "groupId");
        Objects.requireNonNull(validation, "validation");
        Objects.requireNonNull(rule, "rule");
        if (authorization.requireMember(groupId) instanceof Result.Err<GroupRole, GroupAuthorizationFailure>(
                GroupAuthorizationFailure cause)) {
            return Result.err(new ExpenseFailure.NotAdmitted(cause));
        }
        // Membership evidence is admitted only for an authenticated caller.
        UUID caller = identity.requireUserId();
        return switch (Objects.requireNonNull(validation.get(), "validation result")) {
            case Result.Err<I, ValidationErrors>(ValidationErrors errors) ->
                Result.err(new ExpenseFailure.InvalidInput(errors));
            case Result.Ok<I, ValidationErrors>(I input) -> transactions.executeWrite(() ->
                lockOpenGroup(groupId, caller)
                    .flatMap(group -> rule.decide(group, input).map(pending -> append(group, pending))));
        };
    }

    /**
     * Whether the actors of the locked group permit the participants of a new version. Participants
     * of the preceding version may stay in any state; every other one must be an active actor. Only
     * those are looked up, so a correction that keeps its participants reads no actor.
     */
    Optional<ExpenseFailure> ineligibleParticipants(LockedGroup group, Set<UUID> participants,
            Set<UUID> preceding) {
        Objects.requireNonNull(group, "group");
        Set<UUID> required = ParticipantEligibility.mustBeActive(participants, preceding);
        if (required.isEmpty()) {
            return Optional.empty();
        }
        return switch (ParticipantEligibility.of(participants, preceding,
                actors.findStates(group.root().id(), required))) {
            case ELIGIBLE -> Optional.empty();
            case NOT_READY -> Optional.of(new ExpenseFailure.ActorNotReady());
            case INACTIVE -> Optional.of(new ExpenseFailure.ActorInactive());
        };
    }

    /**
     * The latest version of an expense that the caller may correct or remove: it exists in the group
     * and is not removed, the caller paid it, and it is the version the caller expected. A removed
     * expense is not found whatever the expected revision, and a caller who did not pay it learns
     * nothing about its versions.
     */
    Result<ExpenseVersion, ExpenseFailure> editableVersion(LockedGroup group, UUID key,
            FinancialRevision expectedRevision) {
        Objects.requireNonNull(group, "group");
        Objects.requireNonNull(expectedRevision, "expectedRevision");
        Optional<ExpenseVersion> latest = history.latestExpenseVersion(group.root().id(), key);
        if (latest.isEmpty() || latest.get().deleted()) {
            return Result.err(new ExpenseFailure.ExpenseNotFound());
        }
        if (!latest.get().payerId().equals(group.caller())) {
            return Result.err(new ExpenseFailure.PayerRequired());
        }
        if (!latest.get().revision().equals(expectedRevision)) {
            return Result.err(new ExpenseFailure.VersionConflict());
        }
        return Result.ok(latest.get());
    }

    private Result<LockedGroup, ExpenseFailure> lockOpenGroup(UUID groupId, UUID caller) {
        return switch (groups.lockExisting(groupId).requireReady()) {
            case Result.Err<FinancialGroup, FinancialGroupFailure> ignored ->
                Result.err(new ExpenseFailure.GroupNotReady());
            case Result.Ok<FinancialGroup, FinancialGroupFailure>(FinancialGroup root) -> {
                if (root.state() != FinancialGroupState.OPEN) {
                    yield Result.err(new ExpenseFailure.GroupNotOpen());
                }
                Optional<FinancialActor> actor = actors.find(groupId, caller);
                if (actor.isEmpty()) {
                    yield Result.err(new ExpenseFailure.ActorNotReady());
                }
                if (actor.get().state() != MembershipState.ACTIVE) {
                    yield Result.err(new ExpenseFailure.ActorInactive());
                }
                yield Result.ok(new LockedGroup(root, caller));
            }
        };
    }

    private CommittedExpense append(LockedGroup group, PendingChange pending) {
        FinancialGroup advanced = groups.advanceRevision(group.root());
        ExpenseChange change = Objects.requireNonNull(pending.at(advanced.currentRevision()), "change");
        ExpenseVersion version = change.version();
        // The payer never changes and is the only one who can change an expense, so they author every entry.
        if (!version.payerId().equals(group.caller())) {
            throw new IllegalStateException("Expense " + version.key() + " is paid by another actor than the caller");
        }
        history.append(advanced, group.caller(), change);
        return new CommittedExpense(version.groupId(), version.key(), version.revision());
    }

    /** The locked, open root of the group and its admitted, active caller. */
    record LockedGroup(FinancialGroup root, UUID caller) {

        LockedGroup {
            Objects.requireNonNull(root, "root");
            Objects.requireNonNull(caller, "caller");
        }
    }

    /** An accepted change whose revision is allocated only after the decision. */
    @FunctionalInterface
    interface PendingChange {

        ExpenseChange at(FinancialRevision revision);
    }

    /** The checks and the change specific to one operation, decided under the root lock. */
    @FunctionalInterface
    interface Rule<I> {

        Result<PendingChange, ExpenseFailure> decide(LockedGroup group, I input);
    }
}

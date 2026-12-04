package de.hsh.favs.sharewise.finance.internal.mutation;

import de.hsh.favs.sharewise.finance.internal.group.FinancialGroup;
import de.hsh.favs.sharewise.finance.internal.group.FinancialGroupStore;
import de.hsh.favs.sharewise.finance.internal.group.FinancialRevision;
import de.hsh.favs.sharewise.finance.internal.history.FinancialHistoryStore;
import de.hsh.favs.sharewise.finance.internal.history.MonetaryChange;
import de.hsh.favs.sharewise.groups.GroupAuthorizationContext;
import de.hsh.favs.sharewise.groups.GroupAuthorizationFailure;
import de.hsh.favs.sharewise.groups.GroupRole;
import de.hsh.favs.sharewise.identity.IdentityContext;
import de.hsh.favs.sharewise.shared.infra.transactions.Transactions;
import de.hsh.favs.sharewise.shared.result.Result;
import de.hsh.favs.sharewise.shared.validation.ValidationErrors;
import java.util.Objects;
import java.util.UUID;
import java.util.function.Supplier;
import org.springframework.context.annotation.Scope;
import org.springframework.stereotype.Component;

/**
 * One admitted monetary mutation: validate, lock the ready root in one write segment, decide,
 * allocate and append. Subject rules own lifecycle, actor eligibility and authority. Rejections
 * roll back; unexpected failures (including uncertain commit) propagate without replay.
 */
@Component
@Scope("operation")
public class MonetaryMutationProtocol {

    private final IdentityContext identity;
    private final GroupAuthorizationContext authorization;
    private final Transactions transactions;
    private final FinancialGroupStore groups;
    private final FinancialHistoryStore history;

    public MonetaryMutationProtocol(IdentityContext identity, GroupAuthorizationContext authorization,
            Transactions transactions, FinancialGroupStore groups, FinancialHistoryStore history) {
        this.identity = Objects.requireNonNull(identity, "identity");
        this.authorization = Objects.requireNonNull(authorization, "authorization");
        this.transactions = Objects.requireNonNull(transactions, "transactions");
        this.groups = Objects.requireNonNull(groups, "groups");
        this.history = Objects.requireNonNull(history, "history");
    }

    /**
     * Runs one monetary mutation of the group.
     *
     * @param validation validates the operation's input; called only after admission
     * @param rule       decides the operation under the root lock, after the shared checks passed
     */
    public <I> Result<CommittedMutation, MonetaryFailure> mutate(UUID groupId,
            Supplier<Result<I, ValidationErrors>> validation, Rule<I> rule) {
        Objects.requireNonNull(groupId, "groupId");
        Objects.requireNonNull(validation, "validation");
        Objects.requireNonNull(rule, "rule");
        if (authorization.requireMember(groupId) instanceof Result.Err<GroupRole, GroupAuthorizationFailure>(
                GroupAuthorizationFailure cause)) {
            return Result.err(new MonetaryFailure.NotAdmitted(cause));
        }
        // Membership evidence is admitted only for an authenticated caller.
        UUID caller = identity.requireUserId();
        return switch (Objects.requireNonNull(validation.get(), "validation result")) {
            case Result.Err<I, ValidationErrors>(ValidationErrors errors) ->
                Result.err(new MonetaryFailure.InvalidInput(errors));
            case Result.Ok<I, ValidationErrors>(I input) -> transactions.executeWrite(() ->
                lockReadyGroup(groupId, caller)
                    .flatMap(group -> rule.decide(group, input).map(pending -> append(group, pending))));
        };
    }

    private Result<LockedGroup, MonetaryFailure> lockReadyGroup(UUID groupId, UUID caller) {
        return groups.lockExisting(groupId).requireReady()
                .map(root -> new LockedGroup(root, caller))
                .mapError(ignored -> new MonetaryFailure.GroupNotReady());
    }

    private CommittedMutation append(LockedGroup group, PendingChange pending) {
        FinancialGroup advanced = groups.advanceRevision(group.root());
        MonetaryChange change = Objects.requireNonNull(pending.at(advanced.currentRevision()), "change");
        change.requireAuthor(group.caller());
        history.append(advanced, group.caller(), change);
        return new CommittedMutation(change.groupId(), change.key(), change.revision());
    }

    /** The locked, ready root and verified caller; subject eligibility is not established yet. */
    public record LockedGroup(FinancialGroup root, UUID caller) {

        public LockedGroup {
            Objects.requireNonNull(root, "root");
            Objects.requireNonNull(caller, "caller");
        }
    }

    /** An accepted change whose revision is allocated only after the decision. */
    @FunctionalInterface
    public interface PendingChange {

        MonetaryChange at(FinancialRevision revision);
    }

    /** The checks and the change specific to one operation, decided under the root lock. */
    @FunctionalInterface
    public interface Rule<I> {

        Result<PendingChange, MonetaryFailure> decide(LockedGroup group, I input);
    }
}

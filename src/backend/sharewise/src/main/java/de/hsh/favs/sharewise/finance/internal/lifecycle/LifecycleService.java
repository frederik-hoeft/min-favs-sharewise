package de.hsh.favs.sharewise.finance.internal.lifecycle;

import de.hsh.favs.sharewise.finance.internal.actor.FinancialActorStore;
import de.hsh.favs.sharewise.finance.internal.actor.MembershipState;
import de.hsh.favs.sharewise.finance.internal.group.FinancialGroup;
import de.hsh.favs.sharewise.finance.internal.group.FinancialGroupState;
import de.hsh.favs.sharewise.finance.internal.group.FinancialGroupStore;
import de.hsh.favs.sharewise.finance.internal.group.FinancialRevision;
import de.hsh.favs.sharewise.finance.internal.history.FinancialLedgerStore;
import de.hsh.favs.sharewise.finance.internal.history.LifecycleChange;
import de.hsh.favs.sharewise.groups.GroupAuthorizationContext;
import de.hsh.favs.sharewise.groups.GroupAuthorizationFailure;
import de.hsh.favs.sharewise.groups.GroupRole;
import de.hsh.favs.sharewise.identity.IdentityContext;
import de.hsh.favs.sharewise.shared.infra.transactions.Transactions;
import de.hsh.favs.sharewise.shared.result.Result;
import de.hsh.favs.sharewise.shared.validation.ValidationError;
import de.hsh.favs.sharewise.shared.validation.ValidationErrors;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.context.annotation.Scope;
import org.springframework.stereotype.Component;

/**
 * Close and reopen a group's finances (P5.3a); archival extends this operation in P5.3b.
 *
 * <p>Order: scoped administrator evidence, input validation, then one write segment that locks the
 * ready root and checks the caller's actor, the terminal state, the expected group head and the
 * allowed transition, in that order. An accepted transition advances one revision, writes the new state and appends the
 * {@code group} journal entry together. Every rejection rolls back without effect. The result is the
 * committed transition itself, never a later read; unexpected failures, including an uncertain
 * commit, propagate without replay.
 */
@Component
@Scope("operation")
public class LifecycleService {

    private final IdentityContext identity;
    private final GroupAuthorizationContext authorization;
    private final Transactions transactions;
    private final FinancialGroupStore groups;
    private final FinancialActorStore actors;
    private final FinancialLedgerStore ledger;

    public LifecycleService(IdentityContext identity, GroupAuthorizationContext authorization,
            Transactions transactions, FinancialGroupStore groups, FinancialActorStore actors,
            FinancialLedgerStore ledger) {
        this.identity = Objects.requireNonNull(identity, "identity");
        this.authorization = Objects.requireNonNull(authorization, "authorization");
        this.transactions = Objects.requireNonNull(transactions, "transactions");
        this.groups = Objects.requireNonNull(groups, "groups");
        this.actors = Objects.requireNonNull(actors, "actors");
        this.ledger = Objects.requireNonNull(ledger, "ledger");
    }

    public Result<LifecycleSnapshot, LifecycleFailure> transition(LifecycleCommand command) {
        Objects.requireNonNull(command, "command");
        if (authorization.requireAdministrator(command.groupId()) instanceof Result.Err<GroupRole,
                GroupAuthorizationFailure>(GroupAuthorizationFailure cause)) {
            return Result.err(new LifecycleFailure.NotAdmitted(cause));
        }
        // Administrator evidence is admitted only for an authenticated caller.
        UUID caller = identity.requireUserId();
        return switch (terms(command)) {
            case Result.Err<Terms, ValidationErrors>(ValidationErrors errors) ->
                Result.err(new LifecycleFailure.InvalidInput(errors));
            case Result.Ok<Terms, ValidationErrors>(Terms terms) ->
                transactions.executeWrite(() -> decide(command.groupId(), caller, terms));
        };
    }

    private Result<LifecycleSnapshot, LifecycleFailure> decide(UUID groupId, UUID caller, Terms terms) {
        Optional<FinancialGroup> ready = groups.lockExisting(groupId).requireReady()
                .fold(Optional::of, ignored -> Optional.empty());
        if (ready.isEmpty()) {
            return Result.err(new LifecycleFailure.GroupNotReady());
        }
        FinancialGroup root = ready.get();
        MembershipState actor = actors.findStates(groupId, Set.of(caller)).get(caller);
        if (actor == null) {
            return Result.err(new LifecycleFailure.ActorNotReady());
        }
        if (actor == MembershipState.REMOVED) {
            return Result.err(new LifecycleFailure.ActorInactive());
        }
        if (root.state() == FinancialGroupState.ARCHIVED) {
            return Result.err(new LifecycleFailure.GroupArchived());
        }
        // The head before the transition: a caller who reviewed an older state reloads first.
        if (!root.currentRevision().equals(terms.expectedRevision())) {
            return Result.err(new LifecycleFailure.GroupRevisionConflict());
        }
        Optional<LifecycleFailure> forbidden = LifecyclePolicy.check(root.state(), terms.newState());
        if (forbidden.isPresent()) {
            return Result.err(forbidden.get());
        }
        FinancialGroup advanced = groups.advanceRevision(root);
        FinancialGroup changed = groups.transition(advanced, terms.newState());
        ledger.append(changed, caller, new LifecycleChange(groupId, changed.currentRevision(), changed.state()));
        return Result.ok(new LifecycleSnapshot(groupId, changed.currentRevision(), changed.state()));
    }

    /** The validated target state and expected group head; zero is a valid head. */
    private record Terms(FinancialGroupState newState, FinancialRevision expectedRevision) { }

    private static Result<Terms, ValidationErrors> terms(LifecycleCommand command) {
        List<ValidationError> errors = new ArrayList<>();
        Optional<FinancialGroupState> state = targetState(command.newState(), errors);
        Optional<FinancialRevision> head = command.expectedRevision().fold(Optional::of, error -> {
            errors.add(error);
            return Optional.empty();
        });
        return errors.isEmpty() ? Result.ok(new Terms(state.orElseThrow(), head.orElseThrow()))
            : Result.err(new ValidationErrors(errors));
    }

    private static Optional<FinancialGroupState> targetState(String raw, List<ValidationError> errors) {
        if (raw == null) {
            errors.add(new ValidationError("newState", "required", "Choose the new financial state."));
            return Optional.empty();
        }
        Optional<FinancialGroupState> state = switch (raw) {
            case "open" -> Optional.of(FinancialGroupState.OPEN);
            case "closed" -> Optional.of(FinancialGroupState.CLOSED);
            case "archived" -> Optional.of(FinancialGroupState.ARCHIVED);
            default -> Optional.empty();
        };
        if (state.isEmpty()) {
            errors.add(new ValidationError("newState", "invalid", "Expected open, closed or archived."));
        }
        return state;
    }
}

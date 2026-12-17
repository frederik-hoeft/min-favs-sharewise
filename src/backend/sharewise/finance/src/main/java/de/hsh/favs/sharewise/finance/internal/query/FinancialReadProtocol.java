package de.hsh.favs.sharewise.finance.internal.query;

import de.hsh.favs.sharewise.finance.internal.group.FinancialGroup;
import de.hsh.favs.sharewise.finance.internal.group.FinancialGroupFailure;
import de.hsh.favs.sharewise.groups.GroupAuthorizationContext;
import de.hsh.favs.sharewise.groups.GroupAuthorizationFailure;
import de.hsh.favs.sharewise.groups.GroupRole;
import de.hsh.favs.sharewise.identity.IdentityContext;
import de.hsh.favs.sharewise.shared.infra.transactions.Transactions;
import de.hsh.favs.sharewise.shared.result.Result;
import java.util.Objects;
import java.util.UUID;
import java.util.function.Function;
import org.springframework.context.annotation.Scope;
import org.springframework.stereotype.Component;

/**
 * The protocol every Finance read follows, so that its order of checks exists once: membership
 * evidence, then the caller's identity, then one read segment with exactly one port call, whose
 * single statement observed everything the remaining checks need. From that result, readiness is
 * decided first, then whether the bound lies within the head, then the operation's own outcome, such
 * as an expense that is not found.
 *
 * <p>No Finance state is read before admission. The segment takes no lock and writes nothing; it
 * abstains on success and rolls back on an expected failure. Unexpected failures of the port,
 * including a violated data contract, propagate unchanged.
 */
@Component
@Scope("operation")
class FinancialReadProtocol {

    private final IdentityContext identity;
    private final GroupAuthorizationContext authorization;
    private final Transactions transactions;

    FinancialReadProtocol(IdentityContext identity, GroupAuthorizationContext authorization,
            Transactions transactions) {
        this.identity = Objects.requireNonNull(identity, "identity");
        this.authorization = Objects.requireNonNull(authorization, "authorization");
        this.transactions = Objects.requireNonNull(transactions, "transactions");
    }

    /**
     * Runs one read of the group.
     *
     * @param read   the one port call, given the admitted caller; called once inside the segment
     * @param decide the operation's own outcome from the projection of a ready root within its head
     */
    <T, R> Result<FinancialView<R>, FinancialReadFailure> read(UUID groupId,
            Function<UUID, SnapshotRead<T>> read, Function<T, Result<R, FinancialReadFailure>> decide) {
        Objects.requireNonNull(groupId, "groupId");
        Objects.requireNonNull(read, "read");
        Objects.requireNonNull(decide, "decide");
        if (authorization.requireMember(groupId) instanceof Result.Err<GroupRole, GroupAuthorizationFailure>(
                GroupAuthorizationFailure cause)) {
            return Result.err(new FinancialReadFailure.NotAdmitted(cause));
        }
        // Membership evidence is admitted only for an authenticated caller.
        UUID caller = identity.requireUserId();
        return transactions.executeRead(() -> decide(Objects.requireNonNull(read.apply(caller), "read result"),
                decide));
    }

    private static <T, R> Result<FinancialView<R>, FinancialReadFailure> decide(SnapshotRead<T> observed,
            Function<T, Result<R, FinancialReadFailure>> decide) {
        if (observed.root().requireReady() instanceof Result.Err<FinancialGroup, FinancialGroupFailure>) {
            return Result.err(new FinancialReadFailure.GroupNotReady());
        }
        // A ready root without a resolution means that the bound exceeded its head.
        if (observed.resolved().isEmpty()) {
            return Result.err(new FinancialReadFailure.RevisionAboveHead());
        }
        FinancialView<T> resolved = observed.resolved().get();
        return Objects.requireNonNull(decide.apply(resolved.projection()), "decision")
                .map(projection -> new FinancialView<>(resolved.snapshot(), projection));
    }
}

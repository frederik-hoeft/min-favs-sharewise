package de.hsh.favs.sharewise.groups.internal.application.access;

import de.hsh.favs.sharewise.groups.internal.application.GroupFailure;
import de.hsh.favs.sharewise.groups.internal.application.GroupWriteFailure;
import de.hsh.favs.sharewise.groups.internal.application.MissingCallerProjection;
import de.hsh.favs.sharewise.identity.IdentityContext;
import de.hsh.favs.sharewise.identity.IdentityPort;
import de.hsh.favs.sharewise.identity.IdentityVerificationFailure;
import de.hsh.favs.sharewise.identity.VerifiedIdentity;
import de.hsh.favs.sharewise.shared.infra.transactions.TransactionOutcome;
import de.hsh.favs.sharewise.shared.infra.transactions.Transactions;
import de.hsh.favs.sharewise.shared.result.Result;
import java.util.Objects;
import java.util.UUID;
import java.util.function.Supplier;
import org.springframework.context.annotation.Scope;
import org.springframework.stereotype.Component;

/** Resolves a definite caller-projection miss between independently completed transaction segments. */
@Component
@Scope("operation")
public class UserProjectionReconciler {
    private final Transactions transactions;
    private final IdentityContext identity;
    private final IdentityPort authority;
    private final GroupUserRegistry users;

    public UserProjectionReconciler(Transactions transactions, IdentityContext identity, IdentityPort authority,
            GroupUserRegistry users) {
        this.transactions = Objects.requireNonNull(transactions);
        this.identity = Objects.requireNonNull(identity);
        this.authority = Objects.requireNonNull(authority);
        this.users = Objects.requireNonNull(users);
    }

    /**
     * Runs one replay-safe Group write, reconciling its caller at most once after a confirmed rollback.
     * The callback must not commit independent segments or perform irreversible effects.
     */
    public <T> Result<T, GroupFailure> executeWrite(Supplier<Result<T, GroupWriteFailure>> operation) {
        UUID caller = identity.requireUserId();
        Result<T, GroupWriteFailure> first = transactions.executeWrite(operation);
        return switch (first) {
            case Result.Ok<T, GroupWriteFailure>(T value) -> Result.ok(value);
            case Result.Err<T, GroupWriteFailure>(GroupWriteFailure failure) -> switch (failure) {
                case GroupFailure terminal -> Result.err(terminal);
                case MissingCallerProjection missing -> reconcile(caller, missing, operation);
            };
        };
    }

    private <T> Result<T, GroupFailure> reconcile(UUID caller, MissingCallerProjection missing,
            Supplier<Result<T, GroupWriteFailure>> operation) {
        if (!caller.equals(missing.userId())) {
            throw new IllegalStateException("Missing projection does not reference the current caller");
        }
        UUID session = identity.requireSessionId();
        return switch (authority.verifyCurrent()) {
            case Result.Err<VerifiedIdentity, IdentityVerificationFailure>(IdentityVerificationFailure failure) ->
                Result.err(switch (failure) {
                    case INELIGIBLE -> new GroupFailure.IdentityIneligible();
                    case UNAVAILABLE -> new GroupFailure.IdentityUnavailable();
                });
            case Result.Ok<VerifiedIdentity, IdentityVerificationFailure>(VerifiedIdentity verified) -> {
                if (!caller.equals(verified.userId()) || !session.equals(verified.sessionId())) {
                    throw new IllegalStateException("Authoritative identity does not match the admitted caller/session");
                }
                transactions.execute(() -> {
                    users.provision(verified.userId());
                    return TransactionOutcome.commit(null);
                });
                yield transactions.executeWrite(operation).mapError(failure -> switch (failure) {
                    case GroupFailure terminal -> terminal;
                    case MissingCallerProjection unresolved ->
                        throw new IllegalStateException("Caller projection still missing after reconciliation");
                });
            }
        };
    }
}

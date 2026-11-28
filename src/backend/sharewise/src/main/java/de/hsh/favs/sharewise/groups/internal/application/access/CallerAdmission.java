package de.hsh.favs.sharewise.groups.internal.application.access;

import de.hsh.favs.sharewise.groups.internal.application.GroupWriteFailure;
import de.hsh.favs.sharewise.groups.internal.application.MissingCallerProjection;
import de.hsh.favs.sharewise.groups.internal.application.GroupFailure;
import de.hsh.favs.sharewise.identity.IdentityContext;
import de.hsh.favs.sharewise.shared.result.Result;
import java.util.Objects;
import java.util.UUID;
import org.springframework.context.annotation.Scope;
import org.springframework.stereotype.Component;

/**
 * Transitional local identity precondition for membership-creating writes.
 */
@Component
@Scope("operation")
public class CallerAdmission {

    private final IdentityContext identity;
    private final GroupUserRegistry users;

    CallerAdmission(IdentityContext identity, GroupUserRegistry users) {
        this.identity = Objects.requireNonNull(identity, "identity");
        this.users = Objects.requireNonNull(users, "users");
    }

    /** Resolves the caller against the local registry; must run inside the operation's segment. */
    public Result<AdmittedCaller, GroupFailure> admit() {
        UUID userId = identity.requireUserId();
        if (!users.isKnown(userId)) {
            return Result.err(new GroupFailure.UnknownUser());
        }
        return Result.ok(new AdmittedCaller(userId));
    }

    /** Temporary compatibility mapping until reconciliation is installed. */
    public static GroupFailure terminalFailure(GroupWriteFailure failure) {
        return switch (failure) {
            case GroupFailure terminal -> terminal;
            case MissingCallerProjection missing -> new GroupFailure.UnknownUser();
        };
    }

    /** An authenticated caller registered in {@code groups.users}. */
    public record AdmittedCaller(UUID userId) {
        public AdmittedCaller {
            Objects.requireNonNull(userId, "userId");
        }
    }
}

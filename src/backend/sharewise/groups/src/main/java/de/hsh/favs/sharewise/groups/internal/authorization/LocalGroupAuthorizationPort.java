package de.hsh.favs.sharewise.groups.internal.authorization;

import de.hsh.favs.sharewise.groups.GroupAuthorizationPort;
import de.hsh.favs.sharewise.groups.GroupAuthorizationVerificationFailure;
import de.hsh.favs.sharewise.groups.VerifiedGroupMembership;
import de.hsh.favs.sharewise.shared.result.Result;
import java.util.Objects;
import java.util.UUID;

/** In-process outbound adapter; a remote implementation can replace it without changing callers. */
public final class LocalGroupAuthorizationPort implements GroupAuthorizationPort {
    private final GroupCurrentMembershipVerification verification;

    public LocalGroupAuthorizationPort(GroupCurrentMembershipVerification verification) {
        this.verification = Objects.requireNonNull(verification, "verification");
    }

    @Override
    public Result<VerifiedGroupMembership, GroupAuthorizationVerificationFailure> verifyCurrent(UUID groupId) {
        return verification.verifyAdmittedCaller(groupId);
    }
}

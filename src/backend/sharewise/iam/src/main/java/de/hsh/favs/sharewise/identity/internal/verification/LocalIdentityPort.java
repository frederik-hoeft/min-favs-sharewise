package de.hsh.favs.sharewise.identity.internal.verification;

import de.hsh.favs.sharewise.identity.IdentityPort;
import de.hsh.favs.sharewise.identity.IdentityVerificationFailure;
import de.hsh.favs.sharewise.identity.VerifiedIdentity;
import de.hsh.favs.sharewise.shared.result.Result;
import java.util.Objects;

/** In-process outbound adapter; a remote implementation can replace it without changing callers. */
public final class LocalIdentityPort implements IdentityPort {

    private final IamCurrentIdentityVerification verification;

    public LocalIdentityPort(IamCurrentIdentityVerification verification) {
        this.verification = Objects.requireNonNull(verification, "verification");
    }

    @Override
    public Result<VerifiedIdentity, IdentityVerificationFailure> verifyCurrent() {
        return verification.verifyAdmittedCaller();
    }
}

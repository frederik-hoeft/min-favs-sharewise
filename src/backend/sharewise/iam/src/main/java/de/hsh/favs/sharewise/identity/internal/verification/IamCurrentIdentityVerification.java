package de.hsh.favs.sharewise.identity.internal.verification;

import de.hsh.favs.sharewise.identity.IdentityContext;
import de.hsh.favs.sharewise.identity.IdentityVerificationFailure;
import de.hsh.favs.sharewise.identity.VerifiedIdentity;
import de.hsh.favs.sharewise.shared.result.Result;
import java.util.Objects;

/**
 * Authority-owned current-session decision used by the local port and IAM REST.
 *
 * <p>This is not a topology-selectable consumer port. REST and in-process
 * adapters both derive the subject from the admitted identity.
 */
public final class IamCurrentIdentityVerification {
    private final IdentityContext identity;
    private final IamIdentityVerificationService verifier;

    IamCurrentIdentityVerification(IdentityContext identity, IamIdentityVerificationService verifier) {
        this.identity = Objects.requireNonNull(identity, "identity");
        this.verifier = Objects.requireNonNull(verifier, "verifier");
    }

    public Result<VerifiedIdentity, IdentityVerificationFailure> verifyAdmittedCaller() {
        return verifier.verify(identity.requireUserId(), identity.requireSessionId());
    }
}

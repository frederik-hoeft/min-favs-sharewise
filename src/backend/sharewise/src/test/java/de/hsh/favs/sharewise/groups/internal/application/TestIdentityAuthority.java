package de.hsh.favs.sharewise.groups.internal.application;

import de.hsh.favs.sharewise.identity.IdentityVerificationFailure;
import de.hsh.favs.sharewise.identity.VerifiedIdentity;
import de.hsh.favs.sharewise.shared.result.Result;
import java.time.Instant;
import java.util.UUID;
import java.util.function.BiFunction;

/** Controlled IAM result shared by the resource-locked Group component fixtures. */
final class TestIdentityAuthority {
    private BiFunction<UUID, UUID, Result<VerifiedIdentity, IdentityVerificationFailure>> verification;
    private int calls;

    TestIdentityAuthority() {
        reset();
    }

    void reset() {
        calls = 0;
        verification = (user, session) -> Result.err(IdentityVerificationFailure.INELIGIBLE);
    }

    void allow() {
        verification = (user, session) -> Result.ok(new VerifiedIdentity(user, session, Instant.EPOCH));
    }

    void respond(BiFunction<UUID, UUID, Result<VerifiedIdentity, IdentityVerificationFailure>> response) {
        verification = response;
    }

    int calls() {
        return calls;
    }

    Result<VerifiedIdentity, IdentityVerificationFailure> verify(UUID user, UUID session) {
        calls++;
        return verification.apply(user, session);
    }
}

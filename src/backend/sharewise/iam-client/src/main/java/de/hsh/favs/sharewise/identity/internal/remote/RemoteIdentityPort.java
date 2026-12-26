package de.hsh.favs.sharewise.identity.internal.remote;

import de.hsh.favs.sharewise.identity.IdentityContext;
import de.hsh.favs.sharewise.identity.IdentityPort;
import de.hsh.favs.sharewise.identity.IdentityVerificationFailure;
import de.hsh.favs.sharewise.identity.VerifiedIdentity;
import de.hsh.favs.sharewise.identity.protocol.IamIdentityVerificationProtocol;
import de.hsh.favs.sharewise.identity.protocol.IdentityVerificationRequest;
import de.hsh.favs.sharewise.shared.infra.http.DestinationCall;
import de.hsh.favs.sharewise.shared.infra.http.DestinationCallAuth;
import de.hsh.favs.sharewise.shared.infra.http.DestinationHttpFailure;
import de.hsh.favs.sharewise.shared.infra.http.DestinationId;
import de.hsh.favs.sharewise.shared.infra.http.InterServiceHttpClient;
import de.hsh.favs.sharewise.shared.result.Result;
import java.util.Objects;
import java.util.UUID;

/** Topology adapter: Groups asks IAM over the shared inter-service HTTP facility. */
public final class RemoteIdentityPort implements IdentityPort {
    private final IdentityContext identity;
    private final InterServiceHttpClient http;
    private final DestinationId destination;

    public RemoteIdentityPort(IdentityContext identity, InterServiceHttpClient http, DestinationId destination) {
        this.identity = Objects.requireNonNull(identity, "identity");
        this.http = Objects.requireNonNull(http, "http");
        this.destination = Objects.requireNonNull(destination, "destination");
    }

    @Override
    public Result<VerifiedIdentity, IdentityVerificationFailure> verifyCurrent() {
        UUID userId = identity.requireUserId();
        UUID sessionId = identity.requireSessionId();
        DestinationCall call = DestinationCall.replaySafePost(
                IamIdentityVerificationProtocol.PATH,
                new IdentityVerificationRequest(IamIdentityVerificationProtocol.KIND),
                DestinationCallAuth.DELEGATED);
        return http.execute(destination, call, IamIdentityVerificationContract.INSTANCE)
                .fold(verified -> correlate(userId, sessionId, verified), RemoteIdentityPort::mapFailure);
    }

    private static Result<VerifiedIdentity, IdentityVerificationFailure> correlate(
            UUID userId, UUID sessionId, VerifiedIdentity verified) {
        if (!userId.equals(verified.userId()) || !sessionId.equals(verified.sessionId())) {
            return Result.err(IdentityVerificationFailure.UNAVAILABLE);
        }
        return Result.ok(verified);
    }

    private static Result<VerifiedIdentity, IdentityVerificationFailure> mapFailure(DestinationHttpFailure failure) {
        return switch (failure) {
            case DestinationHttpFailure.Denied ignored -> Result.err(IdentityVerificationFailure.INELIGIBLE);
            case DestinationHttpFailure.Unavailable ignored -> Result.err(IdentityVerificationFailure.UNAVAILABLE);
        };
    }
}

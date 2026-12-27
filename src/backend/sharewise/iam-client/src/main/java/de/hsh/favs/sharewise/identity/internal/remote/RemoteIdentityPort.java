package de.hsh.favs.sharewise.identity.internal.remote;

import de.hsh.favs.sharewise.identity.IdentityContext;
import de.hsh.favs.sharewise.identity.IdentityPort;
import de.hsh.favs.sharewise.identity.IdentityVerificationFailure;
import de.hsh.favs.sharewise.identity.VerifiedIdentity;
import de.hsh.favs.sharewise.identity.protocol.IamIdentityVerificationProtocol;
import de.hsh.favs.sharewise.identity.protocol.IdentityVerificationRequest;
import de.hsh.favs.sharewise.shared.infra.http.InterServiceCall;
import de.hsh.favs.sharewise.shared.infra.http.InterServiceCallAuth;
import de.hsh.favs.sharewise.shared.infra.http.InterServiceHttpFailure;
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
        InterServiceCall call = InterServiceCall.replaySafePost(
                IamIdentityVerificationProtocol.PATH,
                new IdentityVerificationRequest(IamIdentityVerificationProtocol.KIND),
                InterServiceCallAuth.DELEGATED);
        return http.execute(destination, call, new IamIdentityVerificationContract(userId, sessionId))
                .fold(Result::ok, RemoteIdentityPort::mapFailure);
    }

    private static Result<VerifiedIdentity, IdentityVerificationFailure> mapFailure(InterServiceHttpFailure failure) {
        return switch (failure) {
            case InterServiceHttpFailure.Denied ignored -> Result.err(IdentityVerificationFailure.INELIGIBLE);
            case InterServiceHttpFailure.Unavailable unavailable -> {
                if ("transaction_active".equals(unavailable.reason())) {
                    throw new IllegalStateException("IAM identity verification cannot run under an active transaction");
                }
                yield Result.err(IdentityVerificationFailure.UNAVAILABLE);
            }
        };
    }
}

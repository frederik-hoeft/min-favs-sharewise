package de.hsh.favs.sharewise.groups.internal.remote;

import de.hsh.favs.sharewise.groups.GroupAuthorizationPort;
import de.hsh.favs.sharewise.groups.GroupAuthorizationVerificationFailure;
import de.hsh.favs.sharewise.groups.VerifiedGroupMembership;
import de.hsh.favs.sharewise.groups.protocol.GroupMembershipVerificationProtocol;
import de.hsh.favs.sharewise.groups.protocol.GroupMembershipVerificationRequest;
import de.hsh.favs.sharewise.identity.IdentityContext;
import de.hsh.favs.sharewise.shared.infra.http.DestinationCall;
import de.hsh.favs.sharewise.shared.infra.http.DestinationCallAuth;
import de.hsh.favs.sharewise.shared.infra.http.DestinationHttpFailure;
import de.hsh.favs.sharewise.shared.infra.http.DestinationId;
import de.hsh.favs.sharewise.shared.infra.http.InterServiceHttpClient;
import de.hsh.favs.sharewise.shared.result.Result;
import java.util.Objects;
import java.util.UUID;

/** Topology adapter: Finance asks Groups over the shared inter-service HTTP facility. */
public final class RemoteGroupAuthorizationPort implements GroupAuthorizationPort {
    private final IdentityContext identity;
    private final InterServiceHttpClient http;
    private final DestinationId destination;

    public RemoteGroupAuthorizationPort(IdentityContext identity, InterServiceHttpClient http, DestinationId destination) {
        this.identity = Objects.requireNonNull(identity, "identity");
        this.http = Objects.requireNonNull(http, "http");
        this.destination = Objects.requireNonNull(destination, "destination");
    }

    @Override
    public Result<VerifiedGroupMembership, GroupAuthorizationVerificationFailure> verifyCurrent(UUID groupId) {
        UUID userId = identity.requireUserId();
        Objects.requireNonNull(groupId, "groupId");
        DestinationCall call = DestinationCall.replaySafePost(
                GroupMembershipVerificationProtocol.PATH,
                new GroupMembershipVerificationRequest(
                        GroupMembershipVerificationProtocol.KIND, groupId.toString()),
                DestinationCallAuth.DELEGATED);
        return http.execute(destination, call, new GroupMembershipVerificationContract(userId, groupId))
                .fold(Result::ok, RemoteGroupAuthorizationPort::mapFailure);
    }

    private static Result<VerifiedGroupMembership, GroupAuthorizationVerificationFailure> mapFailure(
            DestinationHttpFailure failure) {
        return switch (failure) {
            case DestinationHttpFailure.Denied ignored -> Result.err(GroupAuthorizationVerificationFailure.INELIGIBLE);
            case DestinationHttpFailure.Unavailable unavailable -> {
                if ("transaction_active".equals(unavailable.reason())) {
                    throw new IllegalStateException(
                            "Group membership verification cannot run under an active transaction");
                }
                yield Result.err(GroupAuthorizationVerificationFailure.UNAVAILABLE);
            }
        };
    }
}

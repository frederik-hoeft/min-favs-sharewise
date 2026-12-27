package de.hsh.favs.sharewise.groups.internal.remote;

import de.hsh.favs.sharewise.groups.GroupRole;
import de.hsh.favs.sharewise.groups.VerifiedGroupMembership;
import de.hsh.favs.sharewise.groups.protocol.GroupMembershipVerificationProtocol;
import de.hsh.favs.sharewise.groups.protocol.GroupMembershipVerificationResponse;
import de.hsh.favs.sharewise.shared.infra.http.CompletedHttpResponse;
import de.hsh.favs.sharewise.shared.infra.http.InterServiceHttpFailure;
import de.hsh.favs.sharewise.shared.infra.http.DestinationId;
import de.hsh.favs.sharewise.shared.infra.http.JsonResponseContract;
import de.hsh.favs.sharewise.shared.infra.http.ResponseContract;
import de.hsh.favs.sharewise.shared.result.Result;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/** Parses Group membership success, correlates identity/scope, and recognizes nonmember denial. */
final class GroupMembershipVerificationContract implements ResponseContract<VerifiedGroupMembership> {
    private static final JsonResponseContract<GroupMembershipVerificationResponse> JSON =
            JsonResponseContract.of(GroupMembershipVerificationResponse.class);
    private final UUID expectedUserId;
    private final UUID expectedGroupId;

    GroupMembershipVerificationContract(UUID expectedUserId, UUID expectedGroupId) {
        this.expectedUserId = Objects.requireNonNull(expectedUserId, "expectedUserId");
        this.expectedGroupId = Objects.requireNonNull(expectedGroupId, "expectedGroupId");
    }

    @Override
    public Result<VerifiedGroupMembership, String> readSuccess(CompletedHttpResponse response) {
        return JSON.readSuccess(response).flatMap(parsed -> {
            if (!expectedUserId.equals(parsed.userId()) || !expectedGroupId.equals(parsed.groupId())) {
                return Result.err("http_error");
            }
            GroupRole role;
            try {
                role = GroupRole.valueOf(parsed.role());
            } catch (IllegalArgumentException | NullPointerException invalid) {
                return Result.err("http_error");
            }
            return Result.ok(new VerifiedGroupMembership(
                    parsed.userId(), parsed.groupId(), role, parsed.verifiedAt()));
        });
    }

    @Override
    public Optional<InterServiceHttpFailure.Denied> denial(
            DestinationId destination, int status, Optional<String> problemCode) {
        if (status == 404 && problemCode.filter(GroupMembershipVerificationProtocol.INELIGIBLE_CODE::equals).isPresent()) {
            return Optional.of(InterServiceHttpFailure.denied(
                    destination, status, GroupMembershipVerificationProtocol.INELIGIBLE_CODE));
        }
        return Optional.empty();
    }
}

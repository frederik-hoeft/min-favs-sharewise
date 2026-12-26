package de.hsh.favs.sharewise.identity.internal.remote;

import de.hsh.favs.sharewise.identity.VerifiedIdentity;
import de.hsh.favs.sharewise.identity.protocol.IamIdentityVerificationProtocol;
import de.hsh.favs.sharewise.identity.protocol.IdentityVerificationResponse;
import de.hsh.favs.sharewise.shared.infra.http.DestinationHttpFailure;
import de.hsh.favs.sharewise.shared.infra.http.DestinationId;
import de.hsh.favs.sharewise.shared.infra.http.JsonResponseContract;
import de.hsh.favs.sharewise.shared.infra.http.ResponseContract;
import de.hsh.favs.sharewise.shared.result.Result;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/** Parses IAM verification success, correlates identity, and recognizes ineligible denial. */
final class IamIdentityVerificationContract implements ResponseContract<VerifiedIdentity> {
    private static final JsonResponseContract<IdentityVerificationResponse> JSON =
            JsonResponseContract.of(IdentityVerificationResponse.class);
    private final UUID expectedUserId;
    private final UUID expectedSessionId;

    IamIdentityVerificationContract(UUID expectedUserId, UUID expectedSessionId) {
        this.expectedUserId = Objects.requireNonNull(expectedUserId, "expectedUserId");
        this.expectedSessionId = Objects.requireNonNull(expectedSessionId, "expectedSessionId");
    }

    @Override
    public Result<VerifiedIdentity, String> readSuccess(byte[] body) {
        return JSON.readSuccess(body).flatMap(response -> {
            if (!expectedUserId.equals(response.userId()) || !expectedSessionId.equals(response.sessionId())) {
                return Result.err("http_error");
            }
            return Result.ok(new VerifiedIdentity(response.userId(), response.sessionId(), response.checkedAt()));
        });
    }

    @Override
    public Optional<DestinationHttpFailure.Denied> denial(
            DestinationId destination, int status, Optional<String> problemCode) {
        if (status == 403 && problemCode.filter(IamIdentityVerificationProtocol.INELIGIBLE_CODE::equals).isPresent()) {
            return Optional.of(DestinationHttpFailure.denied(
                    destination, status, IamIdentityVerificationProtocol.INELIGIBLE_CODE));
        }
        return Optional.empty();
    }
}

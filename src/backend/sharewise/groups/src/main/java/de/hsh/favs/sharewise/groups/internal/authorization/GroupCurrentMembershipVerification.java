package de.hsh.favs.sharewise.groups.internal.authorization;

import de.hsh.favs.sharewise.groups.GroupAuthorizationVerificationFailure;
import de.hsh.favs.sharewise.groups.VerifiedGroupMembership;
import de.hsh.favs.sharewise.groups.internal.application.GroupFailure;
import de.hsh.favs.sharewise.groups.internal.application.membership.GroupAccess;
import de.hsh.favs.sharewise.groups.internal.application.membership.GroupMembershipLookupUnavailable;
import de.hsh.favs.sharewise.identity.IdentityContext;
import de.hsh.favs.sharewise.shared.infra.transactions.TransactionOutcome;
import de.hsh.favs.sharewise.shared.infra.transactions.Transactions;
import de.hsh.favs.sharewise.shared.result.Result;
import java.time.Clock;
import java.util.Objects;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.context.annotation.Scope;
import org.springframework.stereotype.Component;

/**
 * Authority-owned current-membership decision used by the local port, REST and attestation issuance.
 *
 * <p>This is not a topology-selectable consumer port.
 */
@Component
@Scope("operation")
public final class GroupCurrentMembershipVerification {
    private static final Logger LOG = LoggerFactory.getLogger(GroupCurrentMembershipVerification.class);
    private final IdentityContext identity;
    private final GroupAccess access;
    private final Transactions transactions;
    private final Clock clock;

    GroupCurrentMembershipVerification(IdentityContext identity, GroupAccess access, Transactions transactions,
            @Qualifier("groupAuthorizationClock") Clock clock) {
        this.identity = Objects.requireNonNull(identity, "identity");
        this.access = Objects.requireNonNull(access, "access");
        this.transactions = Objects.requireNonNull(transactions, "transactions");
        this.clock = Objects.requireNonNull(clock, "clock");
    }

    public Result<VerifiedGroupMembership, GroupAuthorizationVerificationFailure> verifyAdmittedCaller(UUID groupId) {
        UUID userId = identity.requireUserId();
        Objects.requireNonNull(groupId, "groupId");
        return transactions.execute(() -> {
            try {
                return TransactionOutcome.abstain(access.lockForMember(groupId, userId)
                    .map(current -> new VerifiedGroupMembership(userId, groupId, current.caller().role(), clock.instant()))
                    .mapError(GroupCurrentMembershipVerification::failure));
            } catch (GroupMembershipLookupUnavailable outage) {
                LOG.warn("Group membership lookup unavailable");
                return TransactionOutcome.abstain(Result.err(GroupAuthorizationVerificationFailure.UNAVAILABLE));
            }
        });
    }

    private static GroupAuthorizationVerificationFailure failure(GroupFailure failure) {
        return switch (failure) {
            case GroupFailure.GroupNotFound ignored -> GroupAuthorizationVerificationFailure.INELIGIBLE;
            default -> throw new IllegalStateException("Unexpected authoritative membership outcome");
        };
    }
}

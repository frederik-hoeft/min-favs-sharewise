package de.hsh.favs.sharewise.finance.internal.testing;

import de.hsh.favs.sharewise.groups.GroupAuthorizationContext;
import de.hsh.favs.sharewise.groups.GroupAuthorizationFailure;
import de.hsh.favs.sharewise.groups.GroupRole;
import de.hsh.favs.sharewise.identity.IdentityContext;
import de.hsh.favs.sharewise.shared.infra.claims.CredentialRequirement;
import de.hsh.favs.sharewise.shared.result.Result;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/**
 * The caller of one unit-tested Finance operation and the Group evidence admitted for them,
 * interpreted like the production authorization context: evidence exists only for an authenticated
 * caller. Finance operations require membership only, so administrator checks fail the test.
 */
public record TestCaller(Optional<UUID> userId, Map<UUID, GroupRole> roles) {

    public TestCaller {
        Objects.requireNonNull(userId, "userId");
        roles = Map.copyOf(roles);
    }

    public static TestCaller member(UUID userId, UUID groupId) {
        return new TestCaller(Optional.of(userId), Map.of(groupId, GroupRole.MEMBER));
    }

    public static TestCaller withoutEvidence(UUID userId) {
        return new TestCaller(Optional.of(userId), Map.of());
    }

    public static TestCaller anonymous() {
        return new TestCaller(Optional.empty(), Map.of());
    }

    /** The requirement the unit tests expect in a challenge for the group. */
    public static CredentialRequirement requirement(UUID groupId) {
        return new CredentialRequirement("groups", "membership", groupId.toString());
    }

    public IdentityContext identity() {
        return new IdentityContext() {
            @Override
            public Optional<UUID> userId() {
                return userId;
            }

            @Override
            public Optional<UUID> sessionId() {
                return userId;
            }
        };
    }

    public GroupAuthorizationContext authorization() {
        return new GroupAuthorizationContext() {
            @Override
            public Optional<GroupRole> role(UUID groupId) {
                return userId.isPresent() ? Optional.ofNullable(roles.get(groupId)) : Optional.empty();
            }

            @Override
            public Result<GroupRole, GroupAuthorizationFailure> requireMember(UUID groupId) {
                if (userId.isEmpty()) {
                    return Result.err(new GroupAuthorizationFailure.Unauthenticated());
                }
                return role(groupId).<Result<GroupRole, GroupAuthorizationFailure>>map(Result::ok)
                        .orElseGet(() -> Result.err(new GroupAuthorizationFailure.AttestationRequired(
                                requirement(groupId))));
            }

            @Override
            public Result<GroupRole, GroupAuthorizationFailure> requireAdministrator(UUID groupId) {
                throw new AssertionError("Finance operations require membership only");
            }
        };
    }
}

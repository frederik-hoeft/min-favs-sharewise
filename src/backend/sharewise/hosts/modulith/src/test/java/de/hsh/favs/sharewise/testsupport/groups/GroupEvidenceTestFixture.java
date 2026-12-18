package de.hsh.favs.sharewise.testsupport.groups;

import de.hsh.favs.sharewise.groups.GroupRole;
import de.hsh.favs.sharewise.shared.infra.claims.CredentialRequirement;
import java.lang.ScopedValue;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.function.Supplier;

/**
 * Lexically scoped, test-only Group membership evidence for {@link GroupEvidenceTestConfiguration}.
 *
 * <p>Bind evidence around {@code OperationDispatcher.dispatch(...)}, together with an identity from
 * {@code IdentityTestFixture}; the operation-scoped bean captures a snapshot when first resolved.
 * Unbound operations have no evidence. Tests of the real attestation protocol use real credentials
 * over HTTP instead.
 */
public final class GroupEvidenceTestFixture {

    private static final ScopedValue<Map<UUID, GroupRole>> CURRENT = ScopedValue.newInstance();

    private GroupEvidenceTestFixture() {
    }

    /** Executes the action with admitted evidence of the given role in one group. */
    public static <T> T withRole(UUID groupId, GroupRole role, Supplier<T> action) {
        return withEvidence(Map.of(Objects.requireNonNull(groupId, "groupId"), Objects.requireNonNull(role, "role")),
                action);
    }

    /** Executes the action with admitted evidence of a plain membership in one group. */
    public static <T> T withMembership(UUID groupId, Supplier<T> action) {
        return withRole(groupId, GroupRole.MEMBER, action);
    }

    /** Executes the action with exactly the given admitted evidence, which may be empty. */
    public static <T> T withEvidence(Map<UUID, GroupRole> roles, Supplier<T> action) {
        Objects.requireNonNull(action, "action");
        return ScopedValue.where(CURRENT, Map.copyOf(roles)).call(action::get);
    }

    /** The requirement that the test context reports for missing evidence of the group. */
    public static CredentialRequirement requirement(UUID groupId) {
        return new CredentialRequirement("groups", "membership", Objects.requireNonNull(groupId, "groupId").toString());
    }

    static Map<UUID, GroupRole> current() {
        return CURRENT.isBound() ? CURRENT.get() : Map.of();
    }
}

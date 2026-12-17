package de.hsh.favs.sharewise.testsupport.groups;

import de.hsh.favs.sharewise.groups.GroupAuthorizationContext;
import de.hsh.favs.sharewise.groups.GroupAuthorizationFailure;
import de.hsh.favs.sharewise.groups.GroupRole;
import de.hsh.favs.sharewise.identity.IdentityContext;
import de.hsh.favs.sharewise.shared.result.Result;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.context.annotation.Scope;

/**
 * Explicitly imported test-only wiring; never discovered in production component scans.
 *
 * <p>The fixture evidence is {@link Primary}, so a service-level E2E test that imports this
 * configuration together with {@code IdentityTestConfiguration} admits callers through
 * {@link GroupEvidenceTestFixture} instead of verified attestations. As in production, evidence
 * counts only for an authenticated caller. HTTP tests that exercise the real ingress and attestation
 * protocol must not import it.
 */
@TestConfiguration(proxyBeanMethods = false)
public class GroupEvidenceTestConfiguration {

    @Bean
    @Primary
    @Scope("operation")
    GroupAuthorizationContext groupAuthorizationContext(IdentityContext identity) {
        Map<UUID, GroupRole> roles = identity.isAuthenticated() ? GroupEvidenceTestFixture.current() : Map.of();
        return new GroupAuthorizationContext() {
            @Override
            public Optional<GroupRole> role(UUID groupId) {
                return Optional.ofNullable(roles.get(Objects.requireNonNull(groupId, "groupId")));
            }

            @Override
            public Result<GroupRole, GroupAuthorizationFailure> requireMember(UUID groupId) {
                if (!identity.isAuthenticated()) {
                    return Result.err(new GroupAuthorizationFailure.Unauthenticated());
                }
                return role(groupId).<Result<GroupRole, GroupAuthorizationFailure>>map(Result::ok)
                        .orElseGet(() -> Result.err(new GroupAuthorizationFailure.AttestationRequired(
                                GroupEvidenceTestFixture.requirement(groupId))));
            }

            @Override
            public Result<GroupRole, GroupAuthorizationFailure> requireAdministrator(UUID groupId) {
                return requireMember(groupId).flatMap(role -> role.isAdministrator() ? Result.ok(role)
                        : Result.err(new GroupAuthorizationFailure.InsufficientPermissions(groupId)));
            }
        };
    }
}

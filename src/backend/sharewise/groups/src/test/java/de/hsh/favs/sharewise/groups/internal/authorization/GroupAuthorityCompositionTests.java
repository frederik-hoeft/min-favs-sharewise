package de.hsh.favs.sharewise.groups.internal.authorization;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import de.hsh.favs.sharewise.groups.GroupAuthorizationPort;
import de.hsh.favs.sharewise.groups.composition.GroupAuthorityConfiguration;
import de.hsh.favs.sharewise.groups.composition.GroupLocalAuthorizationPortConfiguration;
import de.hsh.favs.sharewise.groups.internal.application.group.GroupCreationService;
import de.hsh.favs.sharewise.identity.IdentityPort;
import de.hsh.favs.sharewise.identity.IdentityVerificationFailure;
import de.hsh.favs.sharewise.identity.composition.IamClientConfiguration;
import de.hsh.favs.sharewise.shared.composition.SharedInfrastructureConfiguration;
import de.hsh.favs.sharewise.shared.infra.di.OperationDispatcher;
import de.hsh.favs.sharewise.shared.result.Result;
import de.hsh.favs.sharewise.testsupport.configuration.RestrictedCompositionFixture;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.context.runner.WebApplicationContextRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Scope;

class GroupAuthorityCompositionTests {
    @TempDir Path directory;

    @Test
    void groupHostSelectsGroupAuthorityAndExplicitIamSubstitute() throws Exception {
        List<String> properties = new ArrayList<>(RestrictedCompositionFixture.trust(directory,
            "sharewise.iam.auth", "https://iam.example.test", false));
        properties.addAll(RestrictedCompositionFixture.trust(directory, "sharewise.groups.attestation",
            "https://groups.example.test", true));
        properties.add("sharewise.groups.attestation.trusted-primary-issuer=https://iam.example.test");
        new WebApplicationContextRunner().withInitializer(RestrictedCompositionFixture::excludeTestComponents)
            .withUserConfiguration(SharedInfrastructureConfiguration.class,
                IamClientConfiguration.class, GroupAuthorityConfiguration.class,
                GroupLocalAuthorizationPortConfiguration.class, RestrictedCompositionFixture.class,
                RemotePortFixture.class)
            .withPropertyValues(properties.toArray(String[]::new)).run(context -> {
                assertNull(context.getStartupFailure());
                assertThrows(ClassNotFoundException.class, () -> Class.forName(
                    "de.hsh.favs.sharewise.identity.composition.IamAuthorityConfiguration"));
                assertThrows(ClassNotFoundException.class, () -> Class.forName(
                    "de.hsh.favs.sharewise.finance.composition.FinanceConfiguration"));
                assertEquals(Set.of("POST /api/groups/v1/groups", "GET /api/groups/v1/groups",
                    "GET /api/groups/v1/groups/{groupId}", "PUT /api/groups/v1/groups/{groupId}",
                    "GET /api/groups/v1/groups/{groupId}/workspace",
                    "PUT /api/groups/v1/groups/{groupId}/members/{membershipId}/role",
                    "DELETE /api/groups/v1/groups/{groupId}/members/{membershipId}",
                    "GET /api/groups/v1/groups/{groupId}/invitations",
                    "POST /api/groups/v1/groups/{groupId}/invitations",
                    "DELETE /api/groups/v1/groups/{groupId}/invitations/{invitationId}",
                    "POST /api/groups/v1/invitations/preview", "POST /api/groups/v1/invitations/redeem",
                    "POST /api/groups/v1/domain-principal/attestations",
                    "POST /api/groups/v1/domain-principal/verify"), RestrictedCompositionFixture.routes(context));
                assertEquals(Set.of("JooqGroupUserRegistry", "JooqGroupReads", "JooqGroupMutations",
                    "JooqGroupInvitations", "JooqGroupMemberships", "JooqGroupCreation"),
                    RestrictedCompositionFixture.repositories(context));
                assertTrue(context.containsBean("iamUserEventListener"));
                assertTrue(context.getBean(GroupAttestationSigning.class).codec().isPresent());
                assertEquals(1, context.getBeanNamesForType(GroupAuthorizationPort.class).length);
                OperationDispatcher dispatcher = context.getBean(OperationDispatcher.class);
                assertEquals("LocalGroupAuthorizationPort", dispatcher.dispatch(GroupAuthorizationPort.class,
                    port -> port.getClass().getSimpleName()));
                assertEquals(List.of("unavailableIamAuthority"), List.of(context.getBeanNamesForType(IdentityPort.class)));
                assertEquals(Result.err(IdentityVerificationFailure.UNAVAILABLE),
                    dispatcher.dispatch(IdentityPort.class, IdentityPort::verifyCurrent));
                assertEquals("GroupCreationService", dispatcher.dispatch(GroupCreationService.class,
                    service -> service.getClass().getSimpleName()));
            });
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class RemotePortFixture {
        @Bean @Scope("operation")
        IdentityPort unavailableIamAuthority() { return () -> Result.err(IdentityVerificationFailure.UNAVAILABLE); }
    }
}

package de.hsh.favs.sharewise;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import de.hsh.favs.sharewise.groups.GroupAuthorizationPort;
import de.hsh.favs.sharewise.identity.IdentityPort;
import de.hsh.favs.sharewise.shared.infra.di.OperationDispatcher;
import de.hsh.favs.sharewise.testsupport.configuration.RestrictedCompositionFixture;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.test.context.runner.WebApplicationContextRunner;
import org.springframework.security.web.SecurityFilterChain;

class ModulithCompositionTests {
    @TempDir Path directory;

    @Test
    void actualHostCompositionSelectsAllContextsAndExactlyTheLocalAuthorityPorts() throws Exception {
        List<String> properties = new ArrayList<>(RestrictedCompositionFixture.trust(directory,
            "sharewise.iam.auth", "https://iam.example.test", true));
        properties.addAll(RestrictedCompositionFixture.trust(directory, "sharewise.groups.attestation",
            "https://groups.example.test", true));
        properties.add("sharewise.groups.attestation.trusted-primary-issuer=https://iam.example.test");
        // Exercise the real host's imports and scanning; database/server auto-configuration is a separate suite.
        properties.add("spring.boot.enableautoconfiguration=false");
        new WebApplicationContextRunner().withInitializer(RestrictedCompositionFixture::excludeTestComponents)
            .withUserConfiguration(ShareWiseApplication.class,
                RestrictedCompositionFixture.class).withPropertyValues(properties.toArray(String[]::new))
            .run(context -> {
                assertNull(context.getStartupFailure());
                Set<String> routes = RestrictedCompositionFixture.routes(context);
                assertEquals(44, routes.size());
                assertTrue(routes.containsAll(Set.of("GET /api/system/v1/health", "POST /api/iam/v1/auth/login",
                    "POST /api/iam/v1/domain-principal/verify",
                    "POST /api/groups/v1/domain-principal/attestations",
                    "POST /api/groups/v1/domain-principal/verify",
                    "POST /api/finance/v1/groups/{groupId}/transitions",
                    "POST /api/finance/v1/groups/{groupId}/internal/events/group-created",
                    "POST /api/finance/v1/groups/{groupId}/internal/events/member-added",
                    "POST /api/finance/v1/groups/{groupId}/internal/events/member-removed")));
                assertEquals(20, RestrictedCompositionFixture.repositories(context).size());
                assertTrue(context.containsBean("iamUserEventListener"));
                assertTrue(context.containsBean("groupEventListener"));
                assertEquals(2, context.getBeanNamesForType(SecurityFilterChain.class).length);
                assertEquals(1, context.getBeanNamesForType(IdentityPort.class).length);
                assertEquals(1, context.getBeanNamesForType(GroupAuthorizationPort.class).length);
                OperationDispatcher dispatcher = context.getBean(OperationDispatcher.class);
                assertEquals("LocalIdentityPort", dispatcher.dispatch(IdentityPort.class,
                    port -> port.getClass().getSimpleName()));
                assertEquals("LocalGroupAuthorizationPort", dispatcher.dispatch(GroupAuthorizationPort.class,
                    port -> port.getClass().getSimpleName()));
            });
    }
}

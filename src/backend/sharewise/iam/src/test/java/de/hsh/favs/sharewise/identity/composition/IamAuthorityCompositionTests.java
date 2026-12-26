package de.hsh.favs.sharewise.identity.composition;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import de.hsh.favs.sharewise.identity.IdentityPort;
import de.hsh.favs.sharewise.identity.internal.auth.token.AccessTokenIssuer;
import de.hsh.favs.sharewise.identity.internal.auth.token.IssuedAccessToken;
import de.hsh.favs.sharewise.identity.transport.IamCredentialEntrySecurityContribution;
import de.hsh.favs.sharewise.shared.composition.SharedInfrastructureConfiguration;
import de.hsh.favs.sharewise.shared.infra.di.OperationDispatcher;
import de.hsh.favs.sharewise.shared.infra.security.JwtCredentialCodec;
import de.hsh.favs.sharewise.testsupport.configuration.RestrictedCompositionFixture;
import java.nio.file.Path;
import java.time.Instant;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.test.context.runner.WebApplicationContextRunner;

class IamAuthorityCompositionTests {
    @TempDir Path directory;

    @Test
    void iamHostSelectsTheLocalIdentityPortOnlyWhenTheHostImportsIt() throws Exception {
        new WebApplicationContextRunner().withInitializer(RestrictedCompositionFixture::excludeTestComponents)
            .withUserConfiguration(SharedInfrastructureConfiguration.class,
                IamAuthorityConfiguration.class, IamLocalIdentityPortConfiguration.class,
                RestrictedCompositionFixture.class)
            .withPropertyValues(RestrictedCompositionFixture.trust(directory, "sharewise.iam.auth",
                "https://iam.example.test", true).toArray(String[]::new))
            .run(context -> {
                assertNull(context.getStartupFailure());
                assertEquals(1, context.getBeanNamesForType(IdentityPort.class).length);
                assertTrue(context.getBean(OperationDispatcher.class).dispatch(IdentityPort.class,
                    port -> port.getClass().getSimpleName()).equals("LocalIdentityPort"));
            });
    }

    @Test
    void iamHostSelectsOnlyItsOwnAuthorityAndPersistence() throws Exception {
        new WebApplicationContextRunner().withInitializer(RestrictedCompositionFixture::excludeTestComponents)
            .withUserConfiguration(SharedInfrastructureConfiguration.class,
                IamAuthorityConfiguration.class, RestrictedCompositionFixture.class)
            .withPropertyValues(RestrictedCompositionFixture.trust(directory, "sharewise.iam.auth",
                "https://iam.example.test", true).toArray(String[]::new))
            .run(context -> {
                assertNull(context.getStartupFailure());
                assertThrows(ClassNotFoundException.class, () -> Class.forName(
                    "de.hsh.favs.sharewise.groups.composition.GroupAuthorityConfiguration"));
                assertThrows(ClassNotFoundException.class, () -> Class.forName(
                    "de.hsh.favs.sharewise.finance.composition.FinanceConfiguration"));
                assertEquals(Set.of("GET /api/iam/v1/account", "PATCH /api/iam/v1/account",
                    "GET /api/iam/v1/auth/csrf", "POST /api/iam/v1/auth/register", "POST /api/iam/v1/auth/login",
                    "POST /api/iam/v1/auth/refresh", "POST /api/iam/v1/auth/logout",
                    "POST /api/iam/v1/auth/password", "POST /api/iam/v1/profiles/lookup",
                    "POST /api/iam/v1/domain-principal/verify"),
                    RestrictedCompositionFixture.routes(context));
                assertEquals(Set.of("JooqAccountStore", "JooqIdentityEligibilityQuery", "JooqSessionLifecycleStore",
                    "JooqAccountProfileStore", "JooqSessionStore", "JooqRefreshTokenStore"),
                    RestrictedCompositionFixture.repositories(context));
                assertEquals(0, context.getBeanNamesForType(IdentityPort.class).length);
                assertEquals(1, context.getBeanNamesForType(IamCredentialEntrySecurityContribution.class).length);
                UUID user = UUID.randomUUID();
                Instant now = Instant.now();
                IssuedAccessToken token = context.getBean(AccessTokenIssuer.class).issue(user, UUID.randomUUID(),
                    now, now.plusSeconds(60));
                assertEquals(user, context.getBean("iamPrimaryJwtCredentialCodec", JwtCredentialCodec.class)
                    .verify(token.value()).userId());
            });
    }
}

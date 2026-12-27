package de.hsh.favs.sharewise.identity.internal;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

import de.hsh.favs.sharewise.identity.IdentityPort;
import de.hsh.favs.sharewise.identity.composition.IamClientConfiguration;
import de.hsh.favs.sharewise.identity.composition.IamRemoteIdentityPortConfiguration;
import de.hsh.favs.sharewise.identity.protocol.IamIdentityVerificationProtocol;
import de.hsh.favs.sharewise.shared.infra.claims.internal.AuthorizationConfiguration;
import de.hsh.favs.sharewise.shared.infra.di.OperationDispatcher;
import de.hsh.favs.sharewise.shared.infra.http.InterServiceCall;
import de.hsh.favs.sharewise.shared.infra.http.InterServiceHttpFailure;
import de.hsh.favs.sharewise.shared.infra.http.DestinationId;
import de.hsh.favs.sharewise.shared.infra.http.InterServiceHttpClient;
import de.hsh.favs.sharewise.shared.infra.http.ResponseContract;
import de.hsh.favs.sharewise.shared.infra.web.HttpProblemWriter;
import de.hsh.favs.sharewise.shared.result.Result;
import de.hsh.favs.sharewise.testsupport.configuration.OperationScopeTestComponents;
import de.hsh.favs.sharewise.testsupport.security.CredentialCertificates;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Bean;
import tools.jackson.databind.json.JsonMapper;

class IamRemoteIdentityCompositionTests {
    private static final String ISSUER = "https://iam.example.test";

    @TempDir Path directory;

    @Test
    void remotePortIsSelectedWithoutIamAuthority() throws Exception {
        FixtureKeys keys = keys();
        Path anchor = CredentialCertificates.writePem(directory, "iam-ca.pem", keys.ca.pem());
        new ApplicationContextRunner()
            .withUserConfiguration(IamClientConfiguration.class, IamRemoteIdentityPortConfiguration.class,
                OperationScopeTestComponents.class, AuthorizationConfiguration.class, Fixture.class)
            .withPropertyValues("sharewise.iam.auth.enabled=true", "sharewise.iam.auth.issuer=" + ISSUER,
                "sharewise.iam.auth.audience=sw-api-v1", "sharewise.iam.auth.trust-anchor-file=" + anchor)
            .run(context -> {
                assertNull(context.getStartupFailure());
                assertThrows(ClassNotFoundException.class, () -> Class.forName(
                    "de.hsh.favs.sharewise.identity.internal.auth.RegistrationService"));
                assertEquals(1, context.getBeanNamesForType(IdentityPort.class).length);
                assertEquals("RemoteIdentityPort", context.getBean(OperationDispatcher.class)
                    .dispatch(IdentityPort.class, port -> port.getClass().getSimpleName()));
            });
    }

    @Test
    void remotePortFailsWhenTheHostHttpClientIsMissing() throws Exception {
        FixtureKeys keys = keys();
        Path anchor = CredentialCertificates.writePem(directory, "iam-ca.pem", keys.ca.pem());
        new ApplicationContextRunner()
            .withUserConfiguration(IamClientConfiguration.class, IamRemoteIdentityPortConfiguration.class,
                OperationScopeTestComponents.class, AuthorizationConfiguration.class, Problems.class)
            .withPropertyValues("sharewise.iam.auth.enabled=true", "sharewise.iam.auth.issuer=" + ISSUER,
                "sharewise.iam.auth.audience=sw-api-v1", "sharewise.iam.auth.trust-anchor-file=" + anchor)
            .run(context -> assertNotNull(context.getStartupFailure()));
    }

    private static FixtureKeys keys() {
        Instant notBefore = Instant.now().minus(Duration.ofDays(1));
        Instant notAfter = Instant.now().plus(Duration.ofDays(7));
        CredentialCertificates.Authority ca = CredentialCertificates.credentialCa(notBefore, notAfter);
        CredentialCertificates.Issued issued = CredentialCertificates.issue(ca,
                CredentialCertificates.iamSigner("iam-main"), notBefore, notAfter);
        return new FixtureKeys(ca, issued);
    }

    private record FixtureKeys(CredentialCertificates.Authority ca, CredentialCertificates.Issued issued) {
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class Problems {
        @Bean
        HttpProblemWriter problems() {
            return new HttpProblemWriter(JsonMapper.builder().build());
        }
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class Fixture {
        @Bean
        HttpProblemWriter problems() {
            return new HttpProblemWriter(JsonMapper.builder().build());
        }

        @Bean
        InterServiceHttpClient interServiceHttpClient() {
            return new InterServiceHttpClient() {
                @Override
                public <T> Result<T, InterServiceHttpFailure> execute(
                        DestinationId destination, InterServiceCall call, Class<T> type) {
                    throw new UnsupportedOperationException();
                }

                @Override
                public <T> Result<T, InterServiceHttpFailure> execute(
                        DestinationId destination, InterServiceCall call, ResponseContract<T> contract) {
                    throw new UnsupportedOperationException();
                }

                @Override
                public void requireDestination(DestinationId destination) {
                    if (!IamIdentityVerificationProtocol.DESTINATION.equals(destination)) {
                        throw new IllegalStateException("Unknown HTTP destination: " + destination.name());
                    }
                }

                @Override
                public void close() {
                }
            };
        }
    }
}

package de.hsh.favs.sharewise.identity.internal;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import de.hsh.favs.sharewise.identity.IdentityPort;
import de.hsh.favs.sharewise.identity.composition.IamClientConfiguration;
import de.hsh.favs.sharewise.identity.composition.IamRemoteIdentityPortConfiguration;
import de.hsh.favs.sharewise.identity.protocol.IamIdentityVerificationProtocol;
import de.hsh.favs.sharewise.shared.infra.claims.internal.AuthorizationConfiguration;
import de.hsh.favs.sharewise.shared.infra.di.OperationDispatcher;
import de.hsh.favs.sharewise.shared.infra.http.InterServiceCall;
import de.hsh.favs.sharewise.shared.infra.http.InterServiceClient;
import de.hsh.favs.sharewise.shared.infra.http.InterServiceClientName;
import de.hsh.favs.sharewise.shared.infra.http.InterServiceHttpFailure;
import de.hsh.favs.sharewise.shared.infra.http.DestinationId;
import de.hsh.favs.sharewise.shared.infra.http.InterServiceHttpClient;
import de.hsh.favs.sharewise.shared.infra.http.ResponseContract;
import de.hsh.favs.sharewise.shared.infra.web.HttpProblemWriter;
import de.hsh.favs.sharewise.shared.result.Result;
import de.hsh.favs.sharewise.testsupport.configuration.OperationScopeTestComponents;
import de.hsh.favs.sharewise.testsupport.security.CredentialCertificates;
import java.lang.reflect.Field;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.concurrent.atomic.AtomicInteger;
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

    @Test
    void remotePortBindsTheAuthorityClientWhenADeliveryClientIsAlsoPresent() throws Exception {
        FixtureKeys keys = keys();
        Path anchor = CredentialCertificates.writePem(directory, "iam-ca.pem", keys.ca.pem());
        new ApplicationContextRunner()
            .withUserConfiguration(IamClientConfiguration.class, IamRemoteIdentityPortConfiguration.class,
                OperationScopeTestComponents.class, AuthorizationConfiguration.class, TwoClients.class)
            .withPropertyValues("sharewise.iam.auth.enabled=true", "sharewise.iam.auth.issuer=" + ISSUER,
                "sharewise.iam.auth.audience=sw-api-v1", "sharewise.iam.auth.trust-anchor-file=" + anchor)
            .run(context -> {
                assertNull(context.getStartupFailure());
                RecordingClient authority = context.getBean("authorityHttpClient", RecordingClient.class);
                RecordingClient delivery = context.getBean("deliveryHttpClient", RecordingClient.class);
                IdentityPort port = context.getBean(OperationDispatcher.class)
                    .dispatch(IdentityPort.class, value -> value);
                assertEquals("RemoteIdentityPort", port.getClass().getSimpleName());
                assertEquals("authority", injectedHttp(port).name());
                assertEquals(1, authority.requires());
                assertEquals(0, delivery.requires());
            });
    }

    @Test
    void remotePortFailsWhenOnlyADeliveryClientIsPresent() throws Exception {
        FixtureKeys keys = keys();
        Path anchor = CredentialCertificates.writePem(directory, "iam-ca.pem", keys.ca.pem());
        new ApplicationContextRunner()
            .withUserConfiguration(IamClientConfiguration.class, IamRemoteIdentityPortConfiguration.class,
                OperationScopeTestComponents.class, AuthorizationConfiguration.class, DeliveryOnly.class)
            .withPropertyValues("sharewise.iam.auth.enabled=true", "sharewise.iam.auth.issuer=" + ISSUER,
                "sharewise.iam.auth.audience=sw-api-v1", "sharewise.iam.auth.trust-anchor-file=" + anchor)
            .run(context -> {
                Throwable failure = context.getStartupFailure();
                assertNotNull(failure);
                assertTrue(startupMessage(failure).contains("InterServiceClient(\"authority\")"));
            });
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
        @InterServiceClient(InterServiceClientName.AUTHORITY)
        InterServiceHttpClient interServiceHttpClient() {
            return new RecordingClient("authority", IamIdentityVerificationProtocol.DESTINATION);
        }
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class TwoClients {
        @Bean
        HttpProblemWriter problems() {
            return new HttpProblemWriter(JsonMapper.builder().build());
        }

        @Bean
        @InterServiceClient(InterServiceClientName.AUTHORITY)
        RecordingClient authorityHttpClient() {
            return new RecordingClient("authority", IamIdentityVerificationProtocol.DESTINATION);
        }

        @Bean
        @InterServiceClient("delivery")
        RecordingClient deliveryHttpClient() {
            return new RecordingClient("delivery", IamIdentityVerificationProtocol.DESTINATION);
        }
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class DeliveryOnly {
        @Bean
        HttpProblemWriter problems() {
            return new HttpProblemWriter(JsonMapper.builder().build());
        }

        @Bean
        @InterServiceClient("delivery")
        InterServiceHttpClient deliveryHttpClient() {
            return new RecordingClient("delivery", IamIdentityVerificationProtocol.DESTINATION);
        }
    }

    private static RecordingClient injectedHttp(IdentityPort port) {
        try {
            Field field = port.getClass().getDeclaredField("http");
            field.setAccessible(true);
            return (RecordingClient) field.get(port);
        } catch (ReflectiveOperationException exception) {
            throw new AssertionError(exception);
        }
    }

    private static String startupMessage(Throwable failure) {
        StringBuilder text = new StringBuilder();
        Throwable current = failure;
        while (current != null) {
            if (current.getMessage() != null) {
                text.append(current.getMessage());
            }
            current = current.getCause();
        }
        return text.toString();
    }

    static final class RecordingClient implements InterServiceHttpClient {
        private final String name;
        private final DestinationId expected;
        private final AtomicInteger requires = new AtomicInteger();

        RecordingClient(String name, DestinationId expected) {
            this.name = name;
            this.expected = expected;
        }

        String name() {
            return name;
        }

        int requires() {
            return requires.get();
        }

        @Override
        public <T> Result<T, InterServiceHttpFailure> execute(
                DestinationId destination, InterServiceCall call, Class<T> type) {
            throw new UnsupportedOperationException(name);
        }

        @Override
        public <T> Result<T, InterServiceHttpFailure> execute(
                DestinationId destination, InterServiceCall call, ResponseContract<T> contract) {
            throw new UnsupportedOperationException(name);
        }

        @Override
        public void requireDestination(DestinationId destination) {
            requires.incrementAndGet();
            if (!expected.equals(destination)) {
                throw new IllegalStateException("Unknown HTTP destination: " + destination.name());
            }
        }

        @Override
        public void close() {
        }
    }
}

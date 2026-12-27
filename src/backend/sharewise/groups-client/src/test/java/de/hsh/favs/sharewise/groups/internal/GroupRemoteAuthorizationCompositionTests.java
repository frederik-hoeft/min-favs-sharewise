package de.hsh.favs.sharewise.groups.internal;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

import de.hsh.favs.sharewise.groups.GroupAuthorizationPort;
import de.hsh.favs.sharewise.groups.composition.GroupClientConfiguration;
import de.hsh.favs.sharewise.groups.composition.GroupRemoteAuthorizationPortConfiguration;
import de.hsh.favs.sharewise.groups.protocol.GroupMembershipVerificationProtocol;
import de.hsh.favs.sharewise.identity.composition.IamClientConfiguration;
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

class GroupRemoteAuthorizationCompositionTests {
    private static final String IAM = "https://iam.example.test";
    private static final String GROUPS = "https://groups.example.test";

    @TempDir Path directory;

    @Test
    void remotePortIsSelectedWithoutGroupsAuthority() throws Exception {
        FixtureKeys keys = keys();
        Path iamAnchor = CredentialCertificates.writePem(directory, "iam-ca.pem", keys.ca.pem());
        Path groupsAnchor = CredentialCertificates.writePem(directory, "groups-ca.pem", keys.ca.pem());
        new ApplicationContextRunner()
            .withUserConfiguration(IamClientConfiguration.class, GroupClientConfiguration.class,
                GroupRemoteAuthorizationPortConfiguration.class, OperationScopeTestComponents.class,
                AuthorizationConfiguration.class, Fixture.class)
            .withPropertyValues("sharewise.iam.auth.enabled=true", "sharewise.iam.auth.issuer=" + IAM,
                "sharewise.iam.auth.audience=sw-api-v1", "sharewise.iam.auth.trust-anchor-file=" + iamAnchor,
                "sharewise.groups.attestation.enabled=true", "sharewise.groups.attestation.issuer=" + GROUPS,
                "sharewise.groups.attestation.trusted-primary-issuer=" + IAM,
                "sharewise.groups.attestation.trust-anchor-file=" + groupsAnchor)
            .run(context -> {
                assertNull(context.getStartupFailure());
                assertThrows(ClassNotFoundException.class, () -> Class.forName(
                    "de.hsh.favs.sharewise.groups.internal.authorization.GroupAttestationIssuer"));
                assertEquals(1, context.getBeanNamesForType(GroupAuthorizationPort.class).length);
                assertEquals("RemoteGroupAuthorizationPort", context.getBean(OperationDispatcher.class)
                    .dispatch(GroupAuthorizationPort.class, port -> port.getClass().getSimpleName()));
            });
    }

    @Test
    void remotePortFailsWhenTheHostHttpClientIsMissing() throws Exception {
        FixtureKeys keys = keys();
        Path iamAnchor = CredentialCertificates.writePem(directory, "iam-ca.pem", keys.ca.pem());
        Path groupsAnchor = CredentialCertificates.writePem(directory, "groups-ca.pem", keys.ca.pem());
        new ApplicationContextRunner()
            .withUserConfiguration(IamClientConfiguration.class, GroupClientConfiguration.class,
                GroupRemoteAuthorizationPortConfiguration.class, OperationScopeTestComponents.class,
                AuthorizationConfiguration.class, Problems.class)
            .withPropertyValues("sharewise.iam.auth.enabled=true", "sharewise.iam.auth.issuer=" + IAM,
                "sharewise.iam.auth.audience=sw-api-v1", "sharewise.iam.auth.trust-anchor-file=" + iamAnchor,
                "sharewise.groups.attestation.enabled=true", "sharewise.groups.attestation.issuer=" + GROUPS,
                "sharewise.groups.attestation.trusted-primary-issuer=" + IAM,
                "sharewise.groups.attestation.trust-anchor-file=" + groupsAnchor)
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
                    if (!GroupMembershipVerificationProtocol.DESTINATION.equals(destination)) {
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

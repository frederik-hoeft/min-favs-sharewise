package de.hsh.favs.sharewise.shared.infra.http;

import de.hsh.favs.sharewise.shared.infra.http.internal.DefaultInterServiceHttpClient;
import de.hsh.favs.sharewise.shared.infra.http.internal.ServiceAudienceSigner;
import de.hsh.favs.sharewise.shared.infra.http.internal.TlsContexts;
import de.hsh.favs.sharewise.shared.infra.security.JwtSignatureService;
import de.hsh.favs.sharewise.shared.infra.security.ServiceIdentity;
import java.nio.file.Path;
import java.time.Clock;
import java.util.List;
import org.springframework.beans.factory.NoSuchBeanDefinitionException;
import org.springframework.beans.factory.ObjectProvider;

/**
 * Host composition entry for destination-scoped authenticated HTTP.
 *
 * <p>Construction {@link JdkHttpClientProcessPolicy#require() requires} the JDK
 * HTTP retry flags established at JVM start. Calling hosts register an
 * {@link InterServiceHttpClient} bean from this factory.
 * Optional {@link PreExecutionGuard}s run on the caller thread before request
 * preparation and before each attempt, including retries. Rejection throws the
 * guard's {@link GuardRejection#toException()} and is not an HTTP outcome.
 * The six-argument factory uses none; database-backed hosts add a transaction
 * guard and other compositions omit it. Verification-only classpaths omit the
 * client. Do not import the {@code internal} package.
 */
public final class InterServiceHttpClients {
    private InterServiceHttpClients() {
    }

    public static InterServiceHttpClient create(
        List<HttpDestination> destinations,
        ServiceIdentity identity,
        JwtSignatureService signatures,
        Path transportTrustAnchor,
        ObjectProvider<DirectUserCredentialSource> userCredentials,
        Clock clock
    ) {
        return create(destinations, identity, signatures, transportTrustAnchor, userCredentials, clock, List.of());
    }

    public static InterServiceHttpClient create(
        List<HttpDestination> destinations,
        ServiceIdentity identity,
        JwtSignatureService signatures,
        Path transportTrustAnchor,
        ObjectProvider<DirectUserCredentialSource> userCredentials,
        Clock clock,
        List<PreExecutionGuard> guards
    ) {
        return create(destinations, identity, signatures, transportTrustAnchor, userCredentials, clock, guards,
            InterServicePipeline.AUTHORITY);
    }

    public static InterServiceHttpClient create(
        List<HttpDestination> destinations,
        ServiceIdentity identity,
        JwtSignatureService signatures,
        Path transportTrustAnchor,
        ObjectProvider<DirectUserCredentialSource> userCredentials,
        Clock clock,
        List<PreExecutionGuard> guards,
        InterServicePipeline pipeline
    ) {
        return new DefaultInterServiceHttpClient(
            destinations,
            new ServiceAudienceSigner(identity, signatures, clock),
            TlsContexts.fromTrustAnchorPem(transportTrustAnchor),
            userCredentials,
            guards,
            pipeline);
    }

    /**
     * Service-only composition with no registered user-credential source.
     * Gateway hosts and standalone tests use this overload.
     */
    public static InterServiceHttpClient create(
        List<HttpDestination> destinations,
        ServiceIdentity identity,
        JwtSignatureService signatures,
        Path transportTrustAnchor,
        Clock clock,
        List<PreExecutionGuard> guards,
        InterServicePipeline pipeline
    ) {
        return create(destinations, identity, signatures, transportTrustAnchor, absentUserCredentials(), clock,
            guards, pipeline);
    }

    private static ObjectProvider<DirectUserCredentialSource> absentUserCredentials() {
        return new ObjectProvider<>() {
            @Override
            public DirectUserCredentialSource getObject() {
                throw new NoSuchBeanDefinitionException(DirectUserCredentialSource.class);
            }

            @Override
            public DirectUserCredentialSource getObject(Object... args) {
                throw new NoSuchBeanDefinitionException(DirectUserCredentialSource.class);
            }

            @Override
            public DirectUserCredentialSource getIfAvailable() {
                return null;
            }

            @Override
            public DirectUserCredentialSource getIfUnique() {
                return null;
            }
        };
    }
}

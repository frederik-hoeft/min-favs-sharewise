package de.hsh.favs.sharewise.shared.infra.http;

import de.hsh.favs.sharewise.shared.infra.http.internal.DefaultInterServiceHttpClient;
import de.hsh.favs.sharewise.shared.infra.http.internal.ServiceAudienceSigner;
import de.hsh.favs.sharewise.shared.infra.http.internal.TlsContexts;
import de.hsh.favs.sharewise.shared.infra.security.JwtSignatureService;
import de.hsh.favs.sharewise.shared.infra.security.ServiceIdentity;
import java.nio.file.Path;
import java.time.Clock;
import java.util.List;
import java.util.Objects;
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
 * The six-argument factory uses none and the authority registration template;
 * database-backed hosts add a transaction guard and other compositions omit it.
 * Explicit {@link MiddlewareRegistrations} select a template or independent
 * handlers. Verification-only classpaths omit the client. Do not import the
 * {@code internal} package.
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
            HttpMiddlewareTemplates.authority());
    }

    public static InterServiceHttpClient create(
        List<HttpDestination> destinations,
        ServiceIdentity identity,
        JwtSignatureService signatures,
        Path transportTrustAnchor,
        ObjectProvider<DirectUserCredentialSource> userCredentials,
        Clock clock,
        List<PreExecutionGuard> guards,
        MiddlewareRegistrations registrations
    ) {
        return new DefaultInterServiceHttpClient(
            destinations,
            new ServiceAudienceSigner(identity, signatures, clock),
            TlsContexts.fromTrustAnchorPem(transportTrustAnchor),
            userCredentials,
            guards,
            registrations);
    }

    public static InterServiceHttpClient create(
        InterServiceClientDefinition definition,
        JwtSignatureService signatures,
        ObjectProvider<DirectUserCredentialSource> userCredentials,
        MiddlewareRegistrations registrations
    ) {
        Objects.requireNonNull(definition, "definition");
        requireMatchingClient(definition.name(), registrations);
        if (!definition.captureUserCredentials()) {
            return create(definition, signatures, registrations);
        }
        return create(
            definition.destinations(),
            definition.identity(),
            signatures,
            definition.transportTrustAnchor(),
            userCredentials,
            definition.clock(),
            definition.guards(),
            registrations);
    }

    /** Service-only composition from a named-client definition. */
    public static InterServiceHttpClient create(
        InterServiceClientDefinition definition,
        JwtSignatureService signatures,
        MiddlewareRegistrations registrations
    ) {
        Objects.requireNonNull(definition, "definition");
        if (definition.captureUserCredentials()) {
            throw new IllegalStateException("Service-only HTTP client cannot capture user credentials");
        }
        requireMatchingClient(definition.name(), registrations);
        return create(
            definition.destinations(),
            definition.identity(),
            signatures,
            definition.transportTrustAnchor(),
            definition.clock(),
            definition.guards(),
            registrations);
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
        MiddlewareRegistrations registrations
    ) {
        return create(destinations, identity, signatures, transportTrustAnchor, absentUserCredentials(), clock,
            guards, registrations);
    }

    private static void requireMatchingClient(InterServiceClientName client, MiddlewareRegistrations registrations) {
        Objects.requireNonNull(registrations, "registrations");
        if (!client.equals(registrations.adapter().client())) {
            throw new IllegalStateException("Registration client does not match definition");
        }
        for (LogicalHandlerRegistration registration : registrations.logical()) {
            if (!client.equals(registration.client())) {
                throw new IllegalStateException("Registration client does not match definition");
            }
        }
        for (AttemptHandlerRegistration registration : registrations.attempts()) {
            if (!client.equals(registration.client())) {
                throw new IllegalStateException("Registration client does not match definition");
            }
        }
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

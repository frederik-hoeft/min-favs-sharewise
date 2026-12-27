package de.hsh.favs.sharewise.testsupport.remote;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

import de.hsh.favs.sharewise.groups.internal.authorization.GroupCurrentMembershipVerification;
import de.hsh.favs.sharewise.identity.IdentityContext;
import de.hsh.favs.sharewise.identity.IdentityPort;
import de.hsh.favs.sharewise.identity.IdentityVerificationFailure;
import de.hsh.favs.sharewise.identity.VerifiedIdentity;
import de.hsh.favs.sharewise.identity.internal.auth.AuthenticationResult;
import de.hsh.favs.sharewise.shared.infra.di.OperationIngressDispatcher;
import de.hsh.favs.sharewise.shared.infra.http.DirectUserCredentialSource;
import de.hsh.favs.sharewise.shared.infra.security.ServiceIdentity;
import de.hsh.favs.sharewise.shared.infra.security.ServicePrincipalContext;
import de.hsh.favs.sharewise.shared.infra.web.DelegatedAuthorizationTransport;
import de.hsh.favs.sharewise.shared.result.Result;
import jakarta.servlet.Filter;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Function;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * Instance-owned capture of delegated headers, servlet hits and the admitted
 * operation snapshot for one HTTPS authority receiver.
 */
public final class RemoteAdmissionProbe {
    private final ConcurrentHashMap<String, AdmissionSnapshot> snapshots = new ConcurrentHashMap<>();
    private final AtomicReference<String> nestedHop = new AtomicReference<>();
    private final AtomicInteger receiverHits = new AtomicInteger();
    private final AtomicReference<String> delegated = new AtomicReference<>();

    public void reset() {
        snapshots.clear();
        nestedHop.set(null);
        receiverHits.set(0);
        delegated.set(null);
    }

    public int receiverHits() {
        return receiverHits.get();
    }

    public String delegated() {
        return delegated.get();
    }

    public String nestedHop() {
        return nestedHop.get();
    }

    public void clearNestedHop() {
        nestedHop.set(null);
    }

    public void resetReceiverHits() {
        receiverHits.set(0);
    }

    public void assertSnapshot(Class<?> entry, AuthenticationResult caller, String mediator, boolean forwardable) {
        AdmissionSnapshot snapshot = snapshots.get(entry.getName());
        assertNotNull(snapshot, "missing admission snapshot for " + entry.getSimpleName());
        assertEquals(caller.userId(), snapshot.userId(), entry.getSimpleName());
        assertEquals(caller.sessionId(), snapshot.sessionId(), entry.getSimpleName());
        assertEquals(mediator, snapshot.mediator(), entry.getSimpleName());
        assertEquals(mediator, snapshot.service(), entry.getSimpleName());
        assertEquals(forwardable, snapshot.forwardable(), entry.getSimpleName());
    }

    public Filter captureFilter(String path) {
        Objects.requireNonNull(path, "path");
        return new OncePerRequestFilter() {
            @Override
            protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response,
                    FilterChain chain) throws ServletException, IOException {
                if (request.getRequestURI().contains(path)) {
                    receiverHits.incrementAndGet();
                    delegated.set(request.getHeader(DelegatedAuthorizationTransport.HEADER));
                }
                chain.doFilter(request, response);
            }
        };
    }

    public OperationIngressDispatcher capturing(
            OperationIngressDispatcher delegate,
            ObjectProvider<IdentityContext> identity,
            ObjectProvider<ServicePrincipalContext> service,
            ObjectProvider<DirectUserCredentialSource> source,
            ObjectProvider<IdentityPort> identityPort) {
        return new OperationIngressDispatcher() {
            @Override
            public <S, R> R dispatch(Class<S> entryType, Function<S, R> action) {
                return delegate.dispatch(entryType, entry -> {
                    IdentityContext caller = identity.getObject();
                    ServicePrincipalContext principal = service.getIfAvailable();
                    DirectUserCredentialSource credentials = source.getIfAvailable();
                    snapshots.put(entryType.getName(), new AdmissionSnapshot(
                            caller.userId().orElse(null),
                            caller.sessionId().orElse(null),
                            caller.mediator().map(ServiceIdentity::principal).orElse(""),
                            principal == null ? "" : principal.service().map(ServiceIdentity::principal).orElse(""),
                            credentials != null && credentials.directIamCredential().isPresent()));
                    if (GroupCurrentMembershipVerification.class.equals(entryType)
                            && caller.mediator().isPresent()) {
                        IdentityPort port = identityPort.getIfAvailable();
                        if (port != null) {
                            Result<VerifiedIdentity, IdentityVerificationFailure> nested = port.verifyCurrent();
                            nestedHop.set(nested.fold(verified -> "success", failure -> failure.name()));
                        }
                    }
                    return action.apply(entry);
                });
            }
        };
    }

    public record AdmissionSnapshot(UUID userId, UUID sessionId, String mediator, String service,
            boolean forwardable) {
    }
}

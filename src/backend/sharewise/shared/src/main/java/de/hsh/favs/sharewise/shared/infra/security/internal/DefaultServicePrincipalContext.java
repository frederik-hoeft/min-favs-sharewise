package de.hsh.favs.sharewise.shared.infra.security.internal;

import de.hsh.favs.sharewise.shared.infra.claims.AuthorizationContext;
import de.hsh.favs.sharewise.shared.infra.claims.AuthorizationCredential;
import de.hsh.favs.sharewise.shared.infra.claims.ClaimOrigin;
import de.hsh.favs.sharewise.shared.infra.security.ServiceIdentity;
import de.hsh.favs.sharewise.shared.infra.security.ServicePrincipalContext;
import java.util.Objects;
import java.util.Optional;
import org.springframework.context.annotation.Scope;
import org.springframework.stereotype.Component;

/** Service identity is derived from already admitted SERVICE evidence. */
@Component
@Scope("operation")
final class DefaultServicePrincipalContext implements ServicePrincipalContext {
    private final Optional<ServiceIdentity> service;

    DefaultServicePrincipalContext(AuthorizationContext authorization) {
        Objects.requireNonNull(authorization, "authorization");
        Optional<ServiceIdentity> selected = Optional.empty();
        for (AuthorizationCredential credential : authorization.credentials()) {
            ClaimOrigin origin = credential.origin();
            if (!origin.issuer().startsWith(ServiceIdentity.ISSUER_PREFIX)) {
                continue;
            }
            if (selected.isPresent()) {
                throw new IllegalStateException("Ambiguous admitted Service Principal");
            }
            String principal = ServiceIdentity.principalFromIssuer(origin.issuer());
            String deployment = origin.subject().orElseThrow(
                () -> new IllegalStateException("Service credential is missing a deployment subject"));
            selected = Optional.of(new ServiceIdentity(principal, deployment));
        }
        this.service = selected;
    }

    @Override
    public Optional<ServiceIdentity> service() {
        return service;
    }
}

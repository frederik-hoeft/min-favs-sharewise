package de.hsh.favs.sharewise.shared.infra.security.internal;

import de.hsh.favs.sharewise.shared.infra.claims.AdmittedServicePrincipal;
import de.hsh.favs.sharewise.shared.infra.security.ServiceIdentity;
import de.hsh.favs.sharewise.shared.infra.security.ServicePrincipalContext;
import java.util.Objects;
import java.util.Optional;
import org.springframework.context.annotation.Scope;
import org.springframework.stereotype.Component;

/** Service identity is the certified SERVICE subject admitted with this operation. */
@Component
@Scope("operation")
final class DefaultServicePrincipalContext implements ServicePrincipalContext {
    private final Optional<ServiceIdentity> service;

    DefaultServicePrincipalContext(AdmittedServicePrincipal admitted) {
        this.service = Objects.requireNonNull(admitted, "admitted").identity();
    }

    @Override
    public Optional<ServiceIdentity> service() {
        return service;
    }
}

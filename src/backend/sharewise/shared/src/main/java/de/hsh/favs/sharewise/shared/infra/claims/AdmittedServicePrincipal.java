package de.hsh.favs.sharewise.shared.infra.claims;

import de.hsh.favs.sharewise.shared.infra.security.ServiceIdentity;
import java.util.Objects;
import java.util.Optional;

/** Certified Service Principal admitted with this operation, empty when none. */
public record AdmittedServicePrincipal(Optional<ServiceIdentity> identity) {
    public AdmittedServicePrincipal {
        Objects.requireNonNull(identity, "identity");
    }
}

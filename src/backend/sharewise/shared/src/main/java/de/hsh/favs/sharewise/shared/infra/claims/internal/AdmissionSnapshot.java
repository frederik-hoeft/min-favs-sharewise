package de.hsh.favs.sharewise.shared.infra.claims.internal;

import de.hsh.favs.sharewise.shared.infra.claims.AdmittedCredentialMaterial;
import de.hsh.favs.sharewise.shared.infra.claims.AuthorizationContext;
import de.hsh.favs.sharewise.shared.infra.security.ServiceIdentity;
import java.util.Objects;
import java.util.Optional;

/**
 * One correlated admission: semantic evidence, retained compact material and certified service.
 *
 * <p>Material is the opaque compact tokens for outbound forwarding only. Semantic claims
 * never carry those secrets. Service identity is independent of the IAM user.
 */
record AdmissionSnapshot(
    AuthorizationContext authorization,
    AdmittedCredentialMaterial material,
    Optional<ServiceIdentity> service
) {
    AdmissionSnapshot {
        Objects.requireNonNull(authorization, "authorization");
        Objects.requireNonNull(material, "material");
        Objects.requireNonNull(service, "service");
    }
}

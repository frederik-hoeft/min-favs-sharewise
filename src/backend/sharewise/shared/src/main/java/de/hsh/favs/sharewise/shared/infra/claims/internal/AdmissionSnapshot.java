package de.hsh.favs.sharewise.shared.infra.claims.internal;

import de.hsh.favs.sharewise.shared.infra.claims.AdmittedCredentialMaterial;
import de.hsh.favs.sharewise.shared.infra.claims.AuthorizationContext;
import java.util.Objects;

/** One correlated admission: semantic evidence and retained compact material. */
record AdmissionSnapshot(AuthorizationContext authorization, AdmittedCredentialMaterial material) {
    AdmissionSnapshot {
        Objects.requireNonNull(authorization, "authorization");
        Objects.requireNonNull(material, "material");
    }
}

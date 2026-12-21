package de.hsh.favs.sharewise.shared.infra.claims.internal;

import de.hsh.favs.sharewise.shared.infra.claims.AdmittedCredentialMaterial;
import de.hsh.favs.sharewise.shared.infra.claims.ClaimOrigin;
import de.hsh.favs.sharewise.shared.infra.claims.CredentialReference;
import de.hsh.favs.sharewise.shared.infra.security.OpaqueCredential;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

/** Immutable material dictionary derived from one successful admission. */
final class DefaultAdmittedCredentialMaterial implements AdmittedCredentialMaterial {
    private final Map<ClaimOrigin, OpaqueCredential> byOrigin;
    private final Map<CredentialReference, OpaqueCredential> byReference;
    private final Set<ClaimOrigin> ambiguousOrigins;
    private final Set<CredentialReference> ambiguousReferences;

    DefaultAdmittedCredentialMaterial(
        Map<ClaimOrigin, OpaqueCredential> byOrigin,
        Map<CredentialReference, OpaqueCredential> byReference,
        Set<ClaimOrigin> ambiguousOrigins,
        Set<CredentialReference> ambiguousReferences
    ) {
        this.byOrigin = Map.copyOf(byOrigin);
        this.byReference = Map.copyOf(byReference);
        this.ambiguousOrigins = Set.copyOf(ambiguousOrigins);
        this.ambiguousReferences = Set.copyOf(ambiguousReferences);
    }

    @Override
    public Optional<OpaqueCredential> find(ClaimOrigin origin) {
        Objects.requireNonNull(origin, "origin");
        if (ambiguousOrigins.contains(origin)) {
            throw new IllegalStateException("Ambiguous credential material");
        }
        return Optional.ofNullable(byOrigin.get(origin));
    }

    @Override
    public Optional<OpaqueCredential> find(CredentialReference reference) {
        Objects.requireNonNull(reference, "reference");
        if (ambiguousReferences.contains(reference)) {
            throw new IllegalStateException("Ambiguous credential material");
        }
        return Optional.ofNullable(byReference.get(reference));
    }
}

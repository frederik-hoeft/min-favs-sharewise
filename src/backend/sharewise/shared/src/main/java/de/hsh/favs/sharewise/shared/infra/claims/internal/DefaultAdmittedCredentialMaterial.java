package de.hsh.favs.sharewise.shared.infra.claims.internal;

import de.hsh.favs.sharewise.shared.infra.claims.AdmittedCredentialMaterial;
import de.hsh.favs.sharewise.shared.infra.claims.ClaimOrigin;
import de.hsh.favs.sharewise.shared.infra.claims.CredentialReference;
import de.hsh.favs.sharewise.shared.infra.security.OpaqueCredential;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/** Immutable material dictionary derived from one successful admission. */
final class DefaultAdmittedCredentialMaterial implements AdmittedCredentialMaterial {
    private final Map<CredentialReference, RetainedCredential> retained;

    private DefaultAdmittedCredentialMaterial(Map<CredentialReference, RetainedCredential> retained) {
        this.retained = Map.copyOf(retained);
    }

    static DefaultAdmittedCredentialMaterial of(Map<CredentialReference, RetainedCredential> retained) {
        return new DefaultAdmittedCredentialMaterial(retained);
    }

    static Builder builder() {
        return new Builder();
    }

    @Override
    public Optional<OpaqueCredential> find(ClaimOrigin origin) {
        Objects.requireNonNull(origin, "origin");
        if (origin.credentialId().isEmpty()) {
            return Optional.empty();
        }
        CredentialReference reference = CredentialReference.of(origin);
        RetainedCredential found = retained.get(reference);
        if (found == null) {
            return Optional.empty();
        }
        if (!found.origin().equals(origin)) {
            return Optional.empty();
        }
        return Optional.of(found.compact());
    }

    @Override
    public Optional<OpaqueCredential> find(CredentialReference reference) {
        Objects.requireNonNull(reference, "reference");
        RetainedCredential found = retained.get(reference);
        return found == null ? Optional.empty() : Optional.of(found.compact());
    }

    static final class Builder {
        private final Map<CredentialReference, RetainedCredential> retained = new LinkedHashMap<>();

        private Builder() {
        }

        void put(ClaimOrigin origin, OpaqueCredential compact) {
            if (origin.credentialId().isEmpty()) {
                throw new IllegalStateException("Retained JWT material requires a credential identifier");
            }
            CredentialReference reference = CredentialReference.of(origin);
            RetainedCredential candidate = new RetainedCredential(origin, compact);
            RetainedCredential previous = retained.putIfAbsent(reference, candidate);
            if (previous == null) {
                return;
            }
            if (previous.compact().equals(compact) && previous.origin().equals(origin)) {
                return;
            }
            throw new Collision(origin);
        }

        DefaultAdmittedCredentialMaterial build() {
            return DefaultAdmittedCredentialMaterial.of(retained);
        }
    }

    static final class Collision extends RuntimeException {
        private final ClaimOrigin origin;

        Collision(ClaimOrigin origin) {
            this.origin = origin;
        }

        ClaimOrigin origin() {
            return origin;
        }
    }
}

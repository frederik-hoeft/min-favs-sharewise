package de.hsh.favs.sharewise.shared.infra.security;

import java.util.Objects;

/**
 * Independently verified Service JWT contributed as a distinct operation input.
 *
 * <p>IAM primaries keep {@link VerifiedJwtCredentialCandidate} as their input type,
 * so service evidence cannot overwrite a user candidate in the registry.
 */
public final class VerifiedServiceCredential {
    private final VerifiedJwtCredentialCandidate candidate;

    public VerifiedServiceCredential(VerifiedJwtCredentialCandidate candidate) {
        this.candidate = Objects.requireNonNull(candidate, "candidate");
        if (candidate.kind() != JwtCredentialProfile.Kind.SERVICE) {
            throw new IllegalArgumentException("Service input requires a SERVICE credential");
        }
    }

    public VerifiedJwtCredentialCandidate candidate() {
        return candidate;
    }
}

package de.hsh.favs.sharewise.shared.infra.claims.internal;

import de.hsh.favs.sharewise.shared.infra.claims.AuthorizationCredential;
import de.hsh.favs.sharewise.shared.infra.claims.AuthorizationCredentialValidator;
import de.hsh.favs.sharewise.shared.infra.claims.Claim;
import de.hsh.favs.sharewise.shared.infra.claims.ClaimOrigin;
import de.hsh.favs.sharewise.shared.infra.claims.CredentialValidationContext;
import de.hsh.favs.sharewise.shared.infra.security.JwtCredentialException;
import de.hsh.favs.sharewise.shared.infra.security.JwtCredentialProfile;
import de.hsh.favs.sharewise.shared.infra.security.JwtPrincipalBinding;
import de.hsh.favs.sharewise.shared.infra.claims.CredentialValidationResult;
import de.hsh.favs.sharewise.shared.infra.security.ServiceIdentity;
import de.hsh.favs.sharewise.shared.infra.security.VerifiedJwtCredentialCandidate;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import org.springframework.beans.factory.ObjectProvider;

/**
 * Owns the indivisible transition from independent proofs to admitted evidence.
 *
 * <p>Conflicting supplementary references reject through pre-entry recovery rather than
 * overwriting material. Unique issuer/profile lookup is the only way consumers retrieve
 * a compact token.
 */
final class CredentialCorrelation {
    private final ObjectProvider<AuthorizationCredentialValidator> validators;

    CredentialCorrelation(ObjectProvider<AuthorizationCredentialValidator> validators) {
        this.validators = Objects.requireNonNull(validators);
    }

    /** Correlates independent verified JWTs into one snapshot or throws before entry. */
    AdmissionSnapshot admit(List<VerifiedJwtCredentialCandidate> candidates) {
        List<VerifiedJwtCredentialCandidate> snapshot = List.copyOf(candidates);
        List<VerifiedJwtCredentialCandidate> primaries = snapshot.stream()
            .filter(candidate -> candidate.kind() == JwtCredentialProfile.Kind.PRIMARY).toList();
        List<VerifiedJwtCredentialCandidate> services = snapshot.stream()
            .filter(candidate -> candidate.kind() == JwtCredentialProfile.Kind.SERVICE).toList();
        if (primaries.size() > 1 || services.size() > 1) {
            throw new JwtCredentialException();
        }
        Optional<VerifiedJwtCredentialCandidate> primary = primaries.stream().findFirst();
        Optional<ServiceIdentity> mediator = services.stream()
            .map(candidate -> candidate.serviceIdentity().orElseThrow(JwtCredentialException::new))
            .findFirst();
        for (VerifiedJwtCredentialCandidate candidate : snapshot) {
            if (candidate.kind() == JwtCredentialProfile.Kind.SUBORDINATE) {
                try {
                    // Attestation without a bound primary is pre-entry recovery, not 500.
                    JwtPrincipalBinding.requireBound(primary.orElseThrow(JwtCredentialException::new), candidate);
                } catch (JwtCredentialException rejected) {
                    throw new SupplementaryCredentialRejected(candidate);
                }
            }
        }
        CredentialValidationContext context = new CandidateSet(snapshot, primary);
        for (AuthorizationCredentialValidator validator : validators.orderedStream().toList()) {
            CredentialValidationResult result = Objects.requireNonNull(validator.validate(context));
            if (result instanceof CredentialValidationResult.Rejected rejection) {
                VerifiedJwtCredentialCandidate rejected = rejection.candidate().orElse(null);
                if (rejected != null && (rejected.kind() != JwtCredentialProfile.Kind.SUBORDINATE
                        || snapshot.stream().noneMatch(candidate -> candidate == rejected))) {
                    throw new IllegalStateException("Validator rejected a candidate outside its supplementary input set");
                }
                throw new SupplementaryCredentialRejected(rejected);
            }
        }
        List<AuthorizationCredential> evidence = new ArrayList<>();
        DefaultAdmittedCredentialMaterial.Builder material = DefaultAdmittedCredentialMaterial.builder();
        for (VerifiedJwtCredentialCandidate candidate : snapshot) {
            AuthorizationCredential credential = candidate.evidence();
            if (mediator.isPresent() && candidate.kind() != JwtCredentialProfile.Kind.SERVICE) {
                credential = withMediator(credential, mediator.get());
            }
            AuthorizationCredential admitted = credential;
            evidence.add(admitted);
            candidate.material().ifPresent(compact -> {
                try {
                    material.put(admitted.origin(), compact);
                } catch (DefaultAdmittedCredentialMaterial.Collision collision) {
                    // Conflicting supplementary references recover; other collisions fail closed.
                    if (candidate.kind() == JwtCredentialProfile.Kind.SUBORDINATE) {
                        // Same issuer/profile/jti with distinct compact values is ambiguous in either order.
                        throw SupplementaryCredentialRejected.unattributed();
                    }
                    throw new JwtCredentialException();
                }
            });
        }
        return new AdmissionSnapshot(
            new DefaultAuthorizationContext(List.copyOf(evidence)),
            material.build(),
            mediator);
    }

    private static AuthorizationCredential withMediator(AuthorizationCredential credential, ServiceIdentity mediator) {
        ClaimOrigin origin = credential.origin().withMediator(mediator);
        List<Claim> claims = new ArrayList<>();
        for (Claim claim : credential.claims()) {
            claims.add(new Claim(claim.type(), claim.value(), origin));
        }
        return new AuthorizationCredential(origin, claims);
    }

    private record CandidateSet(List<VerifiedJwtCredentialCandidate> credentials,
                                Optional<VerifiedJwtCredentialCandidate> primary)
        implements CredentialValidationContext { }
}

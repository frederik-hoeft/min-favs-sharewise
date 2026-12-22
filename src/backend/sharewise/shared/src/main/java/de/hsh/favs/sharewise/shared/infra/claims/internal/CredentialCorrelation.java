package de.hsh.favs.sharewise.shared.infra.claims.internal;

import de.hsh.favs.sharewise.shared.infra.claims.AuthorizationCredential;
import de.hsh.favs.sharewise.shared.infra.claims.CredentialReference;
import de.hsh.favs.sharewise.shared.infra.claims.AuthorizationCredentialValidator;
import de.hsh.favs.sharewise.shared.infra.claims.Claim;
import de.hsh.favs.sharewise.shared.infra.claims.ClaimOrigin;
import de.hsh.favs.sharewise.shared.infra.claims.CredentialValidationContext;
import de.hsh.favs.sharewise.shared.infra.security.JwtCredentialException;
import de.hsh.favs.sharewise.shared.infra.security.JwtCredentialProfile;
import de.hsh.favs.sharewise.shared.infra.security.JwtPrincipalBinding;
import de.hsh.favs.sharewise.shared.infra.claims.CredentialValidationResult;
import de.hsh.favs.sharewise.shared.infra.security.ServiceIdentity;
import de.hsh.favs.sharewise.shared.infra.security.OpaqueCredential;
import de.hsh.favs.sharewise.shared.infra.security.VerifiedJwtCredentialCandidate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import org.springframework.beans.factory.ObjectProvider;

/** Owns the indivisible transition from independent proofs to admitted evidence. */
final class CredentialCorrelation {
    private final ObjectProvider<AuthorizationCredentialValidator> validators;

    CredentialCorrelation(ObjectProvider<AuthorizationCredentialValidator> validators) {
        this.validators = Objects.requireNonNull(validators);
    }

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
        Map<ClaimOrigin, OpaqueCredential> byOrigin = new LinkedHashMap<>();
        Map<CredentialReference, OpaqueCredential> byReference = new LinkedHashMap<>();
        Set<ClaimOrigin> ambiguousOrigins = new LinkedHashSet<>();
        Set<CredentialReference> ambiguousReferences = new LinkedHashSet<>();
        for (VerifiedJwtCredentialCandidate candidate : snapshot) {
            AuthorizationCredential credential = candidate.evidence();
            if (mediator.isPresent() && candidate.kind() != JwtCredentialProfile.Kind.SERVICE) {
                credential = withMediator(credential, mediator.get());
            }
            evidence.add(credential);
            recordMaterial(candidate.material(), credential.origin(), byOrigin, byReference,
                ambiguousOrigins, ambiguousReferences);
        }
        if (!ambiguousOrigins.isEmpty() || !ambiguousReferences.isEmpty()) {
            throw new JwtCredentialException();
        }
        return new AdmissionSnapshot(
            new DefaultAuthorizationContext(List.copyOf(evidence)),
            new DefaultAdmittedCredentialMaterial(byOrigin, byReference, ambiguousOrigins, ambiguousReferences),
            mediator);
    }

    private static void recordMaterial(
        Optional<OpaqueCredential> presented,
        ClaimOrigin origin,
        Map<ClaimOrigin, OpaqueCredential> byOrigin,
        Map<CredentialReference, OpaqueCredential> byReference,
        Set<ClaimOrigin> ambiguousOrigins,
        Set<CredentialReference> ambiguousReferences
    ) {
        if (presented.isEmpty()) {
            return;
        }
        OpaqueCredential compact = presented.get();
        OpaqueCredential previousOrigin = byOrigin.putIfAbsent(origin, compact);
        if (previousOrigin != null && !previousOrigin.equals(compact)) {
            byOrigin.remove(origin);
            ambiguousOrigins.add(origin);
        }
        if (origin.credentialId().isEmpty()) {
            return;
        }
        CredentialReference reference = CredentialReference.of(origin);
        if (ambiguousReferences.contains(reference)) {
            return;
        }
        OpaqueCredential previousReference = byReference.putIfAbsent(reference, compact);
        if (previousReference != null && !previousReference.equals(compact)) {
            byReference.remove(reference);
            ambiguousReferences.add(reference);
        }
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

package de.hsh.favs.sharewise.shared.infra.security;

import de.hsh.favs.sharewise.shared.infra.claims.AuthorizationCredential;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * Independently verified JWT evidence for the credential admission infrastructure.
 * A subordinate candidate has not yet been correlated to the operation's primary.
 * Only trusted verification code in this package constructs candidates; plain claim
 * data is not a verification proof.
 */
public final class VerifiedJwtCredentialCandidate {
    private final AuthorizationCredential evidence;
    private final JwtCredentialProfile profile;
    private final CredentialSubject subject;
    private final Optional<String> principalIssuer;
    private final Set<String> scalarClaims;
    private final Optional<OpaqueCredential> material;

    VerifiedJwtCredentialCandidate(AuthorizationCredential evidence, JwtCredentialProfile profile,
                                   CredentialSubject subject, Optional<String> principalIssuer,
                                   Set<String> scalarClaims) {
        this(evidence, profile, subject, principalIssuer, scalarClaims, Optional.empty());
    }

    private VerifiedJwtCredentialCandidate(AuthorizationCredential evidence, JwtCredentialProfile profile,
                                           CredentialSubject subject, Optional<String> principalIssuer,
                                           Set<String> scalarClaims, Optional<OpaqueCredential> material) {
        this.evidence = Objects.requireNonNull(evidence, "evidence");
        this.profile = Objects.requireNonNull(profile, "profile");
        this.subject = Objects.requireNonNull(subject, "subject");
        this.principalIssuer = Objects.requireNonNull(principalIssuer, "principalIssuer");
        this.scalarClaims = Set.copyOf(scalarClaims);
        this.material = Objects.requireNonNull(material, "material");
        if (profile.kind() == JwtCredentialProfile.Kind.SERVICE) {
            if (!(subject instanceof CredentialSubject.Service) || principalIssuer.isPresent()) {
                throw new IllegalStateException("Service credential identity is inconsistent");
            }
        } else if (!(subject instanceof CredentialSubject.User) || (profile.kind() == JwtCredentialProfile.Kind.SUBORDINATE) != principalIssuer.isPresent()) {
            throw new IllegalStateException("User credential identity is inconsistent");
        }
    }

    /** Same verified evidence with the compact bearer retained from HTTP presentation. */
    public VerifiedJwtCredentialCandidate withMaterial(OpaqueCredential compact) {
        return new VerifiedJwtCredentialCandidate(evidence, profile, subject, principalIssuer,
            scalarClaims, Optional.of(Objects.requireNonNull(compact, "compact")));
    }

    /** Compact bearer from HTTP admission; empty for non-HTTP continuations. */
    public Optional<OpaqueCredential> material() {
        return material;
    }

    /** Source-verified evidence, not yet admitted to an application context. */
    public AuthorizationCredential evidence() { return evidence; }

    /** Trusted verification configuration, never supplied by the token. */
    public JwtCredentialProfile profile() { return profile; }

    public CredentialSubject subject() {
        return subject;
    }

    public UUID userId() {
        if (subject instanceof CredentialSubject.User user) {
            return user.userId();
        }
        throw new IllegalStateException("Service credentials do not identify an IAM user");
    }

    public String sessionId() {
        if (subject instanceof CredentialSubject.User user) {
            return user.sessionId();
        }
        throw new IllegalStateException("Service credentials do not identify an IAM session");
    }

    public Optional<String> principalIssuer() { return principalIssuer; }

    /** Certified service identity, empty for user and membership credentials. */
    public Optional<ServiceIdentity> serviceIdentity() {
        if (subject instanceof CredentialSubject.Service service) {
            return Optional.of(service.identity());
        }
        return Optional.empty();
    }

    /** Distinguishes a verified textual JSON scalar from even a single-element array. */
    public boolean hasScalarClaim(String type) { return scalarClaims.contains(type); }

    public JwtCredentialProfile.Kind kind() { return profile.kind(); }
}

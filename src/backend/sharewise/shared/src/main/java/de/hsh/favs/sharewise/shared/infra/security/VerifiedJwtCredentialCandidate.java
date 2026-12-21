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
    private final UUID userId;
    private final String sessionId;
    private final Optional<String> principalIssuer;
    private final Optional<ServiceIdentity> service;
    private final Set<String> scalarClaims;
    private final Optional<OpaqueCredential> material;

    VerifiedJwtCredentialCandidate(AuthorizationCredential evidence, JwtCredentialProfile profile,
                                   UUID userId, String sessionId, Optional<String> principalIssuer,
                                   Optional<ServiceIdentity> service, Set<String> scalarClaims) {
        this(evidence, profile, userId, sessionId, principalIssuer, service, scalarClaims, Optional.empty());
    }

    private VerifiedJwtCredentialCandidate(AuthorizationCredential evidence, JwtCredentialProfile profile,
                                           UUID userId, String sessionId, Optional<String> principalIssuer,
                                           Optional<ServiceIdentity> service, Set<String> scalarClaims,
                                           Optional<OpaqueCredential> material) {
        this.evidence = Objects.requireNonNull(evidence, "evidence");
        this.profile = Objects.requireNonNull(profile, "profile");
        this.principalIssuer = Objects.requireNonNull(principalIssuer, "principalIssuer");
        this.service = Objects.requireNonNull(service, "service");
        this.scalarClaims = Set.copyOf(scalarClaims);
        this.material = Objects.requireNonNull(material, "material");
        if (profile.kind() == JwtCredentialProfile.Kind.SERVICE) {
            if (userId != null || sessionId == null || !sessionId.isEmpty() || service.isEmpty()) {
                throw new IllegalStateException("Service credential identity is inconsistent");
            }
            this.userId = null;
            this.sessionId = "";
        } else {
            if (userId == null || sessionId == null || sessionId.isEmpty() || service.isPresent()) {
                throw new IllegalStateException("User credential identity is inconsistent");
            }
            this.userId = userId;
            this.sessionId = sessionId;
        }
    }

    /** Same verified evidence with the compact bearer retained from HTTP presentation. */
    public VerifiedJwtCredentialCandidate withMaterial(OpaqueCredential compact) {
        return new VerifiedJwtCredentialCandidate(evidence, profile, userId, sessionId, principalIssuer, service,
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

    public UUID userId() {
        if (userId == null) {
            throw new IllegalStateException("Service credentials do not identify an IAM user");
        }
        return userId;
    }

    public String sessionId() {
        if (userId == null) {
            throw new IllegalStateException("Service credentials do not identify an IAM session");
        }
        return sessionId;
    }

    public Optional<String> principalIssuer() { return principalIssuer; }

    /** Certified service identity, empty for user and membership credentials. */
    public Optional<ServiceIdentity> serviceIdentity() { return service; }

    /** Distinguishes a verified textual JSON scalar from even a single-element array. */
    public boolean hasScalarClaim(String type) { return scalarClaims.contains(type); }

    public JwtCredentialProfile.Kind kind() { return profile.kind(); }
}

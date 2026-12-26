package de.hsh.favs.sharewise.shared.infra.security;

import java.time.Instant;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/**
 * Content requested of a configured issuer, excluding protected JWT metadata.
 *
 * <p>The trusted profile supplies issuer, token type, audience and algorithm.
 * Signing is a cryptographic operation, not a login or authorization workflow.
 *
 * @param subject canonical user UUID for IAM/Group credentials, or the certified deployment for Service JWTs
 * @param sessionId opaque primary IAM session-binding ID; empty for Service credentials
 * @param tokenId distinct token ID ({@code jti})
 * @param issuedAt token issuance time
 * @param notBefore validity start
 * @param expiresAt validity end
 * @param principalIssuer primary issuer for subordinate credentials, empty for primary
 * @param assertions additional textual source-owned assertions, excluding reserved JWT claims
 */
public record JwtIssueRequest(
    String subject,
    Optional<String> sessionId,
    String tokenId,
    Instant issuedAt,
    Instant notBefore,
    Instant expiresAt,
    Optional<String> principalIssuer,
    Map<String, String> assertions
) {
    /** Copies assertion data and rejects missing mandatory information. */
    public JwtIssueRequest {
        requireCredentialText(subject, "subject");
        sessionId = Objects.requireNonNull(sessionId, "sessionId");
        sessionId.ifPresent(value -> requireCredentialText(value, "sessionId"));
        requireCredentialText(tokenId, "tokenId");
        Objects.requireNonNull(issuedAt, "issuedAt");
        Objects.requireNonNull(notBefore, "notBefore");
        Objects.requireNonNull(expiresAt, "expiresAt");
        principalIssuer = Objects.requireNonNull(principalIssuer, "principalIssuer");
        principalIssuer.ifPresent(value -> requireCredentialText(value, "principalIssuer"));
        assertions = Map.copyOf(Objects.requireNonNull(assertions, "assertions"));
        assertions.forEach((type, value) -> {
            requireText(type, "assertion type");
            Objects.requireNonNull(value, "assertion value");
            if (JwtCredentialClaims.RESERVED_CLAIMS.contains(type)) {
                throw new IllegalArgumentException("Cannot override reserved JWT claim");
            }
        });
    }

    /**
     * User or membership issuance: canonical user UUID subject and session binding.
     *
     * @param subject user UUID
     * @param sessionId IAM session identifier, or principal session for subordinates
     * @param tokenId distinct token ID
     * @param issuedAt issuance time
     * @param notBefore validity start
     * @param expiresAt validity end
     * @param principalIssuer primary issuer for subordinates, empty for primary
     * @param assertions additional source-owned assertions
     */
    public JwtIssueRequest(UUID subject, String sessionId, String tokenId, Instant issuedAt, Instant notBefore,
            Instant expiresAt, Optional<String> principalIssuer, Map<String, String> assertions) {
        this(Objects.requireNonNull(subject, "subject").toString(), Optional.of(sessionId), tokenId, issuedAt,
            notBefore, expiresAt, principalIssuer, assertions);
    }

    /** Service-principal issuance: deployment subject without a user session. */
    public static JwtIssueRequest service(ServiceIdentity identity, String tokenId, Instant issuedAt,
            Instant notBefore, Instant expiresAt) {
        Objects.requireNonNull(identity, "identity");
        return new JwtIssueRequest(identity.deployment(), Optional.empty(), tokenId, issuedAt, notBefore, expiresAt,
            Optional.empty(), Map.of());
    }

    private static void requireCredentialText(String value, String field) {
        Objects.requireNonNull(value, field);
        if (!JwtCredentialClaims.isValidRequiredString(value)) {
            throw new IllegalArgumentException(field + " must be nonblank and at most 256 characters long");
        }
    }

    private static void requireText(String value, String field) {
        Objects.requireNonNull(value, field);
        if (value.isBlank()) {
            throw new IllegalArgumentException(field + " must not be blank");
        }
    }
}

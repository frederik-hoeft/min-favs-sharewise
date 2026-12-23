package de.hsh.favs.sharewise.shared.infra.security;

import de.hsh.favs.sharewise.shared.infra.claims.AuthorizationCredential;
import de.hsh.favs.sharewise.shared.infra.claims.Claim;
import de.hsh.favs.sharewise.shared.infra.claims.ClaimOrigin;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtClaimsSet;

/**
 * Validates and translates typed JWT claims for one trusted source profile.
 *
 * <p>Issuance enforces the profile lifetime exactly. Verification then applies clock skew
 * so a still-valid compact is not rejected for a few seconds of skew, while an expired
 * token cannot be revived by constructing a signer.
 */
final class JwtCredentialClaims {
    static final Set<String> RESERVED_CLAIMS = Set.of(
        "iss", "sub", "aud", "iat", "nbf", "exp", "jti", "sid", "principal_iss", "principal_sid");
    private static final Set<String> METADATA_CLAIMS = Set.of("iss", "aud", "iat", "nbf", "exp", "jti");
    private static final int MAX_REQUIRED_STRING_LENGTH = 256;

    private final JwtCredentialProfile profile;
    private final Clock clock;

    JwtCredentialClaims(JwtCredentialProfile profile, Clock clock) {
        this.profile = Objects.requireNonNull(profile, "profile");
        this.clock = Objects.requireNonNull(clock, "clock");
    }

    JwtClaimsSet issue(JwtIssueRequest request) {
        Objects.requireNonNull(request, "request");
        validateBinding(request);
        validateLifetime(request.issuedAt(), request.notBefore(), request.expiresAt());
        JwtClaimsSet.Builder claims = JwtClaimsSet.builder()
            .issuer(profile.issuer())
            .subject(request.subject())
            .audience(List.copyOf(profile.audiences()))
            .issuedAt(request.issuedAt())
            .notBefore(request.notBefore())
            .expiresAt(request.expiresAt())
            .id(request.tokenId());
        switch (profile.kind()) {
            case PRIMARY -> claims.claim("sid", request.sessionId().orElseThrow());
            case SUBORDINATE -> {
                claims.claim("principal_iss", request.principalIssuer().orElseThrow());
                claims.claim("principal_sid", request.sessionId().orElseThrow());
            }
            case SERVICE -> ServiceIdentity.principalFromIssuer(profile.issuer());
        }
        request.assertions().forEach(claims::claim);
        return claims.build();
    }

    private void validateBinding(JwtIssueRequest request) {
        boolean userSession = request.sessionId().isPresent();
        boolean subordinate = request.principalIssuer().isPresent();
        switch (profile.kind()) {
            case PRIMARY -> {
                if (!userSession || subordinate) {
                    throw new IllegalArgumentException("JWT binding does not match profile kind");
                }
            }
            case SUBORDINATE -> {
                if (!userSession || !subordinate) {
                    throw new IllegalArgumentException("JWT binding does not match profile kind");
                }
            }
            case SERVICE -> {
                if (userSession || subordinate) {
                    throw new IllegalArgumentException("JWT binding does not match profile kind");
                }
                ServiceIdentity.principalFromIssuer(profile.issuer());
            }
        }
    }

    VerifiedJwtCredentialCandidate accept(Jwt jwt) {
        Map<String, Object> claims = jwt.getClaims();
        requireIssuerAndAudience(claims);
        SubjectBinding binding = parseSubjectBinding(claims);
        String tokenId = requiredString(claims.get("jti"));
        Instant issuedAt = Objects.requireNonNull(jwt.getIssuedAt());
        Instant notBefore = Objects.requireNonNull(jwt.getNotBefore());
        Instant expiresAt = Objects.requireNonNull(jwt.getExpiresAt());
        validateLifetime(issuedAt, notBefore, expiresAt);
        Instant now = clock.instant();
        Duration skew = profile.clockSkew();
        // nbf/iat may be slightly in the future; exp may be slightly in the past. Equality at
        // exp+skew is already expired so a token cannot be used at the instant it ends.
        if (now.isBefore(issuedAt.minus(skew)) || now.isBefore(notBefore.minus(skew))
            || !now.isBefore(expiresAt.plus(skew))) {
            throw new JwtCredentialException();
        }
        CredentialSubject subject = binding.subject();
        Optional<String> principalIssuer = binding.principalIssuer();
        String originSubject = switch (subject) {
            case CredentialSubject.Service service -> service.identity().deployment();
            case CredentialSubject.User user -> user.userId().toString();
        };
        ClaimOrigin origin = new ClaimOrigin(profile.issuer(), profile.name(),
            profile.audiences(), Optional.of(originSubject), Optional.of(tokenId),
            Optional.of(issuedAt), Optional.of(notBefore), Optional.of(expiresAt));
        List<Claim> translated = new ArrayList<>();
        Set<String> scalarClaims = new HashSet<>();
        // JSON object member order is not significant; preserve repeated array element order.
        claims.entrySet().stream().sorted(Map.Entry.comparingByKey()).forEach(entry -> {
            if (METADATA_CLAIMS.contains(entry.getKey())) {
                return;
            }
            if (entry.getValue() instanceof String value) {
                translated.add(new Claim(entry.getKey(), value, origin));
                scalarClaims.add(entry.getKey());
            } else if (entry.getValue() instanceof List<?> values
                && values.stream().allMatch(String.class::isInstance)) {
                for (Object value : values) {
                    translated.add(new Claim(entry.getKey(), (String) value, origin));
                }
            } else {
                throw new JwtCredentialException();
            }
        });
        return new VerifiedJwtCredentialCandidate(new AuthorizationCredential(origin, translated),
            profile, subject, principalIssuer, scalarClaims);
    }

    private void requireIssuerAndAudience(Map<String, Object> claims) {
        // Audience is an exact set, not a subset: extra audiences would let a token target
        // a destination this profile did not authorize.
        if (!profile.issuer().equals(claims.get("iss"))
            || !(claims.get("aud") instanceof List<?> audienceList)
            || !audienceList.stream().allMatch(String.class::isInstance)
            || audienceList.size() != profile.audiences().size()
            || !new HashSet<>(audienceList).equals(profile.audiences())) {
            throw new JwtCredentialException();
        }
    }

    private SubjectBinding parseSubjectBinding(Map<String, Object> claims) {
        // Binding claims are exclusive per kind so a Service JWT cannot carry a user session
        // and a primary cannot masquerade as a subordinate membership token.
        if (profile.kind() == JwtCredentialProfile.Kind.SERVICE) {
            if (claims.containsKey("sid") || claims.containsKey("principal_iss")
                || claims.containsKey("principal_sid")) {
                throw new JwtCredentialException();
            }
            try {
                String principal = ServiceIdentity.principalFromIssuer(profile.issuer());
                String deployment = JwtSignerName.requireIdentifier(requiredString(claims.get("sub")), "deployment");
                return new SubjectBinding(new CredentialSubject.Service(new ServiceIdentity(principal, deployment)),
                    Optional.empty());
            } catch (IllegalArgumentException invalid) {
                throw new JwtCredentialException();
            }
        }
        UUID userId = parseUuid(claims.get("sub"));
        if (profile.kind() == JwtCredentialProfile.Kind.PRIMARY) {
            if (claims.containsKey("principal_iss") || claims.containsKey("principal_sid")) {
                throw new JwtCredentialException();
            }
            return new SubjectBinding(new CredentialSubject.User(userId, requiredString(claims.get("sid"))),
                Optional.empty());
        }
        if (claims.containsKey("sid")) {
            throw new JwtCredentialException();
        }
        return new SubjectBinding(new CredentialSubject.User(userId, requiredString(claims.get("principal_sid"))),
            Optional.of(requiredString(claims.get("principal_iss"))));
    }

    private record SubjectBinding(CredentialSubject subject, Optional<String> principalIssuer) { }

    private void validateLifetime(Instant issuedAt, Instant notBefore, Instant expiresAt) {
        if (!expiresAt.isAfter(issuedAt) || !expiresAt.isAfter(notBefore)
            || Duration.between(issuedAt, expiresAt).compareTo(profile.maximumLifetime()) > 0) {
            throw new IllegalArgumentException("JWT lifetime is outside configured profile limits");
        }
    }

    private static UUID parseUuid(Object value) {
        String text = requiredString(value);
        UUID uuid = UUID.fromString(text);
        if (!uuid.toString().equals(text)) {
            throw new JwtCredentialException();
        }
        return uuid;
    }

    /**
     * Checks the common string-claim bound used by issuance and verification.
     *
     * @param text candidate required claim value
     * @return whether the text is nonblank and within the accepted length
     */
    static boolean isValidRequiredString(String text) {
        return text != null && !text.isBlank() && text.length() <= MAX_REQUIRED_STRING_LENGTH;
    }

    private static String requiredString(Object value) {
        if (!(value instanceof String text) || !isValidRequiredString(text)) {
            throw new JwtCredentialException();
        }
        return text;
    }
}

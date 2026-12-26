package de.hsh.favs.sharewise.shared.infra.security;

import com.nimbusds.jwt.SignedJWT;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Selects a configured Service JWT profile from untrusted issuer, type and
 * audience hints, then fully verifies.
 */
public final class ServiceCredentialVerifier {
    public static final int MAX_HTTP_SERVICE_TOKEN_LENGTH = 4096;
    public static final String TOKEN_TYPE = "sw-service+jwt";

    private final Map<ProfileKey, JwtCredentialCodec> codecs;

    public ServiceCredentialVerifier(List<JwtCredentialCodec> registered) {
        Map<ProfileKey, JwtCredentialCodec> byHint = new HashMap<>();
        for (JwtCredentialCodec codec : registered) {
            JwtCredentialProfile profile = Objects.requireNonNull(codec, "codec").profile();
            if (profile.kind() != JwtCredentialProfile.Kind.SERVICE
                    || !TOKEN_TYPE.equals(profile.tokenType())
                    || profile.maximumTokenLength() > MAX_HTTP_SERVICE_TOKEN_LENGTH
                    || byHint.putIfAbsent(new ProfileKey(profile.issuer(), profile.audiences()), codec) != null) {
                throw new IllegalStateException("Ambiguous or invalid inbound Service JWT profile");
            }
        }
        if (byHint.isEmpty()) {
            throw new IllegalStateException("Inbound Service JWT verification requires at least one profile");
        }
        this.codecs = Map.copyOf(byHint);
    }

    public VerifiedJwtCredentialCandidate verify(String token) {
        if (token == null || token.length() > MAX_HTTP_SERVICE_TOKEN_LENGTH) {
            throw new JwtCredentialException();
        }
        JwtCredentialCodec codec;
        try {
            SignedJWT parsed = SignedJWT.parse(token);
            String type = parsed.getHeader().getType() == null ? null : parsed.getHeader().getType().getType();
            if (!TOKEN_TYPE.equals(type)) {
                throw new JwtCredentialException();
            }
            List<String> audience = parsed.getJWTClaimsSet().getAudience();
            if (audience == null || audience.isEmpty() || audience.stream().anyMatch(Objects::isNull)) {
                throw new JwtCredentialException();
            }
            codec = codecs.get(new ProfileKey(parsed.getJWTClaimsSet().getIssuer(), Set.copyOf(audience)));
        } catch (JwtCredentialException rejected) {
            throw rejected;
        } catch (Exception invalid) {
            throw new JwtCredentialException();
        }
        if (codec == null) {
            throw new JwtCredentialException();
        }
        VerifiedJwtCredentialCandidate candidate = codec.verify(token);
        if (candidate.kind() != JwtCredentialProfile.Kind.SERVICE) {
            throw new JwtCredentialException();
        }
        return candidate;
    }

    private record ProfileKey(String issuer, Set<String> audiences) {
        private ProfileKey {
            audiences = Set.copyOf(audiences);
        }
    }
}

package de.hsh.favs.sharewise.shared.infra.security;

import com.nimbusds.jose.JOSEObjectType;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.ECDSASigner;
import com.nimbusds.jose.crypto.ECDSAVerifier;
import com.nimbusds.jose.util.Base64;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import java.security.cert.X509Certificate;
import java.security.interfaces.ECPublicKey;
import java.text.ParseException;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtClaimsSet;

/**
 * ES256 JWS strategy that trusts a Credential Signing CA and certified signer purpose.
 *
 * <p>Tokens carry a leaf-first {@code x5c} chain. Verification uses PKIX path
 * validation against configured anchors, then the leaf public key. Embedded
 * JWKs, remote key URLs and TLS certificates are rejected.
 */
public final class PkixJwtSignatureService implements JwtSignatureService {
    /** ES256 compact JWS may carry only algorithm, type and leaf-first x5c. */
    private static final Set<String> ACCEPTED_HEADERS = Set.of("alg", "typ", "x5c");
    private static final int MAX_TOKEN_LENGTH = JwtCredentialProfile.ABSOLUTE_MAXIMUM_TOKEN_LENGTH;

    private static final Set<String> REGISTERED_CLAIM_NAMES = Set.copyOf(JWTClaimsSet.getRegisteredNames());

    private final PkixTrust trust;
    private final Optional<SigningMaterial> signing;
    private final Clock clock;
    private final CertificateValidationCache cache;
    private final Instant signingPathNotBefore;
    private final Instant signingPathNotAfter;

    public PkixJwtSignatureService(PkixTrust trust, Clock clock) {
        this(trust, Optional.empty(), clock);
    }

    public PkixJwtSignatureService(PkixTrust trust, SigningMaterial signing, Clock clock) {
        this(trust, Optional.of(signing), clock);
    }

    private PkixJwtSignatureService(PkixTrust trust, Optional<SigningMaterial> signing, Clock clock) {
        this.trust = Objects.requireNonNull(trust, "trust");
        this.signing = Objects.requireNonNull(signing, "signing");
        this.clock = Objects.requireNonNull(clock, "clock");
        this.cache = new CertificateValidationCache();
        if (signing.isPresent()) {
            SigningMaterial material = signing.get();
            if (!trust.policy().matches(material.signer())) {
                throw new IllegalArgumentException("Signing material does not match the verification policy");
            }
            CertificateValidationCache.Validated validated;
            try {
                validated = PkixPathValidator.validate(material.chain(), trust, clock.instant());
            } catch (JwtCredentialException invalid) {
                throw new IllegalStateException("JWT signing material is unavailable", invalid);
            }
            this.signingPathNotBefore = validated.notBefore();
            this.signingPathNotAfter = validated.notAfter();
        } else {
            this.signingPathNotBefore = null;
            this.signingPathNotAfter = null;
        }
    }

    /** Certified signer of the active signing snapshot, if this service can sign. */
    public Optional<JwtSignerName> signer() {
        return signing.map(SigningMaterial::signer);
    }

    @Override
    public String sign(String tokenType, JwtClaimsSet claims) {
        Objects.requireNonNull(tokenType, "tokenType");
        Objects.requireNonNull(claims, "claims");
        SigningMaterial material = signing.orElseThrow(() ->
            new IllegalStateException("JWT signature service is verification-only"));
        bindIssuedServiceIdentity(material.signer(), claims);
        Instant now = clock.instant();
        Instant expires = Objects.requireNonNull(claims.getExpiresAt(), "expiresAt");
        if (now.isBefore(signingPathNotBefore) || !now.isBefore(signingPathNotAfter)
            || !expires.isBefore(signingPathNotAfter.plusNanos(1))) {
            throw new IllegalStateException("Signing certificate cannot cover the requested JWT lifetime");
        }
        try {
            List<Base64> x5c = new ArrayList<>();
            for (X509Certificate certificate : material.x5c()) {
                x5c.add(Base64.encode(certificate.getEncoded()));
            }
            JWSHeader header = new JWSHeader.Builder(JWSAlgorithm.ES256)
                .type(new JOSEObjectType(tokenType))
                .x509CertChain(x5c)
                .build();
            SignedJWT jwt = new SignedJWT(header, nimbusClaims(claims));
            jwt.sign(new ECDSASigner(material.privateKey()));
            String token = jwt.serialize();
            if (token.length() > MAX_TOKEN_LENGTH) {
                throw new IllegalArgumentException("JWT payload exceeds configured size limit");
            }
            return token;
        } catch (IllegalArgumentException | IllegalStateException failure) {
            throw failure;
        } catch (Exception failure) {
            throw new IllegalStateException("JWT signing failed", failure);
        }
    }

    @Override
    public Jwt verify(String token, String expectedType) {
        try {
            if (token == null || token.length() > MAX_TOKEN_LENGTH || !CompactJws.isCanonical(token)) {
                throw new JwtCredentialException();
            }
            SignedJWT parsed = SignedJWT.parse(token);
            JWSHeader header = parsed.getHeader();
            Map<String, Object> headers = header.toJSONObject();
            // ES256 + typed header + leaf-first x5c only. Other header names (jku/jwk/x5u/crit/kid)
            // would move trust off the mounted Credential Signing CA.
            if (!JWSAlgorithm.ES256.equals(header.getAlgorithm())
                || header.getType() == null
                || !expectedType.equals(header.getType().toString())
                || !ACCEPTED_HEADERS.equals(headers.keySet())
                || header.getX509CertChain() == null || header.getX509CertChain().isEmpty()) {
                throw new JwtCredentialException();
            }
            List<String> encoded = new ArrayList<>();
            for (Base64 value : header.getX509CertChain()) {
                encoded.add(value.toString());
            }
            List<X509Certificate> chain = PkixCertificates.parseX5c(encoded);
            Instant now = clock.instant();
            String cacheKey = CertificateValidationCache.key(chain, trust);
            CertificateValidationCache.Validated validated = cache.get(cacheKey, now)
                .orElseGet(() -> {
                    CertificateValidationCache.Validated result = PkixPathValidator.validate(chain, trust, now);
                    cache.put(cacheKey, result, now);
                    return result;
                });
            if (!(validated.leaf().getPublicKey() instanceof ECPublicKey publicKey)
                || !parsed.verify(new ECDSAVerifier(publicKey))) {
                throw new JwtCredentialException();
            }
            bindServiceIdentity(parsed, validated.signer());
            return toSpringJwt(token, parsed);
        } catch (JwtCredentialException failure) {
            throw failure;
        } catch (Exception failure) {
            throw new JwtCredentialException();
        }
    }

    private void bindIssuedServiceIdentity(JwtSignerName signer, JwtClaimsSet claims) {
        Optional<String> principal = trust.policy().servicePrincipal();
        if (principal.isEmpty()) {
            return;
        }
        Object issuer = claims.getClaims().get("iss");
        if (issuer == null
            || !principal.get().equals(signer.purpose())
            || !principal.get().equals(ServiceIdentity.principalFromIssuer(issuer.toString()))
            || !signer.deployment().equals(claims.getSubject())) {
            throw new IllegalArgumentException("Service JWT identity does not match the signing certificate");
        }
    }

    private void bindServiceIdentity(SignedJWT parsed, JwtSignerName signer) throws ParseException {
        Optional<String> principal = trust.policy().servicePrincipal();
        if (principal.isEmpty()) {
            return;
        }
        JWTClaimsSet claims = parsed.getJWTClaimsSet();
        try {
            if (!signer.purpose().equals(principal.get())
                || !principal.get().equals(ServiceIdentity.principalFromIssuer(claims.getIssuer()))
                || !signer.deployment().equals(claims.getSubject())) {
                throw new JwtCredentialException();
            }
        } catch (IllegalArgumentException invalid) {
            throw new JwtCredentialException();
        }
    }

    private static JWTClaimsSet nimbusClaims(JwtClaimsSet claims) {
        JWTClaimsSet.Builder builder = new JWTClaimsSet.Builder()
            .issuer(Objects.requireNonNull(claims.getClaims().get("iss")).toString())
            .subject(claims.getSubject())
            .audience(claims.getAudience())
            .issueTime(Date.from(Objects.requireNonNull(claims.getIssuedAt(), "issuedAt")))
            .notBeforeTime(Date.from(Objects.requireNonNull(claims.getNotBefore(), "notBefore")))
            .expirationTime(Date.from(Objects.requireNonNull(claims.getExpiresAt(), "expiresAt")))
            .jwtID(claims.getId());
        for (Map.Entry<String, Object> entry : claims.getClaims().entrySet()) {
            if (REGISTERED_CLAIM_NAMES.contains(entry.getKey())) {
                continue;
            }
            builder.claim(entry.getKey(), entry.getValue());
        }
        return builder.build();
    }

    private static Jwt toSpringJwt(String token, SignedJWT parsed) throws ParseException {
        JWTClaimsSet claims = parsed.getJWTClaimsSet();
        Map<String, Object> headers = new LinkedHashMap<>();
        parsed.getHeader().toJSONObject().forEach(headers::put);
        Jwt.Builder jwt = Jwt.withTokenValue(token).headers(map -> map.putAll(headers));
        Date issued = claims.getIssueTime();
        Date expires = claims.getExpirationTime();
        Date notBefore = claims.getNotBeforeTime();
        if (issued != null) {
            jwt.issuedAt(issued.toInstant());
        }
        if (expires != null) {
            jwt.expiresAt(expires.toInstant());
        }
        if (notBefore != null) {
            jwt.notBefore(notBefore.toInstant());
        }
        claims.getClaims().forEach((name, value) -> {
            if (!"iat".equals(name) && !"exp".equals(name) && !"nbf".equals(name)) {
                jwt.claim(name, value);
            }
        });
        return jwt.build();
    }
}

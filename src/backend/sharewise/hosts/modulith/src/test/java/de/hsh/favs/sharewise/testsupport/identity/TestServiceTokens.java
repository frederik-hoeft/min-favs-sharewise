package de.hsh.favs.sharewise.testsupport.identity;

import de.hsh.favs.sharewise.finance.internal.events.FinanceProjectionProtocol;
import de.hsh.favs.sharewise.groups.protocol.GroupMembershipVerificationProtocol;
import de.hsh.favs.sharewise.identity.protocol.IamIdentityVerificationProtocol;
import de.hsh.favs.sharewise.shared.infra.security.JwtCredentialCodec;
import de.hsh.favs.sharewise.shared.infra.security.JwtCredentialProfile;
import de.hsh.favs.sharewise.shared.infra.security.JwtIssueRequest;
import de.hsh.favs.sharewise.shared.infra.security.JwtSignerName;
import de.hsh.favs.sharewise.shared.infra.security.JwtSignerPolicy;
import de.hsh.favs.sharewise.shared.infra.security.PkixJwtSignatureService;
import de.hsh.favs.sharewise.shared.infra.security.ServiceCredentialVerifier;
import de.hsh.favs.sharewise.shared.infra.security.ServiceIdentity;
import de.hsh.favs.sharewise.testsupport.security.CredentialCertificates;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Test-signed Service JWTs aligned with {@link TestAccessTokens}' clock and API audience.
 */
public final class TestServiceTokens {
    public static final String GROUPS = "groups";
    public static final String FINANCE = "finance";
    public static final String MESSAGING_GATEWAY = "finance-messaging-gateway";
    public static final String GROUPS_DEPLOYMENT = "groups-main";
    public static final String FINANCE_DEPLOYMENT = "finance-shard-0";
    public static final String GATEWAY_DEPLOYMENT = "finance-messaging-gateway-main";
    public static final String API_AUDIENCE = "sw-api-v1";

    private static final Instant CERT_NBF = TestAccessTokens.NOW.minus(Duration.ofDays(1));
    private static final Instant CERT_EXP = TestAccessTokens.NOW.plus(Duration.ofDays(400));
    private static final CredentialCertificates.Authority CA = CredentialCertificates.credentialCa(CERT_NBF, CERT_EXP);
    private static final Map<String, CredentialCertificates.Issued> LEAVES = new ConcurrentHashMap<>();

    private TestServiceTokens() {
    }

    public static ServiceIdentity groups() {
        return new ServiceIdentity(GROUPS, GROUPS_DEPLOYMENT);
    }

    public static ServiceIdentity finance() {
        return new ServiceIdentity(FINANCE, FINANCE_DEPLOYMENT);
    }

    public static ServiceIdentity messagingGateway() {
        return new ServiceIdentity(MESSAGING_GATEWAY, GATEWAY_DEPLOYMENT);
    }

    public static String token(ServiceIdentity identity) {
        return token(identity, API_AUDIENCE);
    }

    public static String token(ServiceIdentity identity, String audience) {
        return token(signer(identity.principal(), audience), identity, TestAccessTokens.NOW);
    }

    /** Correctly signed, but its lifetime ended before the verifier's clock. */
    public static String expiredToken(ServiceIdentity identity, String audience) {
        return token(signer(identity.principal(), audience), identity, TestAccessTokens.NOW.minusSeconds(300));
    }

    /** Valid in every claim, but signed under a CA the verifier does not trust. */
    public static String untrustedToken(ServiceIdentity identity, String audience) {
        CredentialCertificates.Authority foreign = CredentialCertificates.credentialCa(CERT_NBF, CERT_EXP);
        CredentialCertificates.Issued leaf = CredentialCertificates.issue(foreign,
            JwtSignerName.service(identity.principal(), identity.deployment()), CERT_NBF, CERT_EXP);
        PkixJwtSignatureService signature = leaf.signer(
            foreign.trust(JwtSignerPolicy.service(identity.principal())), TestAccessTokens.CLOCK);
        return token(new JwtCredentialCodec(profile(identity.principal(), audience), signature, TestAccessTokens.CLOCK),
            identity, TestAccessTokens.NOW);
    }

    private static String token(JwtCredentialCodec signer, ServiceIdentity identity, Instant now) {
        return signer.sign(JwtIssueRequest.service(identity, UUID.randomUUID().toString(),
            now.minusSeconds(1), now.minusSeconds(1), now.plusSeconds(30)));
    }

    public static String bearer(ServiceIdentity identity) {
        return "Bearer " + token(identity);
    }

    public static String bearer(ServiceIdentity identity, String audience) {
        return "Bearer " + token(identity, audience);
    }

    public static ServiceCredentialVerifier verifier() {
        List<JwtCredentialCodec> codecs = new ArrayList<>();
        List<String> audiences = List.of(API_AUDIENCE, IamIdentityVerificationProtocol.AUDIENCE,
            GroupMembershipVerificationProtocol.AUDIENCE, FinanceProjectionProtocol.AUDIENCE);
        for (String principal : List.of(GROUPS, FINANCE, MESSAGING_GATEWAY)) {
            for (String audience : audiences) {
                codecs.add(new JwtCredentialCodec(profile(principal, audience), trustOnly(principal),
                    TestAccessTokens.CLOCK));
            }
        }
        return new ServiceCredentialVerifier(codecs);
    }

    public static JwtCredentialCodec signer(String principal) {
        return signer(principal, API_AUDIENCE);
    }

    public static JwtCredentialCodec signer(String principal, String audience) {
        CredentialCertificates.Issued issued = leaf(principal);
        PkixJwtSignatureService signature = issued.signer(
            CA.trust(JwtSignerPolicy.service(principal)), TestAccessTokens.CLOCK);
        return new JwtCredentialCodec(profile(principal, audience), signature, TestAccessTokens.CLOCK);
    }

    private static PkixJwtSignatureService trustOnly(String principal) {
        return new PkixJwtSignatureService(CA.trust(JwtSignerPolicy.service(principal)),
            TestAccessTokens.CLOCK);
    }

    private static JwtCredentialProfile profile(String principal, String audience) {
        return new JwtCredentialProfile("service", ServiceIdentity.ISSUER_PREFIX + principal,
            ServiceCredentialVerifier.TOKEN_TYPE, Set.of(audience), JwtCredentialProfile.Kind.SERVICE, Set.of(),
            Duration.ofSeconds(60), Duration.ofSeconds(5), ServiceCredentialVerifier.MAX_HTTP_SERVICE_TOKEN_LENGTH);
    }

    private static CredentialCertificates.Issued leaf(String principal) {
        return LEAVES.computeIfAbsent(principal, name -> CredentialCertificates.issue(CA,
            JwtSignerName.service(name, deployment(name)), CERT_NBF, CERT_EXP));
    }

    private static String deployment(String principal) {
        return switch (principal) {
            case GROUPS -> GROUPS_DEPLOYMENT;
            case FINANCE -> FINANCE_DEPLOYMENT;
            case MESSAGING_GATEWAY -> GATEWAY_DEPLOYMENT;
            default -> throw new IllegalArgumentException(principal);
        };
    }
}

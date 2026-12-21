package de.hsh.favs.sharewise.groups.internal.authorization;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import de.hsh.favs.sharewise.shared.infra.security.JwtCredentialCodec;
import de.hsh.favs.sharewise.shared.infra.security.JwtCredentialException;
import de.hsh.favs.sharewise.shared.infra.security.JwtCredentialProfile;
import de.hsh.favs.sharewise.shared.infra.security.JwtIssueRequest;
import de.hsh.favs.sharewise.shared.infra.security.JwtSignerName;
import de.hsh.favs.sharewise.shared.infra.security.JwtSignerPolicy;
import de.hsh.favs.sharewise.shared.infra.security.SupplementaryCredentialVerifier;
import de.hsh.favs.sharewise.testsupport.security.CredentialCertificates;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

/** Exercises verification-only configuration and certificate-backed rotation. */
class GroupAttestationConfigurationTests {
    private static final String GROUP_ISSUER = "https://groups.sharewise.example";
    private static final String PRIMARY_ISSUER = "https://iam.sharewise.example";
    private static final String PREFIX = "sharewise.groups.attestation.";
    @TempDir Path directory;

    @Test
    void disabledConfigurationDoesNotEstablishGroupTrustAndEnabledWithoutKeysFailsClosed() {
        new ApplicationContextRunner().withUserConfiguration(GroupAttestationConfiguration.class, GroupAuthorizationClockConfiguration.class).run(context -> {
            assertNull(context.getStartupFailure());
            assertFalse(context.containsBean("groupMembershipVerifier"));
            assertFalse(context.containsBean("groupCredentialValidator"));
        });
        configured().run(context -> assertNotNull(context.getStartupFailure()));
    }

    @Test
    void configuredTrustIsVerificationOnlyWithBoundedDefaultProfile() {
        Instant notBefore = Instant.now().minus(Duration.ofDays(1));
        Instant notAfter = Instant.now().plus(Duration.ofDays(7));
        CredentialCertificates.Authority ca = CredentialCertificates.credentialCa(notBefore, notAfter);
        CredentialCertificates.Issued issued = CredentialCertificates.issue(ca, JwtSignerName.groupsMembership("groups-main"),
            notBefore, notAfter);
        List<String> properties = new ArrayList<>(CredentialCertificates.trustProperties(directory, "sharewise.groups.attestation",
            ca, issued, false));
        configured().withPropertyValues(properties.toArray(String[]::new)).run(context -> {
            assertNull(context.getStartupFailure());
            SupplementaryCredentialVerifier verifier = context.getBean(SupplementaryCredentialVerifier.class);
            JwtCredentialProfile profile = verifier.profile();
            assertEquals(Set.of("sw-api-v1"), profile.audiences());
            assertEquals(Set.of(new JwtCredentialProfile.Id(PRIMARY_ISSUER, "iam-access")), profile.trustedPrimaryProfiles());
            assertEquals(Duration.ofSeconds(120), profile.maximumLifetime());
            JwtIssueRequest request = request();
            JwtCredentialCodec signer = new JwtCredentialCodec(profile, issued.signer(
                ca.trust(JwtSignerPolicy.groupsMembership(), Duration.ofSeconds(15)), Clock.systemUTC()), Clock.systemUTC());
            assertEquals(UUID.fromString(request.subject()), verifier.verify(signer.sign(request)).userId());
            assertThrows(IllegalStateException.class, () -> context.getBean(GroupMembershipTrust.class).codec().sign(request));
            assertTrue(context.getBean(GroupAttestationSigning.class).codec().isEmpty());
        });
    }

    @Test
    void rotatingLeafUnderTheSameCaKeepsVerificationAndRejectsAForeignCa() {
        Instant notBefore = Instant.now().minus(Duration.ofDays(1));
        Instant notAfter = Instant.now().plus(Duration.ofDays(7));
        CredentialCertificates.Authority ca = CredentialCertificates.credentialCa(notBefore, notAfter);
        CredentialCertificates.Issued first = CredentialCertificates.issue(ca, JwtSignerName.groupsMembership("groups-main"),
            notBefore, notAfter);
        CredentialCertificates.Issued second = CredentialCertificates.issue(ca, JwtSignerName.groupsMembership("groups-main"),
            notBefore, notAfter);
        JwtIssueRequest request = request();
        JwtCredentialProfile profile = GroupMembershipTrust.profile(GROUP_ISSUER, "sw-api-v1",
            PRIMARY_ISSUER, Duration.ofSeconds(15));
        String firstToken = new JwtCredentialCodec(profile, first.signer(
            ca.trust(JwtSignerPolicy.groupsMembership(), Duration.ofSeconds(15)), Clock.systemUTC()), Clock.systemUTC())
            .sign(request);
        String secondToken = new JwtCredentialCodec(profile, second.signer(
            ca.trust(JwtSignerPolicy.groupsMembership(), Duration.ofSeconds(15)), Clock.systemUTC()), Clock.systemUTC())
            .sign(request);
        List<String> properties = new ArrayList<>(CredentialCertificates.trustProperties(directory, "sharewise.groups.attestation",
            ca, first, false));
        configured().withPropertyValues(properties.toArray(String[]::new)).run(context -> {
            SupplementaryCredentialVerifier verifier = context.getBean(SupplementaryCredentialVerifier.class);
            assertEquals(UUID.fromString(request.subject()), verifier.verify(firstToken).userId());
            assertEquals(UUID.fromString(request.subject()), verifier.verify(secondToken).userId());
        });
        CredentialCertificates.Authority other = CredentialCertificates.credentialCa(notBefore, notAfter);
        CredentialCertificates.Issued foreign = CredentialCertificates.issue(other, JwtSignerName.groupsMembership("groups-main"),
            notBefore, notAfter);
        String foreignToken = new JwtCredentialCodec(profile, foreign.signer(
            other.trust(JwtSignerPolicy.groupsMembership(), Duration.ofSeconds(15)), Clock.systemUTC()), Clock.systemUTC())
            .sign(request);
        configured().withPropertyValues(properties.toArray(String[]::new)).run(context ->
            assertThrows(JwtCredentialException.class, () -> context.getBean(SupplementaryCredentialVerifier.class)
                .verify(foreignToken)));
    }

    @Test
    void signingMaterialIssuesTokensTheLocalVerifierAccepts() {
        Instant notBefore = Instant.now().minus(Duration.ofDays(1));
        Instant notAfter = Instant.now().plus(Duration.ofDays(7));
        CredentialCertificates.Authority ca = CredentialCertificates.credentialCa(notBefore, notAfter);
        CredentialCertificates.Issued issued = CredentialCertificates.issue(ca, JwtSignerName.groupsMembership("groups-main"),
            notBefore, notAfter);
        List<String> properties = new ArrayList<>(CredentialCertificates.trustProperties(directory, "sharewise.groups.attestation",
            ca, issued, true));
        JwtIssueRequest request = request();
        configured().withPropertyValues(properties.toArray(String[]::new)).run(context -> {
            assertNull(context.getStartupFailure());
            String token = context.getBean(GroupAttestationSigning.class).codec().orElseThrow().sign(request);
            assertEquals(UUID.fromString(request.subject()),
                context.getBean(SupplementaryCredentialVerifier.class).verify(token).userId());
        });
    }

    private static ApplicationContextRunner configured() {
        return new ApplicationContextRunner().withUserConfiguration(GroupAttestationConfiguration.class, GroupAuthorizationClockConfiguration.class)
            .withPropertyValues(PREFIX + "enabled=true", PREFIX + "issuer=" + GROUP_ISSUER,
                PREFIX + "trusted-primary-issuer=" + PRIMARY_ISSUER);
    }

    private static JwtIssueRequest request() {
        Instant now = Instant.now();
        return new JwtIssueRequest(UUID.randomUUID(), UUID.randomUUID().toString(), UUID.randomUUID().toString(),
            now, now, now.plusSeconds(120), Optional.of(PRIMARY_ISSUER), Map.of("group_id", UUID.randomUUID().toString(), "role", "MEMBER"));
    }
}

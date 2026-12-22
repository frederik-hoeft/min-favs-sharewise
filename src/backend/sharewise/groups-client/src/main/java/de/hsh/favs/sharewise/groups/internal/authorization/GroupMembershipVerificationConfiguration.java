package de.hsh.favs.sharewise.groups.internal.authorization;

import de.hsh.favs.sharewise.shared.infra.security.JwtCredentialCodec;
import de.hsh.favs.sharewise.shared.infra.security.JwtCredentialProfile;
import de.hsh.favs.sharewise.shared.infra.security.JwtSignerName;
import de.hsh.favs.sharewise.shared.infra.security.JwtSignerPolicy;
import de.hsh.favs.sharewise.shared.infra.security.PkixCertificates;
import de.hsh.favs.sharewise.shared.infra.security.PkixJwtSignatureService;
import de.hsh.favs.sharewise.shared.infra.security.PkixTrust;
import de.hsh.favs.sharewise.shared.infra.security.SupplementaryCredentialVerifier;
import java.nio.file.Path;
import java.time.Clock;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** Explicitly provisioned public trust, independent of any signing arrangement. */
@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(prefix = "sharewise.groups.attestation", name = "enabled", havingValue = "true")
@EnableConfigurationProperties(GroupMembershipVerificationSettings.class)
class GroupMembershipVerificationConfiguration {
    @Bean
    GroupMembershipTrust groupMembershipTrust(GroupMembershipVerificationSettings settings,
            @Qualifier("groupAuthorizationClock") Clock clock) {
        if (settings.trustAnchorFile() == null || settings.trustAnchorFile().isBlank()
                || settings.issuer() == null || settings.trustedPrimaryIssuer() == null) {
            throw new IllegalStateException("Group membership JWT trust configuration is required");
        }
        JwtCredentialProfile profile = GroupMembershipTrust.profile(
            settings.issuer(), settings.audience(), settings.trustedPrimaryIssuer(), settings.clockSkew());
        PkixTrust trust = new PkixTrust(PkixCertificates.readPem(Path.of(settings.trustAnchorFile())),
            new JwtSignerPolicy(JwtSignerName.CATEGORY_GROUPS, JwtSignerName.PURPOSE_MEMBERSHIP));
        return new GroupMembershipTrust(new JwtCredentialCodec(profile,
            new PkixJwtSignatureService(trust, clock), clock), trust);
    }

    @Bean
    GroupCredentialValidator groupCredentialValidator(GroupMembershipTrust trust) {
        return new GroupCredentialValidator(trust);
    }

    @Bean
    SupplementaryCredentialVerifier groupMembershipVerifier(GroupMembershipTrust trust) {
        return new SupplementaryCredentialVerifier(trust.codec());
    }
}

package de.hsh.favs.sharewise.groups.internal.authorization;

import de.hsh.favs.sharewise.shared.infra.security.EcPemKeyLoader;
import de.hsh.favs.sharewise.shared.infra.security.Es256JwtSignatureService;
import de.hsh.favs.sharewise.shared.infra.security.JwtCredentialCodec;
import de.hsh.favs.sharewise.shared.infra.security.JwtCredentialProfile;
import de.hsh.favs.sharewise.shared.infra.security.JwtEcKey;
import de.hsh.favs.sharewise.shared.infra.security.SupplementaryCredentialVerifier;
import java.time.Clock;
import java.util.List;
import java.util.Optional;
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
        JwtCredentialProfile profile = GroupMembershipTrust.profile(settings.issuer(), settings.audience(),
            settings.trustedPrimaryIssuer(), settings.clockSkew());
        List<JwtEcKey> keys = settings.keys().stream()
            .map(key -> EcPemKeyLoader.verification(key.id(), key.publicKeyFile())).toList();
        return new GroupMembershipTrust(new JwtCredentialCodec(profile,
            new Es256JwtSignatureService(keys, Optional.empty()), clock), keys);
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

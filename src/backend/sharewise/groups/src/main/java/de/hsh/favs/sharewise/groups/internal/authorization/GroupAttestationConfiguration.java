package de.hsh.favs.sharewise.groups.internal.authorization;

import de.hsh.favs.sharewise.shared.infra.security.JwtCredentialCodec;
import de.hsh.favs.sharewise.shared.infra.security.JwtPemKeyConfiguration;
import java.time.Clock;
import java.util.Optional;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;

/** Uses the same profile and loaded trust as verification, with authority-only private material. */
@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(prefix = "sharewise.groups.attestation", name = "enabled", havingValue = "true")
@EnableConfigurationProperties(GroupAttestationSettings.class)
@Import(GroupMembershipVerificationConfiguration.class)
class GroupAttestationConfiguration {
    @Bean
    GroupAttestationSigning groupAttestationSigning(GroupAttestationSettings settings, GroupMembershipTrust trust,
            @Qualifier("groupAuthorizationClock") Clock clock) {
        if (settings.activeKeyId() == null) {
            if (settings.keys().stream().anyMatch(key -> key.privateKeyFile() != null && !key.privateKeyFile().isBlank())) {
                throw new IllegalStateException("Only the active JWT signing key may contain private material");
            }
            return new GroupAttestationSigning(Optional.empty());
        }
        JwtCredentialCodec codec = new JwtCredentialCodec(trust.codec().profile(),
            JwtPemKeyConfiguration.signing(trust.keys(), settings.keys().stream()
                .map(key -> new JwtPemKeyConfiguration.SigningKey(key.id(), key.privateKeyFile())).toList(),
                settings.activeKeyId()), clock);
        return new GroupAttestationSigning(Optional.of(codec));
    }
}

package de.hsh.favs.sharewise.groups.internal.authorization;

import de.hsh.favs.sharewise.shared.infra.security.JwtCredentialCodec;
import de.hsh.favs.sharewise.shared.infra.security.ReloadingJwtSigner;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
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
        if (settings.signingCertificateFile() == null || settings.signingCertificateFile().isBlank()
                || settings.signingKeyFile() == null || settings.signingKeyFile().isBlank()) {
            return new GroupAttestationSigning(Optional.empty());
        }
        JwtCredentialCodec codec = new JwtCredentialCodec(trust.codec().profile(),
            new ReloadingJwtSigner(trust.trust(), Path.of(settings.signingCertificateFile()),
                Path.of(settings.signingKeyFile()), Duration.ofMinutes(2), clock), clock);
        return new GroupAttestationSigning(Optional.of(codec));
    }
}

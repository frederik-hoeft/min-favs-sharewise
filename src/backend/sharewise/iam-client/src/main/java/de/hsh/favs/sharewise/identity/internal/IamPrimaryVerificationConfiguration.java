package de.hsh.favs.sharewise.identity.internal;

import de.hsh.favs.sharewise.shared.infra.security.EcPemKeyLoader;
import de.hsh.favs.sharewise.shared.infra.security.Es256JwtSignatureService;
import de.hsh.favs.sharewise.shared.infra.security.JwtCredentialCodec;
import de.hsh.favs.sharewise.shared.infra.security.JwtCredentialProfile;
import java.time.Clock;
import java.time.Duration;
import java.util.Optional;
import java.util.Set;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;

/** Trusted IAM verification without requiring or loading any private key material. */
@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(prefix = "sharewise.iam.auth", name = "enabled", havingValue = "true")
@EnableConfigurationProperties(IamPrimaryTrustSettings.class)
@Import(IamClockConfiguration.class)
public class IamPrimaryVerificationConfiguration {

    @Bean
    IamPrimaryTrust iamPrimaryTrust(IamPrimaryTrustSettings settings) {
        if (settings.issuer() == null || settings.issuer().isBlank()
                || settings.audience() == null || settings.audience().isBlank()
                || settings.keys() == null || settings.keys().isEmpty()) {
            throw new IllegalStateException("IAM primary JWT trust configuration is required");
        }
        JwtCredentialProfile profile = new JwtCredentialProfile(
            "iam-access", settings.issuer(), "sw-iam-access+jwt", Set.of(settings.audience()),
            JwtCredentialProfile.Kind.PRIMARY, Set.of(), settings.session().accessLifetime(),
            Duration.ofSeconds(30), IamCredentialVerifier.MAX_HTTP_ACCESS_TOKEN_LENGTH);
        return new IamPrimaryTrust(profile, settings.keys().stream()
            .map(key -> EcPemKeyLoader.verification(key.id(), key.publicKeyFile())).toList());
    }

    @Bean("iamPrimaryJwtCredentialCodec")
    JwtCredentialCodec iamPrimaryJwtCredentialCodec(IamPrimaryTrust trust,
            @Qualifier("iamClock") Clock clock) {
        return new JwtCredentialCodec(trust.profile(),
            new Es256JwtSignatureService(trust.keys(), Optional.empty()), clock);
    }
}

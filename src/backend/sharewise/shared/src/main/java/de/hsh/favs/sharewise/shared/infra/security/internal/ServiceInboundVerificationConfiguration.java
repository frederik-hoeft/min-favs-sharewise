package de.hsh.favs.sharewise.shared.infra.security.internal;

import de.hsh.favs.sharewise.shared.infra.security.JwtCredentialCodec;
import de.hsh.favs.sharewise.shared.infra.security.JwtCredentialProfile;
import de.hsh.favs.sharewise.shared.infra.security.JwtSignerPolicy;
import de.hsh.favs.sharewise.shared.infra.security.PkixCertificates;
import de.hsh.favs.sharewise.shared.infra.security.PkixJwtSignatureService;
import de.hsh.favs.sharewise.shared.infra.security.PkixTrust;
import de.hsh.favs.sharewise.shared.infra.security.ServiceCredentialVerifier;
import de.hsh.favs.sharewise.shared.infra.security.ServiceIdentity;
import java.nio.file.Path;
import java.security.cert.X509Certificate;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Verification-only inbound Service JWT profiles selected by the host.
 *
 * <p>This classpath never loads signing keys. Each principal gets its own codec
 * bound to the Credential Signing CA and that principal's certified SAN.
 */
@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(prefix = "sharewise.service.inbound", name = "enabled", havingValue = "true")
@EnableConfigurationProperties(ServiceInboundSettings.class)
public class ServiceInboundVerificationConfiguration {

    @Bean
    ServiceCredentialVerifier serviceCredentialVerifier(ServiceInboundSettings settings) {
        if (settings.audience() == null || settings.audience().isBlank()
                || settings.trustAnchorFile() == null || settings.trustAnchorFile().isBlank()
                || settings.principals().isEmpty()) {
            throw new IllegalStateException("Inbound Service JWT audience, trust anchor and principals are required");
        }
        Clock clock = Clock.systemUTC();
        List<X509Certificate> anchors = PkixCertificates.readPem(Path.of(settings.trustAnchorFile()));
        List<JwtCredentialCodec> codecs = new ArrayList<>();
        for (String principal : settings.principals()) {
            JwtSignerPolicy policy = JwtSignerPolicy.service(principal);
            String issuer = ServiceIdentity.ISSUER_PREFIX + policy.servicePrincipal().orElseThrow();
            JwtCredentialProfile profile = new JwtCredentialProfile(
                "service", issuer, ServiceCredentialVerifier.TOKEN_TYPE, Set.of(settings.audience()),
                JwtCredentialProfile.Kind.SERVICE, Set.of(), Duration.ofSeconds(60), Duration.ofSeconds(5),
                ServiceCredentialVerifier.MAX_HTTP_SERVICE_TOKEN_LENGTH);
            PkixTrust trust = new PkixTrust(anchors, policy);
            codecs.add(new JwtCredentialCodec(profile, new PkixJwtSignatureService(trust, clock), clock));
        }
        return new ServiceCredentialVerifier(codecs);
    }
}

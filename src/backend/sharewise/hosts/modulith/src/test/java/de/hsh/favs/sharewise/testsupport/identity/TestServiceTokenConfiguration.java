package de.hsh.favs.sharewise.testsupport.identity;

import de.hsh.favs.sharewise.shared.infra.security.ServiceCredentialVerifier;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;

/**
 * Explicitly imported test-only inbound Service JWT verification.
 *
 * <p>Import it only into contexts that leave production
 * {@code sharewise.service.inbound.enabled} unset, because that configuration
 * defines the same verifier bean when enabled.
 */
@TestConfiguration(proxyBeanMethods = false)
public class TestServiceTokenConfiguration {

    @Bean
    ServiceCredentialVerifier serviceCredentialVerifier() {
        return TestServiceTokens.verifier();
    }
}

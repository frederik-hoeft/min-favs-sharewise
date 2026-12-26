package de.hsh.favs.sharewise.identity.composition;

import de.hsh.favs.sharewise.identity.IdentityContext;
import de.hsh.favs.sharewise.identity.IdentityPort;
import de.hsh.favs.sharewise.identity.internal.remote.RemoteIdentityPort;
import de.hsh.favs.sharewise.identity.protocol.IamIdentityVerificationProtocol;
import de.hsh.favs.sharewise.shared.infra.http.InterServiceHttpClient;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Scope;

/**
 * Host-selected remote IAM identity port.
 *
 * <p>Import this instead of {@code IamLocalIdentityPortConfiguration} and set
 * {@code sharewise.iam.remote-identity.enabled=true}. The host must also
 * register a destination-scoped {@link InterServiceHttpClient} that includes
 * {@link IamIdentityVerificationProtocol#DESTINATION}.
 */
@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(prefix = "sharewise.iam.remote-identity", name = "enabled", havingValue = "true")
public class IamRemoteIdentityPortConfiguration {

    @Bean
    @Scope("operation")
    IdentityPort identityPort(IdentityContext identity, InterServiceHttpClient http) {
        return new RemoteIdentityPort(identity, http, IamIdentityVerificationProtocol.DESTINATION);
    }
}

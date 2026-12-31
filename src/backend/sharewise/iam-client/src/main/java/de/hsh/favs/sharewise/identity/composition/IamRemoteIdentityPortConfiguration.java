package de.hsh.favs.sharewise.identity.composition;

import de.hsh.favs.sharewise.identity.IdentityContext;
import de.hsh.favs.sharewise.identity.IdentityPort;
import de.hsh.favs.sharewise.identity.internal.remote.RemoteIdentityPort;
import de.hsh.favs.sharewise.identity.protocol.IamIdentityVerificationProtocol;
import de.hsh.favs.sharewise.shared.infra.http.InterServiceClient;
import de.hsh.favs.sharewise.shared.infra.http.InterServiceClientName;
import de.hsh.favs.sharewise.shared.infra.http.InterServiceHttpClient;
import java.util.Objects;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Scope;

/**
 * Host-selected remote IAM identity port.
 *
 * <p>Import this instead of {@code IamLocalIdentityPortConfiguration}.
 * The host must also register a destination-scoped {@link InterServiceHttpClient}
 * qualified as {@link InterServiceClientName#AUTHORITY} that includes
 * {@link IamIdentityVerificationProtocol#DESTINATION} and captures user
 * credentials for delegated calls. Missing HTTP client or destination fails at
 * composition, not on first call.
 */
@Configuration(proxyBeanMethods = false)
public class IamRemoteIdentityPortConfiguration {

    IamRemoteIdentityPortConfiguration(
            @InterServiceClient(InterServiceClientName.AUTHORITY) InterServiceHttpClient http) {
        Objects.requireNonNull(http, "http").requireDestination(IamIdentityVerificationProtocol.DESTINATION);
    }

    @Bean
    @Scope("operation")
    IdentityPort identityPort(
            IdentityContext identity,
            @InterServiceClient(InterServiceClientName.AUTHORITY) InterServiceHttpClient http) {
        return new RemoteIdentityPort(identity, http, IamIdentityVerificationProtocol.DESTINATION);
    }
}

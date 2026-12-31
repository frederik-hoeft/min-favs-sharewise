package de.hsh.favs.sharewise.groups.composition;

import de.hsh.favs.sharewise.groups.GroupAuthorizationPort;
import de.hsh.favs.sharewise.groups.internal.remote.RemoteGroupAuthorizationPort;
import de.hsh.favs.sharewise.groups.protocol.GroupMembershipVerificationProtocol;
import de.hsh.favs.sharewise.identity.IdentityContext;
import de.hsh.favs.sharewise.shared.infra.http.InterServiceClient;
import de.hsh.favs.sharewise.shared.infra.http.InterServiceClientName;
import de.hsh.favs.sharewise.shared.infra.http.InterServiceHttpClient;
import java.util.Objects;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Scope;

/**
 * Host-selected remote Group authorization port.
 *
 * <p>Import this instead of {@code GroupLocalAuthorizationPortConfiguration}.
 * The host must also register a destination-scoped {@link InterServiceHttpClient}
 * qualified as {@link InterServiceClientName#AUTHORITY} that includes
 * {@link GroupMembershipVerificationProtocol#DESTINATION} and captures user
 * credentials for delegated calls. Missing HTTP client or destination fails at
 * composition, not on first call.
 */
@Configuration(proxyBeanMethods = false)
public class GroupRemoteAuthorizationPortConfiguration {

    GroupRemoteAuthorizationPortConfiguration(
            @InterServiceClient(InterServiceClientName.AUTHORITY) InterServiceHttpClient http) {
        Objects.requireNonNull(http, "http").requireDestination(GroupMembershipVerificationProtocol.DESTINATION);
    }

    @Bean
    @Scope("operation")
    GroupAuthorizationPort groupAuthorizationPort(
            IdentityContext identity,
            @InterServiceClient(InterServiceClientName.AUTHORITY) InterServiceHttpClient http) {
        return new RemoteGroupAuthorizationPort(identity, http, GroupMembershipVerificationProtocol.DESTINATION);
    }
}

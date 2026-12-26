package de.hsh.favs.sharewise.groups.composition;

import de.hsh.favs.sharewise.groups.GroupAuthorizationPort;
import de.hsh.favs.sharewise.groups.internal.remote.RemoteGroupAuthorizationPort;
import de.hsh.favs.sharewise.groups.protocol.GroupMembershipVerificationProtocol;
import de.hsh.favs.sharewise.identity.IdentityContext;
import de.hsh.favs.sharewise.shared.infra.http.InterServiceHttpClient;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Scope;

/**
 * Host-selected remote Group authorization port.
 *
 * <p>Import this instead of {@code GroupLocalAuthorizationPortConfiguration} and set
 * {@code sharewise.groups.remote-authorization.enabled=true}. The host must also
 * register a destination-scoped {@link InterServiceHttpClient} that includes
 * {@link GroupMembershipVerificationProtocol#DESTINATION}.
 */
@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(prefix = "sharewise.groups.remote-authorization", name = "enabled", havingValue = "true")
public class GroupRemoteAuthorizationPortConfiguration {

    @Bean
    @Scope("operation")
    GroupAuthorizationPort groupAuthorizationPort(IdentityContext identity, InterServiceHttpClient http) {
        return new RemoteGroupAuthorizationPort(identity, http, GroupMembershipVerificationProtocol.DESTINATION);
    }
}

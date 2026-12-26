package de.hsh.favs.sharewise.groups.composition;

import de.hsh.favs.sharewise.groups.GroupAuthorizationPort;
import de.hsh.favs.sharewise.groups.internal.authorization.GroupCurrentMembershipVerification;
import de.hsh.favs.sharewise.groups.internal.authorization.LocalGroupAuthorizationPort;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Scope;

/**
 * Host-selected in-process Group authorization port.
 *
 * <p>The ordinary modulith imports this. Remote consumers import
 * {@link GroupRemoteAuthorizationPortConfiguration} instead. The Group
 * authority operation remains usable without either selection.
 */
@Configuration(proxyBeanMethods = false)
public class GroupLocalAuthorizationPortConfiguration {

    @Bean
    @Scope("operation")
    GroupAuthorizationPort groupAuthorizationPort(GroupCurrentMembershipVerification verification) {
        return new LocalGroupAuthorizationPort(verification);
    }
}

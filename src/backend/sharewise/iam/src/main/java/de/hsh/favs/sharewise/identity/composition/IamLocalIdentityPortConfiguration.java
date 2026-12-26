package de.hsh.favs.sharewise.identity.composition;

import de.hsh.favs.sharewise.identity.IdentityPort;
import de.hsh.favs.sharewise.identity.internal.verification.IamCurrentIdentityVerification;
import de.hsh.favs.sharewise.identity.internal.verification.LocalIdentityPort;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Scope;

/**
 * Host-selected in-process IAM identity port.
 *
 * <p>The ordinary modulith imports this. Remote consumers import
 * {@link IamRemoteIdentityPortConfiguration} instead. The IAM authority
 * operation remains usable without either selection.
 */
@Configuration(proxyBeanMethods = false)
public class IamLocalIdentityPortConfiguration {

    @Bean
    @Scope("operation")
    IdentityPort identityPort(IamCurrentIdentityVerification verification) {
        return new LocalIdentityPort(verification);
    }
}

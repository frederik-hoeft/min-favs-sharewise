package de.hsh.favs.sharewise.groups.internal.authorization;

import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;

@Configuration(proxyBeanMethods = false)
@Import({GroupAttestationConfiguration.class, GroupAttestationIssuer.class,
    GroupCurrentMembershipVerification.class})
public class GroupAuthorityAuthorizationConfiguration { }

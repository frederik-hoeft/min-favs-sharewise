package de.hsh.favs.sharewise.groups.internal.authorization;

import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;

@Configuration(proxyBeanMethods = false)
@Import({GroupAuthorizationClockConfiguration.class, GroupMembershipVerificationConfiguration.class,
    DefaultGroupAuthorizationContext.class})
public class GroupClientComponentsConfiguration { }

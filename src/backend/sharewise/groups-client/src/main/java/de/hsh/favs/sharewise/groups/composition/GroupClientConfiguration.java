package de.hsh.favs.sharewise.groups.composition;

import de.hsh.favs.sharewise.groups.internal.authorization.GroupClientComponentsConfiguration;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;

/** Groups membership verification and operation-scoped role interpretation. */
@Configuration(proxyBeanMethods = false)
@Import(GroupClientComponentsConfiguration.class)
public class GroupClientConfiguration { }

package de.hsh.favs.sharewise.groups.composition;

import de.hsh.favs.sharewise.groups.internal.authorization.GroupAuthorityAuthorizationConfiguration;
import org.springframework.boot.autoconfigure.AutoConfigurationExcludeFilter;
import org.springframework.boot.context.TypeExcludeFilter;
import org.springframework.context.annotation.ComponentScan;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.FilterType;
import org.springframework.context.annotation.Import;

/** Selects Groups authority services, local membership adapter, persistence and HTTP entry points. */
@Configuration(proxyBeanMethods = false)
@Import({GroupClientConfiguration.class, GroupAuthorityAuthorizationConfiguration.class})
@ComponentScan(basePackages = {
    "de.hsh.favs.sharewise.groups.api",
    "de.hsh.favs.sharewise.groups.internal.application",
    "de.hsh.favs.sharewise.groups.internal.events",
    "de.hsh.favs.sharewise.groups.internal.persistence"
}, excludeFilters = @ComponentScan.Filter(type = FilterType.CUSTOM,
    classes = {TypeExcludeFilter.class, AutoConfigurationExcludeFilter.class}))
public class GroupAuthorityConfiguration { }

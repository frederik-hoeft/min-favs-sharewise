package de.hsh.favs.sharewise.identity.composition;

import de.hsh.favs.sharewise.identity.internal.web.IamAuthorityWebConfiguration;
import org.springframework.boot.autoconfigure.AutoConfigurationExcludeFilter;
import org.springframework.boot.context.TypeExcludeFilter;
import org.springframework.context.annotation.ComponentScan;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.FilterType;
import org.springframework.context.annotation.Import;

/** Selects IAM authority services, local eligibility adapter, persistence and HTTP entry points. */
@Configuration(proxyBeanMethods = false)
@Import({IamClientConfiguration.class, IamAuthorityWebConfiguration.class})
@ComponentScan(basePackages = {
    "de.hsh.favs.sharewise.identity.internal.auth",
    "de.hsh.favs.sharewise.identity.internal.profile",
    "de.hsh.favs.sharewise.identity.internal.verification"
}, excludeFilters = @ComponentScan.Filter(type = FilterType.CUSTOM,
    classes = {TypeExcludeFilter.class, AutoConfigurationExcludeFilter.class}))
public class IamAuthorityConfiguration { }

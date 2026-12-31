package de.hsh.favs.sharewise.shared.composition;

import de.hsh.favs.sharewise.shared.infra.http.InterServiceHttpClientsConfiguration;
import org.springframework.boot.autoconfigure.AutoConfigurationExcludeFilter;
import org.springframework.boot.context.TypeExcludeFilter;
import org.springframework.context.annotation.ComponentScan;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.FilterType;

/** The shared technical capabilities selected by a relational application host. */
@Configuration(proxyBeanMethods = false)
@ComponentScan(basePackages = "de.hsh.favs.sharewise.shared.infra",
    excludeFilters = {
        @ComponentScan.Filter(type = FilterType.CUSTOM,
            classes = {TypeExcludeFilter.class, AutoConfigurationExcludeFilter.class}),
        @ComponentScan.Filter(type = FilterType.ASSIGNABLE_TYPE,
            classes = InterServiceHttpClientsConfiguration.class)
    })
public class SharedInfrastructureConfiguration {
}

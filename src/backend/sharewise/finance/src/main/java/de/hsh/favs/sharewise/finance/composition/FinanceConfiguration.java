package de.hsh.favs.sharewise.finance.composition;

import org.springframework.boot.autoconfigure.AutoConfigurationExcludeFilter;
import org.springframework.boot.context.TypeExcludeFilter;
import org.springframework.context.annotation.ComponentScan;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.FilterType;

/** Selects Finance operations, HTTP entry points, persistence and Group event consumers. */
@Configuration(proxyBeanMethods = false)
@ComponentScan(basePackages = "de.hsh.favs.sharewise.finance.internal",
    excludeFilters = @ComponentScan.Filter(type = FilterType.CUSTOM,
        classes = {TypeExcludeFilter.class, AutoConfigurationExcludeFilter.class}))
public class FinanceConfiguration { }

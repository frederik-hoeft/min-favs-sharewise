package de.hsh.favs.sharewise.brokerpublication.composition;

import org.springframework.context.annotation.ComponentScan;
import org.springframework.context.annotation.Configuration;

/**
 * Composes broker publication into a host (P9.3a). The scanned configuration is itself
 * conditional on {@code sharewise.messaging.broker.enabled=true}.
 */
@Configuration(proxyBeanMethods = false)
@ComponentScan(basePackages = "de.hsh.favs.sharewise.brokerpublication.internal")
public class BrokerPublicationCompositionConfiguration {
}

package de.hsh.favs.sharewise.shared.infra.identifiers.internal;

import de.hsh.favs.sharewise.shared.infra.identifiers.UuidV7Generator;
import java.time.Clock;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration(proxyBeanMethods = false)
class UuidV7Configuration {

    @Bean
    UuidV7Generator uuidV7Generator() {
        return new UuidV7Generator(Clock.systemUTC());
    }
}

package de.hsh.favs.sharewise.identity.internal;

import java.time.Clock;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** Shared IAM time source, also available independently of credential issuance. */
@Configuration(proxyBeanMethods = false)
public class IamClockConfiguration {
    // Qualifier-only: the event registry and other modules must not accidentally use IAM's clock.
    @Bean(name = "iamClock", defaultCandidate = false)
    Clock iamClock() {
        return Clock.systemUTC();
    }
}

package de.hsh.favs.sharewise.routing;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;

/** Stateless Finance Routing Gateway host (P9.6a). */
@SpringBootApplication
@ConfigurationPropertiesScan
public class FinanceRoutingGatewayApplication {

    public static void main(String[] args) {
        SpringApplication.run(FinanceRoutingGatewayApplication.class, args);
    }
}

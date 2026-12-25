package de.hsh.favs.sharewise.messaging;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;

/** Stateless Finance Messaging Gateway host (P9.6b). */
@SpringBootApplication
@ConfigurationPropertiesScan
public class FinanceMessagingGatewayApplication {

    public static void main(String[] args) {
        SpringApplication.run(FinanceMessagingGatewayApplication.class, args);
    }
}

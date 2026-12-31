package de.hsh.favs.sharewise.system;

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Objects;
import org.junit.jupiter.api.Test;

class ManagementListenerContractTests {

    @Test
    void hostPropertiesBindPrometheusOnPrivatePort9091() throws Exception {
        try (InputStream input = Objects.requireNonNull(
                getClass().getResourceAsStream("/application.properties"),
                "application.properties")) {
            String properties = new String(input.readAllBytes(), StandardCharsets.UTF_8);
            assertTrue(properties.contains("management.server.port=9091"));
            assertTrue(properties.contains("management.endpoints.web.exposure.include=prometheus"));
            assertTrue(properties.contains("management.endpoints.access.default=none"));
            assertTrue(properties.contains("management.endpoints.web.discovery.enabled=false"));
        }
    }
}

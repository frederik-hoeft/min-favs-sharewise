package de.hsh.favs.sharewise.system;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import de.hsh.favs.sharewise.ShareWiseApplication;
import de.hsh.favs.sharewise.testsupport.identity.TestAccessTokenConfiguration;
import de.hsh.favs.sharewise.testsupport.integration.IntegrationTestContext;
import de.hsh.favs.sharewise.testsupport.postgres.PostgresTestDatabase;
import de.hsh.favs.sharewise.testsupport.postgres.ProductionEntityScanConfiguration;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.Map;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.boot.web.server.servlet.context.ServletWebServerApplicationContext;

/**
 * Two-listener management contract: Prometheus is only on the private
 * management port, and the business listener keeps the existing health API.
 */
@Tag("e2e")
class ManagementMetricsE2E {

    @Test
    void prometheusIsPrivateToTheManagementListener() throws Exception {
        try (IntegrationTestContext fixture = IntegrationTestContext.startServlet(
                PostgresTestDatabase.ConnectionSettings.fromEnvironment(), database -> { }, Map.of(),
                ShareWiseApplication.class, ProductionEntityScanConfiguration.class,
                TestAccessTokenConfiguration.class);
             HttpClient client = HttpClient.newHttpClient()) {
            int businessPort = ((ServletWebServerApplicationContext) fixture.context()).getWebServer().getPort();
            Integer managementPort = fixture.context().getEnvironment().getProperty("local.management.port",
                    Integer.class);
            assertNotNull(managementPort, "local.management.port");
            assertTrue(managementPort.intValue() > 0);
            assertNotEquals(businessPort, managementPort.intValue());

            String business = "http://127.0.0.1:" + businessPort;
            String management = "http://127.0.0.1:" + managementPort;

            HttpResponse<String> health = get(client, business + "/api/system/v1/health");
            assertEquals(200, health.statusCode(), health.body());
            assertTrue(health.body().contains("\"status\":\"UP\""), health.body());

            HttpResponse<String> businessActuator = get(client, business + "/actuator/prometheus");
            assertTrue(businessActuator.statusCode() == 404 || businessActuator.statusCode() == 403,
                    businessActuator.body());
            assertFalse(containsPrometheusExposition(businessActuator.body()));

            HttpResponse<String> businessHealthOnActuator = get(client, business + "/actuator/health");
            assertTrue(businessHealthOnActuator.statusCode() == 404 || businessHealthOnActuator.statusCode() == 403);

            HttpResponse<String> scrape = get(client, management + "/actuator/prometheus");
            assertEquals(200, scrape.statusCode(), scrape.body());
            assertTrue(containsPrometheusExposition(scrape.body()), scrape.body());
            assertTrue(scrape.body().contains("jvm_memory_used_bytes"), scrape.body());
            assertTrue(scrape.body().contains("hikaricp_connections"), scrape.body());
            assertTrue(scrape.body().contains("process_uptime_seconds")
                    || scrape.body().contains("process_uptime"), scrape.body());

            HttpResponse<String> missingOnManagement = get(client, management + "/api/system/v1/health");
            assertEquals(404, missingOnManagement.statusCode(), missingOnManagement.body());
            assertFalse(missingOnManagement.body().contains("\"status\":\"UP\""));

            for (String path : new String[] {
                "/actuator",
                "/actuator/health",
                "/actuator/env",
                "/actuator/beans",
                "/actuator/loggers",
                "/actuator/threaddump",
                "/actuator/heapdump",
                "/actuator/metrics"
            }) {
                HttpResponse<String> hidden = get(client, management + path);
                assertTrue(hidden.statusCode() == 404 || hidden.statusCode() == 403, path + " " + hidden.statusCode());
            }

            String secretPath = "/api/not-a-route/secret-token-xyz-9f3a";
            HttpResponse<String> unknown = get(client, business + secretPath);
            assertEquals(404, unknown.statusCode());
            get(client, business + "/api/system/v1/health");
            HttpResponse<String> afterTraffic = get(client, management + "/actuator/prometheus");
            assertEquals(200, afterTraffic.statusCode(), afterTraffic.body());
            assertFalse(afterTraffic.body().contains("secret-token-xyz-9f3a"), afterTraffic.body());
            assertTrue(afterTraffic.body().contains("http_server_requests"), afterTraffic.body());
            assertTrue(afterTraffic.body().contains("/api/system/v1/health"), afterTraffic.body());
        }
    }

    private static boolean containsPrometheusExposition(String body) {
        return body.contains("# HELP") || body.contains("# TYPE") || body.contains("jvm_memory_used_bytes");
    }

    private static HttpResponse<String> get(HttpClient client, String url) throws Exception {
        HttpRequest request = HttpRequest.newBuilder(URI.create(url)).GET().build();
        return client.send(request, HttpResponse.BodyHandlers.ofString());
    }
}

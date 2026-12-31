package de.hsh.favs.sharewise.routing;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.boot.context.annotation.UserConfigurations;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.core.env.PropertySource;
import org.springframework.core.io.ByteArrayResource;

/** Verifies YAML binding and fail-closed startup validation for {@link RoutingProperties} and {@link RoutingConfiguration}. */
class RoutingConfigurationTests {

    private static final String VALID_YAML = """
            sharewise:
              routing:
                public-port: 8080
                internal-port: 8443
                management-port: 8081
                allow-plaintext-upstreams: false
                shards:
                  shard-a:
                    base-uri: https://finance-a.internal:8443
                  shard-b:
                    base-uri: https://finance-b.internal:8443
                partitions:
                  - suffix: "0"
                    shard: shard-a
                  - suffix: "1"
                    shard: shard-a
                  - suffix: "2"
                    shard: shard-a
                  - suffix: "3"
                    shard: shard-a
                  - suffix: "4"
                    shard: shard-a
                  - suffix: "5"
                    shard: shard-a
                  - suffix: "6"
                    shard: shard-a
                  - suffix: "7"
                    shard: shard-a
                  - suffix: "8"
                    shard: shard-b
                  - suffix: "9"
                    shard: shard-b
                  - suffix: "a"
                    shard: shard-b
                  - suffix: "b"
                    shard: shard-b
                  - suffix: "c"
                    shard: shard-b
                  - suffix: "d"
                    shard: shard-b
                  - suffix: "e"
                    shard: shard-b
                  - suffix: "f"
                    shard: shard-b
            """;

    private final ApplicationContextRunner contextRunner = new ApplicationContextRunner()
            .withConfiguration(UserConfigurations.of(RoutingConfiguration.class));

    @Test
    void bindsYamlConfigurationAndWiresRoutingBeans() throws Exception {
        List<PropertySource<?>> sources = new YamlPropertySourceLoader()
                .load("test-routing", new ByteArrayResource(VALID_YAML.getBytes(StandardCharsets.UTF_8)));

        contextRunner
                .withInitializer(context -> {
                    for (PropertySource<?> source : sources) {
                        context.getEnvironment().getPropertySources().addLast(source);
                    }
                })
                .run(context -> {
                    assertTrue(context.getStartupFailure() == null, () -> String.valueOf(context.getStartupFailure()));
                    RoutingProperties properties = context.getBean(RoutingProperties.class);
                    assertEquals(8080, properties.publicPort());
                    assertEquals(8443, properties.internalPort());
                    assertEquals(8081, properties.managementPort());
                    assertEquals(2, properties.shards().size());
                    assertEquals(16, properties.partitions().size());

                    PartitionMap map = context.getBean(PartitionMap.class);
                    assertEquals("shard-a", map.resolve("01900000-0000-7000-8000-000000000002").shardId());
                    assertEquals("shard-b", map.resolve("01900000-0000-7000-8000-00000000000c").shardId());
                    assertNotNull(context.getBean(FinanceRouteClassifier.class));
                    assertNotNull(context.getBean(RouteClassificationFilter.class));
                });
    }

    @Test
    void failsClosedWhenPartitionMapAndShardsAreMissing() {
        contextRunner
                .withPropertyValues(
                        "sharewise.routing.public-port=8080",
                        "sharewise.routing.internal-port=8443",
                        "sharewise.routing.management-port=8081")
                .run(context -> {
                    Throwable failure = context.getStartupFailure();
                    assertNotNull(failure);
                    assertTrue(rootMessage(failure).contains("At least one Finance shard"),
                            () -> "Unexpected failure: " + rootMessage(failure));
                });
    }

    @Test
    void failsClosedWhenManagementPortCollidesOrIsOutOfRange() {
        contextRunner
                .withPropertyValues(
                        "sharewise.routing.public-port=8080",
                        "sharewise.routing.internal-port=8443",
                        "sharewise.routing.management-port=8080")
                .run(context -> {
                    Throwable failure = context.getStartupFailure();
                    assertNotNull(failure);
                    assertTrue(rootMessage(failure).contains("pairwise distinct"),
                            () -> "Unexpected failure: " + rootMessage(failure));
                });

        contextRunner
                .withPropertyValues(
                        "sharewise.routing.public-port=8080",
                        "sharewise.routing.internal-port=8443",
                        "sharewise.routing.management-port=8443")
                .run(context -> {
                    Throwable failure = context.getStartupFailure();
                    assertNotNull(failure);
                    assertTrue(rootMessage(failure).contains("pairwise distinct"),
                            () -> "Unexpected failure: " + rootMessage(failure));
                });

        contextRunner
                .withPropertyValues(
                        "sharewise.routing.public-port=8080",
                        "sharewise.routing.internal-port=8443",
                        "sharewise.routing.management-port=0")
                .run(context -> {
                    Throwable failure = context.getStartupFailure();
                    assertNotNull(failure);
                    assertTrue(rootMessage(failure).contains("managementPort"),
                            () -> "Unexpected failure: " + rootMessage(failure));
                });
    }

    private static String rootMessage(Throwable error) {
        Throwable current = error;
        while (current.getCause() != null) {
            current = current.getCause();
        }
        return current.getMessage() == null ? "" : current.getMessage();
    }
}

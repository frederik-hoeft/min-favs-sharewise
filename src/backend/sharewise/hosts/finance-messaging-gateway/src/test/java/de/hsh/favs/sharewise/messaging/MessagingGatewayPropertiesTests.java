package de.hsh.favs.sharewise.messaging;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import java.time.Duration;
import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

/**
 * Verifies {@link MessagingGatewayProperties} YAML/kebab-case binding and fail-closed validation.
 */
class MessagingGatewayPropertiesTests {

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withUserConfiguration(PropsConfig.class);

    @TestConfiguration
    @EnableConfigurationProperties(MessagingGatewayProperties.class)
    static class PropsConfig {
    }

    @Test
    void bindsHttpsTargetWithDefaults() {
        runner.withPropertyValues(
                        "sharewise.messaging-gateway.management-port=8082",
                        "sharewise.messaging-gateway.finance-base-url=https://finance-routing-gateway.sharewise.svc.cluster.local:8443",
                        "sharewise.messaging-gateway.tls.outbound-ssl-bundle=finance-outbound")
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    MessagingGatewayProperties props = context.getBean(MessagingGatewayProperties.class);
                    assertThat(props.managementPort()).isEqualTo(8082);
                    assertThat(props.financeBaseUrl())
                            .isEqualTo(URI.create("https://finance-routing-gateway.sharewise.svc.cluster.local:8443"));
                    assertThat(props.allowPlaintextTarget()).isFalse();
                    assertThat(props.authEnabled()).isTrue();
                    assertThat(props.connectTimeout()).isEqualTo(Duration.ofSeconds(2));
                    assertThat(props.readTimeout()).isEqualTo(Duration.ofSeconds(10));
                    assertThat(props.tls().outboundSslBundle()).isEqualTo("finance-outbound");
                });
    }

    @Test
    void failsClosedWhenConfigMissingOrPlaintextDisallowed() {
        runner.run(context -> assertThat(context).hasFailed());

        runner.withPropertyValues(
                        "sharewise.messaging-gateway.management-port=8082",
                        "sharewise.messaging-gateway.finance-base-url=http://finance.internal:8080")
                .run(context -> assertThat(context).hasFailed());

        runner.withPropertyValues(
                        "sharewise.messaging-gateway.management-port=0",
                        "sharewise.messaging-gateway.finance-base-url=https://finance.internal:8443")
                .run(context -> assertThat(context).hasFailed());
    }
}

package de.hsh.favs.sharewise.messaging;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

/**
 * Verifies {@link MessagingGatewayProperties} YAML/kebab-case binding and fail-closed validation.
 */
class MessagingGatewayPropertiesTests {

    private static final String PREFIX = "sharewise.messaging-gateway.";
    private static final List<String> COMPLETE = List.of(
            PREFIX + "management-port=8082",
            PREFIX + "finance-base-url=https://finance-routing-gateway.sharewise.svc.cluster.local:8443",
            PREFIX + "transport-trust-anchor-file=/etc/tls/ca.pem",
            PREFIX + "credential.trust-anchor-file=/etc/credential/ca.pem",
            PREFIX + "credential.signing-certificate-file=/etc/credential/tls.crt",
            PREFIX + "credential.signing-key-file=/etc/credential/tls.key",
            PREFIX + "broker.host=rabbitmq",
            PREFIX + "broker.username=finance-messaging-gateway",
            PREFIX + "broker.password=broker-secret",
            PREFIX + "broker.ssl-bundle=broker");

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withUserConfiguration(PropsConfig.class);

    @TestConfiguration
    @EnableConfigurationProperties(MessagingGatewayProperties.class)
    static class PropsConfig {
    }

    @Test
    void bindsRequiredSettingsWithDefaults() {
        runner.withPropertyValues(COMPLETE.toArray(String[]::new)).run(context -> {
            assertThat(context).hasNotFailed();
            MessagingGatewayProperties props = context.getBean(MessagingGatewayProperties.class);
            assertThat(props.managementPort()).isEqualTo(8082);
            assertThat(props.financeBaseUrl())
                    .isEqualTo(URI.create("https://finance-routing-gateway.sharewise.svc.cluster.local:8443"));
            assertThat(props.transportTrustAnchorFile()).isEqualTo(Path.of("/etc/tls/ca.pem"));
            assertThat(props.connectTimeout()).isEqualTo(Duration.ofSeconds(2));
            assertThat(props.requestTimeout()).isEqualTo(Duration.ofSeconds(13));
            assertThat(props.credential().deployment()).isEqualTo("finance-messaging-gateway-main");
            assertThat(props.broker().port()).isEqualTo(5671);
            assertThat(props.broker().virtualHost()).isEqualTo("sharewise");
            assertThat(props.broker().concurrency()).isEqualTo(8);
            assertThat(props.toString()).doesNotContain("broker-secret");
        });
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "management-port", "finance-base-url", "transport-trust-anchor-file", "credential.trust-anchor-file",
            "credential.signing-certificate-file", "credential.signing-key-file", "broker.host",
            "broker.username", "broker.password", "broker.ssl-bundle"})
    void failsClosedWithoutARequiredSetting(String name) {
        List<String> remaining = new ArrayList<>(COMPLETE);
        assertThat(remaining.removeIf(value -> value.startsWith(PREFIX + name + "="))).isTrue();
        runner.withPropertyValues(remaining.toArray(String[]::new))
                .run(context -> assertThat(context).hasFailed());
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "finance-base-url=http://finance.internal:8080", "finance-base-url=https://finance.internal/base",
            "finance-base-url=https://user@finance.internal", "management-port=0", "request-timeout=0s",
            "request-timeout=19s", "broker.confirm-timeout=16s",
            "broker.confirm-timeout=500us", "broker.connection-timeout=500us", "broker.connection-timeout=61s",
            "broker.allow-plaintext=true", "broker.concurrency=0", "broker.concurrency=65"})
    void rejectsUnsafeOrInvalidSettings(String override) {
        runner.withPropertyValues(COMPLETE.toArray(String[]::new)).withPropertyValues(PREFIX + override)
                .run(context -> assertThat(context).hasFailed());
    }
}

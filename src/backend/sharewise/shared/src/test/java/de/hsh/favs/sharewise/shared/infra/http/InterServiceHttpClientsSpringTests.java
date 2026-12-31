package de.hsh.favs.sharewise.shared.infra.http;

import static de.hsh.favs.sharewise.shared.infra.http.InterServiceHttpsFixture.CLOCK;
import static de.hsh.favs.sharewise.shared.infra.http.InterServiceHttpsFixture.FINANCE;
import static de.hsh.favs.sharewise.shared.infra.http.InterServiceHttpsFixture.GROUPS;
import static de.hsh.favs.sharewise.shared.infra.http.InterServiceHttpsFixture.testResilience;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import de.hsh.favs.sharewise.shared.infra.http.InterServiceHttpsFixture.Probe;
import de.hsh.favs.sharewise.shared.infra.security.JwtSignerPolicy;
import de.hsh.favs.sharewise.shared.infra.security.JwtSignatureService;
import de.hsh.favs.sharewise.shared.infra.security.ServiceIdentity;
import de.hsh.favs.sharewise.shared.result.Result;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;

class InterServiceHttpClientsSpringTests {
    private static final Clock FIXED = Clock.fixed(Instant.parse("2026-11-20T12:00:00Z"), ZoneOffset.UTC);
    private static final InterServiceClientName AUTHORITY = InterServiceClientName.of("authority");
    private static final InterServiceClientName DELIVERY = InterServiceClientName.of("delivery");

    @TempDir static Path directory;

    @Test
    void duplicateClientQualifierFailsAtStartup() {
        IllegalStateException failure = startupFailure(DuplicateDefinitionConfig.class);
        assertTrue(failure.getMessage().contains("Duplicate HTTP client qualifier"));
    }

    @Test
    void swappedDefinitionNamesFailAtStartup() {
        IllegalStateException failure = startupFailure(SwappedNamesConfig.class);
        assertTrue(failure.getMessage().contains("does not match"));
    }

    @Test
    void occupiedClientBeanNameFailsAtStartup() {
        IllegalStateException failure = startupFailure(OccupiedClientBeanConfig.class);
        assertTrue(failure.getMessage().contains("already registered"));
    }

    @Test
    void occupiedClientBeanAliasFailsAtStartupWhenOverridingIsEnabled() {
        IllegalStateException failure = startupFailure(OccupiedClientAliasConfig.class, true);
        assertTrue(failure.getMessage().contains("already registered"));
    }

    @Test
    void unknownClientOnARegistrationFailsAtStartup() {
        IllegalStateException failure = startupFailure(UnknownClientConfig.class);
        assertTrue(failure.getMessage().contains("Unknown HTTP client"));
    }

    @Test
    void twoAdaptersFailAtStartup() {
        IllegalStateException failure = startupFailure(TwoAdaptersConfig.class);
        assertTrue(failure.getMessage().contains("adapter"));
    }

    @Test
    void missingAdapterFailsAtStartup() {
        IllegalStateException failure = startupFailure(MissingAdapterConfig.class);
        assertTrue(failure.getMessage().contains("adapter"));
    }

    @Test
    void registrationWithoutADefinitionFailsAtStartup() {
        IllegalStateException failure = startupFailure(RegistrationOnlyConfig.class);
        assertTrue(failure.getMessage().contains("Unknown HTTP client"));
    }

    @Test
    void serviceOnlyCreateRejectsCredentialCapture() {
        InterServiceClientDefinition captured = new InterServiceClientDefinition(
            InterServiceClientName.authority(),
            List.of(HttpDestination.of(
                new DestinationId("groups"),
                URI.create("https://example.test"),
                "urn:sharewise:api:groups",
                false)),
            new ServiceIdentity("finance", "finance-main"),
            directory.resolve("trust.pem"),
            FIXED,
            List.of(),
            true);
        IllegalStateException failure = assertThrows(IllegalStateException.class,
            () -> InterServiceHttpClients.create(captured, null, HttpMiddlewareTemplates.authority()));
        assertTrue(failure.getMessage().contains("cannot capture user credentials"));
    }

    @Test
    void namedClientsShareAFactoryAtDifferentPrioritiesAndIsolateExtraRegistrations(@TempDir Path temp)
            throws Exception {
        CopyOnWriteArrayList<String> traces = new CopyOnWriteArrayList<>();
        try (InterServiceHttpsFixture https = InterServiceHttpsFixture.start(temp);
             AnnotationConfigApplicationContext context = new AnnotationConfigApplicationContext()) {
            context.registerBean(InterServiceHttpsFixture.class, () -> https);
            context.registerBean("traces", CopyOnWriteArrayList.class, () -> traces);
            context.register(NamedClientsConfig.class, ExtraDeliveryConfig.class);
            context.refresh();
            NamedClients clients = context.getBean(NamedClients.class);
            Result<Probe, InterServiceHttpFailure> authorityOk = clients.authority.execute(
                GROUPS, InterServiceCall.get("/v1/echo"), Probe.class);
            Result<Probe, InterServiceHttpFailure> deliveryOk = clients.delivery.execute(
                GROUPS, InterServiceCall.get("/v1/echo"), Probe.class);
            assertEquals("true", authorityOk.fold(Probe::ok, failure -> { throw new AssertionError(failure); }));
            assertEquals("true", deliveryOk.fold(Probe::ok, failure -> { throw new AssertionError(failure); }));
            assertEquals(List.of("authority:trace", "delivery:extra", "delivery:trace"), List.copyOf(traces));

            https.problemStatus.set(503);
            https.problemBody.set("{\"code\":\"unavailable\"}".getBytes(StandardCharsets.UTF_8));
            https.hits.set(0);
            int classified = 0;
            InterServiceHttpFailure.Unavailable last = null;
            while (classified < 8) {
                last = assertInstanceOf(
                    InterServiceHttpFailure.Unavailable.class,
                    clients.authority.execute(GROUPS, InterServiceCall.get("/v1/problem"), Probe.class)
                        .fold(value -> { throw new AssertionError(value); }, error -> error));
                if ("circuit_open".equals(last.reason())) {
                    break;
                }
                assertEquals("http_error", last.reason());
                classified++;
            }
            assertEquals("circuit_open", last.reason());
            assertTrue(classified >= 3);
            int authorityHits = https.hits.get();
            for (int i = 0; i < 5; i++) {
                InterServiceHttpFailure.Unavailable failed = assertInstanceOf(
                    InterServiceHttpFailure.Unavailable.class,
                    clients.delivery.execute(GROUPS, InterServiceCall.get("/v1/problem"), Probe.class)
                        .fold(value -> { throw new AssertionError(value); }, error -> error));
                assertEquals("http_error", failed.reason());
            }
            assertEquals(authorityHits + 5, https.hits.get());
        }
    }

    private static IllegalStateException startupFailure(Class<?> config) {
        return startupFailure(config, false);
    }

    private static IllegalStateException startupFailure(Class<?> config, boolean allowBeanDefinitionOverriding) {
        RuntimeException failure = assertThrows(RuntimeException.class,
            () -> refresh(config, allowBeanDefinitionOverriding));
        Throwable cause = failure;
        while (cause != null && !(cause instanceof IllegalStateException)) {
            cause = cause.getCause();
        }
        return assertInstanceOf(IllegalStateException.class, cause);
    }

    private static void refresh(Class<?> config) {
        refresh(config, false);
    }

    private static void refresh(Class<?> config, boolean allowBeanDefinitionOverriding) {
        try (AnnotationConfigApplicationContext context = new AnnotationConfigApplicationContext()) {
            context.setAllowBeanDefinitionOverriding(allowBeanDefinitionOverriding);
            context.register(config);
            context.refresh();
        }
    }

    private static InterServiceClientDefinition definition(String name) {
        return new InterServiceClientDefinition(
            InterServiceClientName.of(name),
            List.of(HttpDestination.of(
                new DestinationId(name),
                URI.create("https://example.test"),
                "urn:sharewise:api:" + name,
                false)),
            new ServiceIdentity(name, name + "-main"),
            directory.resolve("trust.pem"),
            FIXED,
            List.of());
    }

    @TestConfiguration(proxyBeanMethods = false)
    @Import(InterServiceHttpClientsConfiguration.class)
    static class DuplicateDefinitionConfig {
        @Bean
        @InterServiceClient("authority")
        InterServiceClientDefinition first() {
            return definition("authority");
        }

        @Bean
        @InterServiceClient("authority")
        InterServiceClientDefinition second() {
            return definition("delivery");
        }
    }

    @TestConfiguration(proxyBeanMethods = false)
    @Import(InterServiceHttpClientsConfiguration.class)
    static class SwappedNamesConfig {
        @Bean
        @InterServiceClient("authority")
        InterServiceClientDefinition first() {
            return definition("delivery");
        }

        @Bean
        @InterServiceClient("delivery")
        InterServiceClientDefinition second() {
            return definition("authority");
        }
    }

    @TestConfiguration(proxyBeanMethods = false)
    @Import(InterServiceHttpClientsConfiguration.class)
    static class OccupiedClientBeanConfig {
        @Bean(name = "interServiceHttpClient.authority")
        String occupied() {
            return "occupied";
        }

        @Bean
        @InterServiceClient("authority")
        InterServiceClientDefinition authority() {
            return definition("authority");
        }
    }

    @TestConfiguration(proxyBeanMethods = false)
    @Import(InterServiceHttpClientsConfiguration.class)
    static class OccupiedClientAliasConfig {
        @Bean(name = {"occupiedClient", "interServiceHttpClient.authority"})
        String occupied() {
            return "occupied";
        }

        @Bean
        @InterServiceClient("authority")
        InterServiceClientDefinition authority() {
            return definition("authority");
        }
    }

    @TestConfiguration(proxyBeanMethods = false)
    @Import(InterServiceHttpClientsConfiguration.class)
    static class UnknownClientConfig {
        @Bean
        @InterServiceClient("authority")
        InterServiceClientDefinition authority() {
            return definition("authority");
        }

        @Bean
        LogicalHandlerRegistration stray() {
            return HttpMiddlewareTemplates.delivery(InterServiceClientName.of("delivery")).logical().getFirst();
        }
    }

    @TestConfiguration(proxyBeanMethods = false)
    @Import(InterServiceHttpClientsConfiguration.class)
    static class TwoAdaptersConfig {
        @Bean
        @InterServiceClient("authority")
        InterServiceClientDefinition authority() {
            return definition("authority");
        }

        @Bean
        MiddlewareContribution first() {
            return HttpMiddlewareTemplates.contribution(HttpMiddlewareTemplates.authority(AUTHORITY));
        }

        @Bean
        LogicalAttemptAdapterRegistration second() {
            return HttpMiddlewareTemplates.delivery(AUTHORITY).adapter();
        }
    }

    @TestConfiguration(proxyBeanMethods = false)
    @Import(InterServiceHttpClientsConfiguration.class)
    static class MissingAdapterConfig {
        @Bean
        @InterServiceClient("authority")
        InterServiceClientDefinition authority() {
            return definition("authority");
        }

        @Bean
        LogicalHandlerRegistration bulkhead() {
            return HttpMiddlewareTemplates.authority(AUTHORITY).logical().getFirst();
        }
    }

    @TestConfiguration(proxyBeanMethods = false)
    @Import(InterServiceHttpClientsConfiguration.class)
    static class RegistrationOnlyConfig {
        @Bean
        LogicalHandlerRegistration stray() {
            return HttpMiddlewareTemplates.authority(AUTHORITY).logical().getFirst();
        }
    }

    @TestConfiguration(proxyBeanMethods = false)
    @Import(InterServiceHttpClientsConfiguration.class)
    static class NamedClientsConfig {
        @Bean
        JwtSignatureService signatures(InterServiceHttpsFixture https) {
            return https.serviceLeaf.signing(
                https.credentialCa.trust(JwtSignerPolicy.service(FINANCE.principal())), CLOCK);
        }

        @Bean
        @InterServiceClient("authority")
        InterServiceClientDefinition authorityDefinition(InterServiceHttpsFixture https) {
            return new InterServiceClientDefinition(
                AUTHORITY, List.of(sharedDestination(https)), FINANCE, https.trustFile, CLOCK, List.of(), true);
        }

        @Bean
        @InterServiceClient("delivery")
        InterServiceClientDefinition deliveryDefinition(InterServiceHttpsFixture https) {
            return new InterServiceClientDefinition(
                DELIVERY, List.of(sharedDestination(https)), FINANCE, https.trustFile, CLOCK, List.of());
        }

        @Bean
        MiddlewareContribution authorityTemplate() {
            return HttpMiddlewareTemplates.contribution(HttpMiddlewareTemplates.authority(AUTHORITY));
        }

        @Bean
        MiddlewareContribution deliveryTemplate() {
            return HttpMiddlewareTemplates.contribution(HttpMiddlewareTemplates.delivery(DELIVERY));
        }

        @Bean
        TracingFactory tracingFactory(CopyOnWriteArrayList<String> traces) {
            return new TracingFactory(traces);
        }

        @Bean
        LogicalHandlerRegistration authorityTrace(TracingFactory tracingFactory) {
            return new LogicalHandlerRegistration(AUTHORITY, "trace", 50, tracingFactory);
        }

        @Bean
        LogicalHandlerRegistration deliveryTrace(TracingFactory tracingFactory) {
            return new LogicalHandlerRegistration(DELIVERY, "trace", -50, tracingFactory);
        }

        @Bean
        NamedClients namedClients(
                @InterServiceClient("authority") InterServiceHttpClient authority,
                @InterServiceClient("delivery") InterServiceHttpClient delivery) {
            return new NamedClients(authority, delivery);
        }

        private static HttpDestination sharedDestination(InterServiceHttpsFixture https) {
            return new HttpDestination(GROUPS, URI.create("https://localhost:" + https.port()),
                "urn:sharewise:api:groups", false, testResilience().withMaxRetries(0));
        }
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class ExtraDeliveryConfig {
        @Bean
        LogicalHandlerRegistration deliveryExtra(CopyOnWriteArrayList<String> traces) {
            return new LogicalHandlerRegistration(DELIVERY, "extra", -100, (destination, binding, next) ->
                new LogicalDispatch() {
                    @Override
                    public <T> Result<T, InterServiceHttpFailure> dispatch(InterServiceDispatchCall<T> call) {
                        traces.add(binding.client().value() + ":extra");
                        return next.dispatch(call);
                    }
                });
        }
    }

    static final class NamedClients {
        private final InterServiceHttpClient authority;
        private final InterServiceHttpClient delivery;

        NamedClients(InterServiceHttpClient authority, InterServiceHttpClient delivery) {
            this.authority = authority;
            this.delivery = delivery;
        }
    }

    static final class TracingFactory implements LogicalHandlerFactory {
        private final List<String> traces;

        TracingFactory(List<String> traces) {
            this.traces = traces;
        }

        @Override
        public LogicalDispatch create(HttpDestination destination, DestinationBinding binding, LogicalDispatch next) {
            return new LogicalDispatch() {
                @Override
                public <T> Result<T, InterServiceHttpFailure> dispatch(InterServiceDispatchCall<T> call) {
                    traces.add(binding.client().value() + ":trace");
                    return next.dispatch(call);
                }
            };
        }
    }
}

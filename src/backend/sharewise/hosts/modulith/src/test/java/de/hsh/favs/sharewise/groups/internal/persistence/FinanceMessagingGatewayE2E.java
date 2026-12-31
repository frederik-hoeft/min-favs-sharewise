package de.hsh.favs.sharewise.groups.internal.persistence;

import static de.hsh.favs.sharewise.finance.internal.events.GroupDeliveryFixture.awaitActor;
import static de.hsh.favs.sharewise.finance.internal.events.GroupDeliveryFixture.awaitDelivered;
import static de.hsh.favs.sharewise.finance.internal.events.GroupDeliveryFixture.awaitOpenRoot;
import static de.hsh.favs.sharewise.groups.internal.persistence.GroupE2ESupport.ALICE;
import static de.hsh.favs.sharewise.groups.internal.persistence.GroupE2ESupport.BOB;
import static de.hsh.favs.sharewise.groups.internal.persistence.GroupE2ESupport.change;
import static de.hsh.favs.sharewise.groups.internal.persistence.GroupE2ESupport.create;
import static de.hsh.favs.sharewise.groups.internal.persistence.GroupE2ESupport.invitation;
import static de.hsh.favs.sharewise.groups.internal.persistence.GroupE2ESupport.ok;
import static de.hsh.favs.sharewise.groups.internal.persistence.GroupE2ESupport.redeem;
import static de.hsh.favs.sharewise.groups.internal.persistence.GroupE2ESupport.workspace;
import static de.hsh.favs.sharewise.testsupport.execution.Eventually.await;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.jayway.jsonpath.JsonPath;
import com.rabbitmq.client.AMQP;
import com.rabbitmq.client.Channel;
import com.rabbitmq.client.Connection;
import com.rabbitmq.client.GetResponse;
import de.hsh.favs.sharewise.ShareWiseApplication;
import de.hsh.favs.sharewise.finance.internal.actor.MembershipState;
import de.hsh.favs.sharewise.finance.internal.events.FinanceProjectionProtocol;
import de.hsh.favs.sharewise.finance.internal.persistence.FinanceTestFixture;
import de.hsh.favs.sharewise.groups.events.wire.GroupFactWire;
import de.hsh.favs.sharewise.groups.internal.application.invitation.CreatedInvitation;
import de.hsh.favs.sharewise.groups.internal.application.membership.MembershipChange;
import de.hsh.favs.sharewise.testsupport.configuration.RestrictedCompositionFixture;
import de.hsh.favs.sharewise.testsupport.configuration.RestrictedCompositionFixture.TrustMaterial;
import de.hsh.favs.sharewise.testsupport.identity.IdentityTestConfiguration;
import de.hsh.favs.sharewise.testsupport.integration.IntegrationTestContext;
import de.hsh.favs.sharewise.testsupport.messaging.RabbitTestBroker;
import de.hsh.favs.sharewise.testsupport.postgres.PostgresTestDatabase;
import de.hsh.favs.sharewise.testsupport.postgres.ProductionEntityScanConfiguration;
import de.hsh.favs.sharewise.testsupport.security.CredentialCertificates;
import de.hsh.favs.sharewise.testsupport.security.HttpsTestMaterial;
import jakarta.servlet.Filter;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.ServletRequest;
import jakarta.servlet.ServletResponse;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.support.BeanDefinitionRegistry;
import org.springframework.beans.factory.support.BeanDefinitionRegistryPostProcessor;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.web.server.servlet.context.ServletWebServerApplicationContext;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.core.Ordered;
import org.springframework.web.util.ContentCachingResponseWrapper;

/**
 * Group facts travel from the Groups transaction through a real RabbitMQ and the packaged Finance
 * Messaging Gateway to Finance's private HTTPS routes (P9.6b, P96B-T08 against the modulith).
 *
 * <p>The shared deployment has no local Finance listener, so its Finance state can only come from
 * the broker path. Group commands run through the services with a fixture identity; the gateway's
 * requests pass the production security chain with a certified Service JWT.
 *
 * <p>From {@code src/backend/sharewise}:
 * {@code ./mvnw -B -ntp -Pe2e-tests -Dit.test=FinanceMessagingGatewayE2E verify}
 */
@Tag("e2e")
class FinanceMessagingGatewayE2E {

    private static final String QUEUE = "finance.group-projection";
    private static final String RETRY = QUEUE + ".retry";
    private static final String DEAD_LETTERS = QUEUE + ".dead-letter";
    private static final String GATEWAY = "finance-messaging-gateway";
    /** The gateway's default concurrency. */
    private static final int DELIVERY_SLOTS = 8;

    @TempDir
    static Path directory;
    private static Deployment deployment;

    @BeforeAll
    static void deploy() throws Exception {
        deployment = Deployment.start(Files.createDirectory(directory.resolve("broker-only")),
            NoLocalFinanceListener.class);
    }

    @AfterAll
    static void undeploy() throws Exception {
        if (deployment != null) {
            deployment.close();
        }
    }

    @Test
    void financeConvergesThroughTheBrokerAlone() throws Exception {
        IntegrationTestContext fixture = deployment.modulith();
        UUID group = ok(create(fixture, ALICE, "Trip")).id();
        CreatedInvitation invitation = invitation(fixture, group, null, null);
        ok(redeem(fixture, BOB, invitation));
        awaitOpenRoot(fixture, group);
        awaitActor(fixture, group, ALICE, MembershipState.ACTIVE, 1);
        awaitActor(fixture, group, BOB, MembershipState.ACTIVE, 2);

        ok(change(fixture, BOB, group, workspace(fixture, BOB, group).callerMembershipId(),
            new MembershipChange.Remove()));
        awaitActor(fixture, group, BOB, MembershipState.REMOVED, 3);
        ok(redeem(fixture, BOB, invitation));
        awaitActor(fixture, group, BOB, MembershipState.ACTIVE, 4);
        assertEquals(Collections.nCopies(5, "COMMITTED"), deployment.faults().awaitOutcomes(group, 5));
    }

    /** The attempt committed but its response was lost: the delayed redelivery is a no-op. */
    @Test
    void aLostResponseIsRedeliveredAsANoOp() throws Exception {
        FinanceFaults faults = deployment.faults();
        UUID group = UUID.fromString("0190a2b4-0000-7000-8000-00000000b001");
        faults.loseNextResponse.add(group);

        publish(creation(group));

        assertEquals(List.of("COMMITTED", "NO_OP"), faults.awaitOutcomes(group, 2));
        awaitOpenRoot(deployment.modulith(), group);
        await("nothing left to retry", () -> deployment.broker().depth(RETRY) == 0);
    }

    /** Facts of an unavailable group wait in the broker while other groups progress. */
    @Test
    void anUnavailableGroupIsRetriedWithoutBlockingOthers() throws Exception {
        FinanceFaults faults = deployment.faults();
        UUID unavailable = UUID.fromString("0190a2b4-0000-7000-8000-00000000c001");
        UUID healthy = UUID.fromString("0190a2b4-0000-7000-8000-00000000c002");
        faults.unavailable.add(unavailable);

        publish(creation(unavailable));
        await("two refused attempts", () -> faults.refusals(unavailable) >= 2);
        publish(creation(healthy));

        awaitOpenRoot(deployment.modulith(), healthy);
        assertTrue(FinanceTestFixture.root(deployment.modulith(), unavailable).isEmpty());

        faults.unavailable.remove(unavailable);
        awaitOpenRoot(deployment.modulith(), unavailable);
        assertEquals(List.of("COMMITTED"), faults.awaitOutcomes(unavailable, 1));
    }

    /**
     * More hanging facts than delivery slots delay other groups, but every retry goes to the end of
     * the queue, so the others still get their turn.
     */
    @Test
    void hangingGroupsDelayOthersWithoutStoppingThem() throws Exception {
        FinanceFaults faults = deployment.faults();
        List<UUID> hanging = new ArrayList<>();
        for (int index = 0; index < 2 * DELIVERY_SLOTS; index++) {
            hanging.add(UUID.fromString(String.format(Locale.ROOT, "0190a2b4-0000-7000-8000-0000000a%04x", index)));
        }
        faults.hanging.addAll(hanging);
        for (UUID group : hanging) {
            publish(creation(group));
        }
        await("every slot occupied at the same time", () -> faults.mostHangingAtOnce.get() >= DELIVERY_SLOTS);

        UUID healthy = UUID.fromString("0190a2b4-0000-7000-8000-0000000b0001");
        publish(creation(healthy));
        awaitOpenRoot(deployment.modulith(), healthy);
        for (UUID group : hanging) {
            assertTrue(FinanceTestFixture.root(deployment.modulith(), group).isEmpty());
        }

        faults.hanging.clear();
        for (UUID group : hanging) {
            awaitOpenRoot(deployment.modulith(), group);
        }
    }

    /**
     * A malformed fact ends in the dead-letter queue. While that transfer is refused, the original
     * stays in the delayed retry cycle instead of being lost. Its batch header must not make the
     * listener container split the body before the gateway sees it.
     */
    @Test
    void aMalformedFactIsDeadLetteredOnceTheTransferIsConfirmed() throws Exception {
        RabbitTestBroker broker = deployment.broker();
        String messageId = "0190a2b4-0000-7000-8000-00000000d001";
        byte[] body = "{malformed".getBytes(StandardCharsets.UTF_8);
        broker.revokeWrite(GATEWAY);
        int before = deployment.gateway().deliveries("dead_letter");
        Fact malformed = new Fact(GroupFactWire.GROUP_CREATED, messageId, body);
        publish(broker, malformed, properties(broker, malformed)
            .headers(Map.of("springBatchFormat", "lengthHeader4")).build());
        await("two attempts to transfer", () -> deployment.gateway().deliveries("dead_letter") >= before + 2);
        assertEquals(0, broker.depth(DEAD_LETTERS));

        broker.restorePermissions(GATEWAY);
        await("dead-lettered fact", () -> broker.depth(DEAD_LETTERS) == 1);

        try (Connection connection = broker.connectionFactory("sharewise-operator").newConnection();
             Channel channel = connection.createChannel()) {
            GetResponse transferred = channel.basicGet(DEAD_LETTERS, true);
            AMQP.BasicProperties properties = transferred.getProps();
            assertArrayEquals(body, transferred.getBody());
            assertEquals(GroupFactWire.GROUP_CREATED, properties.getType());
            assertEquals(messageId, properties.getMessageId());
            assertEquals("sharewise-groups", properties.getAppId());
            assertEquals("application/json", properties.getContentType());
            assertEquals(2, properties.getDeliveryMode());
            assertNull(properties.getUserId());
            assertEquals(broker.user("groups-publisher"), properties.getHeaders().get("x-original-user-id").toString());
        }
        await("nothing left to retry", () -> broker.depth(QUEUE) + broker.depth(RETRY) == 0);
        assertFalse(deployment.gateway().log().contains(messageId), "logs never contain message identifiers");
    }

    /** Properties that Spring AMQP itself cannot represent still reach the decoder unchanged. */
    @Test
    void aFactWithUnusualBrokerPropertiesIsDeadLetteredUnchanged() throws Exception {
        RabbitTestBroker broker = deployment.broker();
        Fact fact = creation(UUID.fromString("0190a2b4-0000-7000-8000-00000000d002"));
        publish(broker, fact, properties(broker, fact).contentType(null).deliveryMode(7).build());

        await("dead-lettered fact", () -> broker.depth(DEAD_LETTERS) == 1);
        try (Connection connection = broker.connectionFactory("sharewise-operator").newConnection();
             Channel channel = connection.createChannel()) {
            GetResponse transferred = channel.basicGet(DEAD_LETTERS, true);
            assertArrayEquals(fact.body(), transferred.getBody());
            assertNull(transferred.getProps().getContentType());
        }
    }

    /** The image must not gain persistence or web security through {@code sharewise-shared} (D1). */
    @Test
    void thePackagedGatewayHasNeitherPersistenceNorWebSecurity() throws Exception {
        try (JarFile jar = new JarFile(MessagingGatewayProcess.jar().toFile())) {
            List<String> forbidden = jar.stream().map(JarEntry::getName)
                .filter(name -> name.matches("BOOT-INF/lib/(jooq|postgresql|hibernate-core|HikariCP|flyway"
                    + "|jakarta\\.persistence|spring-(jdbc|orm|data|modulith-events)|spring-security-(web|config))[-.].*"))
                .toList();
            assertEquals(List.of(), forbidden);
        }
    }

    /** The broker drops every connection during deliveries; the gateway subscribes again by itself. */
    @Test
    void consumptionResumesAfterTheBrokerConnectionIsLost() throws Exception {
        FinanceFaults faults = deployment.faults();
        awaitListedGatewayConnection(deployment.broker());
        // Finance commits while the connection is lost, so the attempt cannot be acknowledged.
        UUID unacknowledged = UUID.fromString("0190a2b4-0000-7000-8000-00000000e001");
        CountDownLatch disconnected = new CountDownLatch(1);
        faults.answerAfter.put(unacknowledged, disconnected);
        List<UUID> hanging = new ArrayList<>();
        for (int index = 0; index < DELIVERY_SLOTS - 1; index++) {
            hanging.add(UUID.fromString(String.format(Locale.ROOT, "0190a2b4-0000-7000-8000-0000000c%04x", index)));
        }
        faults.hanging.addAll(hanging);
        publish(creation(unacknowledged));
        for (UUID group : hanging) {
            publish(creation(group));
        }
        faults.awaitOutcomes(unacknowledged, 1);
        closeGatewayConnections(deployment.broker());
        disconnected.countDown();
        faults.hanging.clear();

        UUID next = UUID.fromString("0190a2b4-0000-7000-8000-00000000e002");
        publish(creation(next));
        awaitOpenRoot(deployment.modulith(), next);
        await("ready again", deployment.gateway()::ready);
        assertEquals(List.of("COMMITTED", "NO_OP"), faults.awaitOutcomes(unacknowledged, 2));
        for (UUID group : hanging) {
            awaitOpenRoot(deployment.modulith(), group);
        }
    }

    /** P9.3c D6: while both paths run, every fact arrives twice and Finance applies it once. */
    @Test
    void bothPathsTogetherConvergeOnTheSameState() throws Exception {
        try (Deployment overlap = Deployment.start(Files.createDirectory(directory.resolve("overlap")))) {
            IntegrationTestContext fixture = overlap.modulith();
            UUID group = ok(create(fixture, ALICE, "Trip")).id();
            ok(redeem(fixture, BOB, invitation(fixture, group, null, null)));

            overlap.faults().awaitOutcomes(group, 3);
            awaitDelivered(fixture);
            awaitOpenRoot(fixture, group);
            assertEquals(2, FinanceTestFixture.actors(fixture, group).size());
            awaitActor(fixture, group, ALICE, MembershipState.ACTIVE, 1);
            awaitActor(fixture, group, BOB, MembershipState.ACTIVE, 2);
            await("every broker delivery settled", () -> overlap.broker().depth(QUEUE) == 0
                && overlap.broker().depth(RETRY) == 0 && overlap.gateway().deliveries("acknowledge") >= 3);
            assertEquals(0, overlap.broker().depth(DEAD_LETTERS));

            // The queue is empty after the gateway stopped, so the NO_OP was acknowledged as well.
            UUID lost = UUID.fromString("0190a2b4-0000-7000-8000-00000000f002");
            overlap.faults().loseNextResponse.add(lost);
            publish(overlap.broker(), creation(lost));
            assertEquals(List.of("COMMITTED", "NO_OP"), overlap.faults().awaitOutcomes(lost, 2));

            // Termination while Finance's answer is under way still settles that delivery.
            UUID inFlight = UUID.fromString("0190a2b4-0000-7000-8000-00000000f001");
            overlap.faults().answerSlowly.add(inFlight);
            publish(overlap.broker(), creation(inFlight));
            overlap.faults().awaitOutcomes(inFlight, 1);
            overlap.gateway().close();
            assertEquals(0, overlap.broker().depth(QUEUE) + overlap.broker().depth(RETRY));
            assertEquals(List.of("COMMITTED"), overlap.faults().awaitOutcomes(inFlight, 1));

            // Without valid credentials, and then without its queue, a gateway stays alive, reports
            // that it is not ready and recovers.
            overlap.broker().refuseLogin(GATEWAY);
            overlap.broker().deleteQueue(QUEUE);
            try (MessagingGatewayProcess restarted = overlap.gateway().restart()) {
                await("live gateway", Duration.ofSeconds(60), restarted::live);
                await("refused login", () -> restarted.log().contains("ACCESS_REFUSED"));
                assertFalse(restarted.ready());
                overlap.broker().acceptLogin(GATEWAY);
                await("missing queue", () -> restarted.log().contains("no queue '" + QUEUE + "'"));
                assertFalse(restarted.ready());
                overlap.broker().restoreQueue(QUEUE);
                await("subscription", restarted::ready);
            }
        }
    }

    private record Fact(String type, String messageId, byte[] body) {
    }

    private static Fact creation(UUID group) {
        String eventId = UUID.randomUUID().toString();
        return new Fact(GroupFactWire.GROUP_CREATED, eventId, ("{\"eventId\":\"" + eventId + "\",\"groupId\":\""
            + group + "\",\"occurredAt\":\"2026-12-31T12:00:00Z\"}").getBytes(StandardCharsets.UTF_8));
    }

    /** Publishes as the Groups publisher, without a Groups transaction. */
    private static void publish(Fact fact) throws Exception {
        publish(deployment.broker(), fact);
    }

    private static void publish(RabbitTestBroker broker, Fact fact) throws Exception {
        publish(broker, fact, properties(broker, fact).build());
    }

    private static AMQP.BasicProperties.Builder properties(RabbitTestBroker broker, Fact fact) {
        return new AMQP.BasicProperties.Builder().type(fact.type()).messageId(fact.messageId())
            .contentType("application/json").deliveryMode(2).appId("sharewise-groups")
            .userId(broker.user("groups-publisher"));
    }

    private static void publish(RabbitTestBroker broker, Fact fact, AMQP.BasicProperties properties)
            throws Exception {
        try (Connection connection = broker.connectionFactory("groups-publisher").newConnection();
             Channel channel = connection.createChannel()) {
            channel.confirmSelect();
            channel.basicPublish("sharewise.groups.events", fact.type(), true, properties, fact.body());
            channel.waitForConfirmsOrDie(5_000);
        }
    }

    /** The management API lists a new connection only after its next statistics interval. */
    private static void awaitListedGatewayConnection(RabbitTestBroker broker) {
        await("listed gateway connection", () -> !JsonPath.<List<String>>read(
            gatewayConnections(broker, "GET").body(), "$[*].name").isEmpty());
    }

    private static void closeGatewayConnections(RabbitTestBroker broker) throws Exception {
        assertEquals(204, gatewayConnections(broker, "DELETE").statusCode());
    }

    private static HttpResponse<String> gatewayConnections(RabbitTestBroker broker, String method)
            throws Exception {
        RabbitTestBroker.Settings settings = RabbitTestBroker.Settings.fromEnvironment();
        String api = "http://" + settings.host() + ":" + settings.managementPort() + "/api/connections/username/"
            + broker.user(GATEWAY);
        String authorization = "Basic " + Base64.getEncoder().encodeToString(
            (settings.adminUser() + ":" + settings.adminPassword()).getBytes(StandardCharsets.UTF_8));
        try (HttpClient client = HttpClient.newHttpClient()) {
            return client.send(HttpRequest.newBuilder(URI.create(api))
                .method(method, HttpRequest.BodyPublishers.noBody()).header("Authorization", authorization).build(),
                HttpResponse.BodyHandlers.ofString());
        }
    }

    /** One broker vhost, one modulith over HTTPS and one gateway process. */
    private record Deployment(RabbitTestBroker broker, IntegrationTestContext modulith, FinanceFaults faults,
            MessagingGatewayProcess gateway) implements AutoCloseable {

        static Deployment start(Path directory, Class<?>... further) throws Exception {
            HttpsTestMaterial https = HttpsTestMaterial.provision(directory, "localhost");
            // The security chain needs IAM's trust, although the gateway presents no user credential.
            TrustMaterial iam = RestrictedCompositionFixture.provision(directory, "sharewise.iam.auth",
                "https://iam.sharewise.test", true);
            FinanceFaults faults = new FinanceFaults();
            List<Class<?>> sources = new ArrayList<>(List.of(ShareWiseApplication.class,
                ProductionEntityScanConfiguration.class, IdentityTestConfiguration.class, FaultWiring.class));
            sources.addAll(Arrays.asList(further));
            RabbitTestBroker broker = RabbitTestBroker.create(Duration.ofSeconds(1));
            IntegrationTestContext modulith = null;
            try {
                modulith = IntegrationTestContext.startServlet(
                    PostgresTestDatabase.ConnectionSettings.fromEnvironment(), database -> { },
                    modulithProperties(broker, https, iam, CredentialCertificates.writePem(
                        directory, "inbound-ca.pem", iam.ca().pem())),
                    Map.of("financeFaults", faults), sources.toArray(Class<?>[]::new));
                GroupTestFixture.provision(modulith, ALICE, BOB);
                int port = ((ServletWebServerApplicationContext) modulith.context()).getWebServer().getPort();
                return new Deployment(broker, modulith, faults, MessagingGatewayProcess.start(
                    directory, broker, URI.create("https://localhost:" + port), https, iam.ca()));
            } catch (Exception | Error failure) {
                if (modulith != null) {
                    modulith.close();
                }
                broker.close();
                throw failure;
            }
        }

        @Override
        public void close() throws Exception {
            try {
                gateway.close();
            } finally {
                try {
                    modulith.close();
                } finally {
                    broker.close();
                }
            }
        }
    }

    private static Map<String, Object> modulithProperties(RabbitTestBroker broker, HttpsTestMaterial https,
            TrustMaterial iam, Path credentialAnchor) {
        Map<String, Object> properties = new HashMap<>(RestrictedCompositionFixture.propertyMap(iam));
        properties.putAll(https.serverProperties());
        properties.put("sharewise.service.inbound.enabled", "true");
        properties.put("sharewise.service.inbound.audience", FinanceProjectionProtocol.AUDIENCE);
        properties.put("sharewise.service.inbound.trust-anchor-file", credentialAnchor.toString());
        properties.put("sharewise.service.inbound.principals", FinanceProjectionProtocol.GATEWAY_PRINCIPAL);
        properties.put("sharewise.messaging.broker.enabled", "true");
        properties.put("sharewise.messaging.broker.host", broker.host());
        properties.put("sharewise.messaging.broker.port", String.valueOf(broker.amqpPort()));
        properties.put("sharewise.messaging.broker.virtual-host", broker.vhost());
        properties.put("sharewise.messaging.broker.publication-enabled", "true");
        for (String identity : List.of("iam-publisher", "groups-publisher")) {
            properties.put("sharewise.messaging.broker." + identity + ".username", broker.user(identity));
            properties.put("sharewise.messaging.broker." + identity + ".password", broker.password(identity));
        }
        properties.put("sharewise.groups.iam-user-projection.broker-consumer.enabled", "false");
        return properties;
    }

    /** Observes the projection routes and interferes with chosen groups in front of the security chain. */
    static final class FinanceFaults implements Filter {
        private static final Duration AFTER_TIMEOUT = MessagingGatewayProcess.REQUEST_TIMEOUT.plusSeconds(1);
        private final Set<UUID> loseNextResponse = ConcurrentHashMap.newKeySet();
        private final Set<UUID> answerSlowly = ConcurrentHashMap.newKeySet();
        private final Set<UUID> unavailable = ConcurrentHashMap.newKeySet();
        private final Map<UUID, CountDownLatch> answerAfter = new ConcurrentHashMap<>();
        private final Set<UUID> hanging = ConcurrentHashMap.newKeySet();
        private final Map<UUID, List<String>> outcomes = new ConcurrentHashMap<>();
        private final AtomicInteger hangingNow = new AtomicInteger();
        private final AtomicInteger mostHangingAtOnce = new AtomicInteger();
        private final List<UUID> refused = new CopyOnWriteArrayList<>();

        @Override
        public void doFilter(ServletRequest request, ServletResponse response, FilterChain chain)
                throws IOException, ServletException {
            UUID group = UUID.fromString(((HttpServletRequest) request).getRequestURI().split("/")[5]);
            HttpServletResponse http = (HttpServletResponse) response;
            if (unavailable.contains(group) || hanging.contains(group)) {
                refused.add(group);
                if (hanging.contains(group)) {
                    mostHangingAtOnce.accumulateAndGet(hangingNow.incrementAndGet(), Math::max);
                    // Ends with the gateway's own timeout, so waiting requests equal occupied slots.
                    pause(MessagingGatewayProcess.REQUEST_TIMEOUT);
                    hangingNow.decrementAndGet();
                }
                http.setStatus(503);
                return;
            }
            ContentCachingResponseWrapper observed = new ContentCachingResponseWrapper(http);
            chain.doFilter(request, observed);
            String body = new String(observed.getContentAsByteArray(), StandardCharsets.UTF_8);
            outcomes.computeIfAbsent(group, ignored -> new CopyOnWriteArrayList<>())
                .add(observed.getStatus() == 200 ? JsonPath.read(body, "$.outcome") : observed.getStatus() + body);
            CountDownLatch release = answerAfter.remove(group);
            if (release != null) {
                try {
                    // Beyond the request timeout the attempt is lost as well, and redelivered.
                    release.await(AFTER_TIMEOUT.toSeconds(), TimeUnit.SECONDS);
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                }
            }
            Duration delay = loseNextResponse.remove(group) ? AFTER_TIMEOUT
                : answerSlowly.contains(group) ? Duration.ofSeconds(1) : Duration.ZERO;
            if (delay.isPositive()) {
                pause(delay);
            }
            observed.copyBodyToResponse();
        }

        private static void pause(Duration duration) {
            try {
                Thread.sleep(duration);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
            }
        }

        long refusals(UUID group) {
            return refused.stream().filter(group::equals).count();
        }

        List<String> awaitOutcomes(UUID group, int count) {
            await(count + " answered attempts for " + group,
                () -> outcomes.getOrDefault(group, List.of()).size() >= count);
            return List.copyOf(outcomes.get(group));
        }
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class FaultWiring {
        @Bean
        FilterRegistrationBean<FinanceFaults> financeFaultsRegistration(FinanceFaults financeFaults) {
            FilterRegistrationBean<FinanceFaults> registration = new FilterRegistrationBean<>(financeFaults);
            registration.addUrlPatterns("/api/finance/v1/groups/*");
            registration.setOrder(Ordered.HIGHEST_PRECEDENCE);
            return registration;
        }
    }

    /** Removes the in-process Finance consumer of Group facts, as P9.3c D2 will. */
    @TestConfiguration(proxyBeanMethods = false)
    static class NoLocalFinanceListener {
        @Bean
        static BeanDefinitionRegistryPostProcessor removeLocalFinanceListener() {
            return new BeanDefinitionRegistryPostProcessor() {
                @Override
                public void postProcessBeanDefinitionRegistry(BeanDefinitionRegistry registry) {
                    registry.removeBeanDefinition("groupEventListener");
                }
            };
        }
    }
}

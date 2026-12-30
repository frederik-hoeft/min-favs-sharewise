package de.hsh.favs.sharewise.brokerpublication.internal;

import de.hsh.favs.sharewise.groups.events.GroupCreatedV1;
import de.hsh.favs.sharewise.groups.events.GroupMemberAddedV1;
import de.hsh.favs.sharewise.groups.events.GroupMemberRemovedV1;
import de.hsh.favs.sharewise.groups.events.wire.GroupFactWire;
import de.hsh.favs.sharewise.identity.events.UserRegisteredV1;
import de.hsh.favs.sharewise.identity.events.wire.UserRegisteredV1Wire;
import java.util.Map;
import java.util.Set;
import org.springframework.amqp.rabbit.connection.CachingConnectionFactory;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.modulith.events.EventExternalizationConfiguration;
import org.springframework.modulith.events.RoutingTarget;

/**
 * Registers the confirm-aware broker externalizer for the four V1 facts (P9.3a, D1 to D4).
 *
 * <p>Spring Modulith records one registry obligation per fact for {@link BrokerFactExternalizer}
 * in the producer's transaction; this configuration supplies the selection, the routing (producer
 * exchange, logical type as key) and the transport. Each producer publishes through its own
 * connection factory and broker identity. No topology is declared here (D4).
 */
@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(name = "sharewise.messaging.broker.enabled", havingValue = "true")
@EnableConfigurationProperties(BrokerSettings.class)
class BrokerPublicationConfiguration {

    static final String IAM_EXCHANGE = "sharewise.iam.events";
    static final String GROUPS_EXCHANGE = "sharewise.groups.events";

    private static final Set<Class<?>> FACTS =
        Set.of(UserRegisteredV1.class, GroupCreatedV1.class, GroupMemberAddedV1.class, GroupMemberRemovedV1.class);

    @Bean
    PublicationGate publicationGate(BrokerSettings settings) {
        return new PublicationGate(settings.publicationEnabled());
    }

    @Bean
    CachingConnectionFactory iamPublisherConnectionFactory(BrokerSettings settings) {
        settings.requireCredentials();
        return connectionFactory(settings, settings.iamPublisher());
    }

    @Bean
    CachingConnectionFactory groupsPublisherConnectionFactory(BrokerSettings settings) {
        settings.requireCredentials();
        return connectionFactory(settings, settings.groupsPublisher());
    }

    @Bean
    ConfirmingFactTransport confirmingFactTransport(BrokerSettings settings, PublicationGate gate,
            CachingConnectionFactory iamPublisherConnectionFactory,
            CachingConnectionFactory groupsPublisherConnectionFactory) {
        return new ConfirmingFactTransport(gate, Map.of(
            IAM_EXCHANGE, new ConfirmingFactTransport.Producer(IAM_EXCHANGE, "sharewise-iam",
                settings.iamPublisher().username(), template(iamPublisherConnectionFactory)),
            GROUPS_EXCHANGE, new ConfirmingFactTransport.Producer(GROUPS_EXCHANGE, "sharewise-groups",
                settings.groupsPublisher().username(), template(groupsPublisherConnectionFactory))),
            settings.confirmTimeout().plus(settings.connectionTimeout()));
    }

    /** Replaces Spring Modulith's default, which selects {@code @Externalized} types only. */
    @Bean
    EventExternalizationConfiguration eventExternalizationConfiguration() {
        return EventExternalizationConfiguration.externalizing()
            .select(event -> FACTS.contains(event.getClass()))
            .route(UserRegisteredV1.class, event -> RoutingTarget.forTarget(IAM_EXCHANGE)
                .andKey(UserRegisteredV1Wire.TYPE))
            .route(GroupCreatedV1.class, event -> RoutingTarget.forTarget(GROUPS_EXCHANGE)
                .andKey(GroupFactWire.GROUP_CREATED))
            .route(GroupMemberAddedV1.class, event -> RoutingTarget.forTarget(GROUPS_EXCHANGE)
                .andKey(GroupFactWire.MEMBER_ADDED))
            .route(GroupMemberRemovedV1.class, event -> RoutingTarget.forTarget(GROUPS_EXCHANGE)
                .andKey(GroupFactWire.MEMBER_REMOVED))
            .build();
    }

    @Bean
    BrokerFactExternalizer brokerFactExternalizer(EventExternalizationConfiguration configuration,
            ConfirmingFactTransport transport) {
        return new BrokerFactExternalizer(configuration, transport);
    }

    private static CachingConnectionFactory connectionFactory(BrokerSettings settings,
            BrokerSettings.Credentials credentials) {
        CachingConnectionFactory factory = new CachingConnectionFactory(settings.host(), settings.port());
        factory.setVirtualHost(settings.virtualHost());
        factory.setUsername(credentials.username());
        factory.setPassword(credentials.password());
        factory.setConnectionTimeout((int) settings.connectionTimeout().toMillis());
        factory.setPublisherConfirmType(CachingConnectionFactory.ConfirmType.CORRELATED);
        factory.setPublisherReturns(true);
        return factory;
    }

    private static RabbitTemplate template(CachingConnectionFactory factory) {
        RabbitTemplate template = new RabbitTemplate(factory);
        template.setMandatory(true);
        // Returns are evaluated through CorrelationData#getReturned; this only avoids warning logs.
        template.setReturnsCallback(returned -> { });
        return template;
    }
}

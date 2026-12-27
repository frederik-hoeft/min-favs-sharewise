package de.hsh.favs.sharewise.groups.internal.events;

import de.hsh.favs.sharewise.groups.internal.application.projection.IamUserProjectionService;
import de.hsh.favs.sharewise.shared.infra.di.ContributingOperationDispatcher;
import de.hsh.favs.sharewise.shared.infra.di.OperationDispatcher;
import de.hsh.favs.sharewise.shared.infra.di.OperationIngressDispatcher;
import java.time.Duration;
import java.util.List;
import org.springframework.amqp.core.AcknowledgeMode;
import org.springframework.amqp.rabbit.connection.CachingConnectionFactory;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.amqp.rabbit.listener.DirectMessageListenerContainer;
import org.springframework.boot.autoconfigure.condition.ConditionalOnExpression;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Wires the broker consumer of IAM registration facts (P9.3b, D6), active with
 * {@code sharewise.messaging.broker.enabled=true} unless
 * {@code sharewise.groups.iam-user-projection.broker-consumer.enabled=false}. Publishing to the
 * broker therefore does not force consuming from it. It uses its own connection factory and the
 * {@code groups-iam-consumer} identity; the container does not declare topology, is not
 * channel-transacted and keeps retrying while the broker, the queue or the credentials are not
 * available yet.
 */
@Configuration(proxyBeanMethods = false)
@ConditionalOnExpression("${sharewise.messaging.broker.enabled:false}"
    + " and ${sharewise.groups.iam-user-projection.broker-consumer.enabled:true}")
@EnableConfigurationProperties(IamUserBrokerConsumerConfiguration.ConsumerSettings.class)
class IamUserBrokerConsumerConfiguration {

    /** Broker coordinates and the {@code groups-iam-consumer} credentials. */
    @ConfigurationProperties(prefix = "sharewise.messaging.broker")
    record ConsumerSettings(String host, Integer port, String virtualHost, Credentials groupsIamConsumer,
            Integer prefetch, Duration confirmTimeout, Duration connectionTimeout) {

        ConsumerSettings {
            host = host == null ? "rabbitmq" : host;
            port = port == null ? 5672 : port;
            virtualHost = virtualHost == null ? "sharewise" : virtualHost;
            prefetch = prefetch == null ? 10 : prefetch;
            confirmTimeout = confirmTimeout == null ? Duration.ofSeconds(10) : confirmTimeout;
            connectionTimeout = connectionTimeout == null ? Duration.ofSeconds(5) : connectionTimeout;
            if (port < 1 || prefetch < 1 || confirmTimeout.isNegative() || confirmTimeout.isZero()
                    || connectionTimeout.isNegative() || connectionTimeout.isZero()) {
                throw new IllegalArgumentException("Invalid broker consumer settings");
            }
            if (groupsIamConsumer == null || groupsIamConsumer.username() == null
                    || groupsIamConsumer.username().isBlank() || groupsIamConsumer.password() == null
                    || groupsIamConsumer.password().isBlank()) {
                throw new IllegalStateException("sharewise.messaging.broker.groups-iam-consumer credentials are required");
            }
        }

        record Credentials(String username, String password) {
            @Override
            public String toString() {
                return "Credentials[username=" + username + "]";
            }
        }
    }

    @Bean
    CachingConnectionFactory groupsIamConsumerConnectionFactory(ConsumerSettings settings) {
        CachingConnectionFactory factory = new CachingConnectionFactory(settings.host(), settings.port());
        factory.setVirtualHost(settings.virtualHost());
        factory.setUsername(settings.groupsIamConsumer().username());
        factory.setPassword(settings.groupsIamConsumer().password());
        factory.setConnectionTimeout((int) settings.connectionTimeout().toMillis());
        factory.setPublisherConfirmType(CachingConnectionFactory.ConfirmType.CORRELATED);
        factory.setPublisherReturns(true);
        return factory;
    }

    @Bean
    IamUserBrokerConsumer iamUserBrokerConsumer(OperationDispatcher dispatcher,
            CachingConnectionFactory groupsIamConsumerConnectionFactory, ConsumerSettings settings) {
        OperationIngressDispatcher ingress = new ContributingOperationDispatcher(dispatcher, List.of());
        RabbitTemplate deadLetters = new RabbitTemplate(groupsIamConsumerConnectionFactory);
        deadLetters.setMandatory(true);
        // A publisher blocked by a broker alarm must not stall this consumer's acknowledgments.
        deadLetters.setUsePublisherConnection(true);
        deadLetters.setReturnsCallback(returned -> { });
        return new IamUserBrokerConsumer(event -> ingress.dispatch(IamUserProjectionService.class, projection -> {
            projection.project(event);
            return null;
        }), deadLetters, settings.confirmTimeout());
    }

    @Bean
    DirectMessageListenerContainer iamUserBrokerConsumerContainer(
            CachingConnectionFactory groupsIamConsumerConnectionFactory, IamUserBrokerConsumer consumer,
            ConsumerSettings settings) {
        DirectMessageListenerContainer container = new DirectMessageListenerContainer(groupsIamConsumerConnectionFactory);
        container.setQueueNames(IamUserBrokerConsumer.QUEUE);
        container.setAcknowledgeMode(AcknowledgeMode.MANUAL);
        container.setPrefetchCount(settings.prefetch());
        container.setConsumersPerQueue(1);
        container.setMissingQueuesFatal(false);
        container.setPossibleAuthenticationFailureFatal(false);
        // Let an in-flight dead-letter transfer finish before the channel closes.
        container.setShutdownTimeout(settings.confirmTimeout().plusSeconds(1).toMillis());
        container.setMessageListener(consumer);
        return container;
    }
}

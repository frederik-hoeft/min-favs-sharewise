package de.hsh.favs.sharewise.messaging;

import com.rabbitmq.client.ConnectionFactory;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Duration;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.springframework.amqp.core.AcknowledgeMode;
import org.springframework.amqp.rabbit.connection.CachingConnectionFactory;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.boot.ssl.SslBundles;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Wires the RabbitMQ consumer of Group facts (D7) with the broker identity
 * {@code finance-messaging-gateway}. It declares no topology and keeps retrying while the broker,
 * the queue or the credentials are unavailable.
 */
@Configuration(proxyBeanMethods = false)
class GroupFactConsumerConfiguration {

    static final String CONSUMERS_METRIC = "sharewise.messaging.consumers";

    /** How soon lost consumers are noticed and subscribed again. */
    private static final Duration MONITOR_INTERVAL = Duration.ofSeconds(5);

    /**
     * Runs deliveries, dead-letter publications and publisher confirms. The client's default pool
     * is sized by the CPU count, which would cap the configured concurrency in small containers and
     * let waiting transfers starve the confirms they wait for. The consumer channels and the limit
     * on transfers bound the number of tasks. Destruction follows the listener container's own
     * graceful stop, so it only interrupts publications that a broker alarm still blocks.
     */
    @Bean(destroyMethod = "shutdownNow")
    ExecutorService groupFactExecutor() {
        return Executors.newVirtualThreadPerTaskExecutor();
    }

    @Bean
    CachingConnectionFactory groupFactConnectionFactory(MessagingGatewayProperties properties, SslBundles sslBundles,
            ExecutorService groupFactExecutor) {
        MessagingGatewayProperties.Broker broker = properties.broker();
        ConnectionFactory client = new ConnectionFactory();
        // Spring AMQP restores connections and consumers itself.
        client.setAutomaticRecoveryEnabled(false);
        if (broker.sslBundle() != null) {
            client.useSslProtocol(sslBundles.getBundle(broker.sslBundle()).createSslContext());
            client.enableHostnameVerification();
        }
        // The client's defaults (10 s and 10 min) would outlast every configured limit.
        client.setHandshakeTimeout((int) broker.connectionTimeout().toMillis());
        client.setChannelRpcTimeout((int) broker.confirmTimeout().toMillis());
        CachingConnectionFactory factory = new CachingConnectionFactory(client);
        factory.setCloseTimeout((int) broker.connectionTimeout().toMillis());
        factory.setHost(broker.host());
        factory.setPort(broker.port());
        factory.setVirtualHost(broker.virtualHost());
        factory.setUsername(broker.username());
        factory.setPassword(broker.password());
        factory.setConnectionTimeout((int) broker.connectionTimeout().toMillis());
        factory.setExecutor(groupFactExecutor);
        factory.setPublisherConfirmType(CachingConnectionFactory.ConfirmType.CORRELATED);
        factory.setPublisherReturns(true);
        return factory;
    }

    @Bean
    GroupFactConsumer groupFactConsumer(ProjectionDeliveryService deliveries,
            CachingConnectionFactory groupFactConnectionFactory, MessagingGatewayProperties properties,
            ExecutorService groupFactExecutor, MeterRegistry meterRegistry) {
        RabbitTemplate deadLetters = new RabbitTemplate(groupFactConnectionFactory);
        deadLetters.setMandatory(true);
        // A publisher blocked by a broker alarm must not stall this consumer's acknowledgments.
        deadLetters.setUsePublisherConnection(true);
        deadLetters.setReturnsCallback(returned -> { });
        return new GroupFactConsumer(deliveries, deadLetters, groupFactExecutor,
                properties.broker().concurrency(), properties.broker().confirmTimeout(), meterRegistry);
    }

    /** The bean name determines the {@code groupFactConsumer} entry of the readiness group. */
    @Bean
    GroupFactListenerContainer groupFactConsumerHealthIndicator(CachingConnectionFactory groupFactConnectionFactory,
            GroupFactConsumer groupFactConsumer, MessagingGatewayProperties properties,
            MeterRegistry meterRegistry) {
        MessagingGatewayProperties.Broker broker = properties.broker();
        GroupFactListenerContainer container = new GroupFactListenerContainer(groupFactConnectionFactory);
        container.setQueueNames(GroupFactConsumer.QUEUE);
        container.setAcknowledgeMode(AcknowledgeMode.MANUAL);
        container.setConsumersPerQueue(broker.concurrency());
        container.setPrefetchCount(1);
        container.setMessagePropertiesConverter(new GroupFactPropertiesConverter());
        // Otherwise a batch header would make the container split the body before the consumer runs,
        // which bypasses the decoder and settles one delivery several times or never.
        container.setDeBatchingEnabled(false);
        container.setMissingQueuesFatal(false);
        container.setPossibleAuthenticationFailureFatal(false);
        container.setMonitorInterval(MONITOR_INTERVAL.toMillis());
        // Let an in-flight attempt and its dead-letter transfer finish before the channel closes.
        container.setShutdownTimeout(properties.longestDelivery().plusSeconds(1).toMillis());
        container.setMessageListener(groupFactConsumer);
        // Readiness needs only one consumer, so fewer than the configured concurrency show up here.
        Gauge.builder(CONSUMERS_METRIC, container, GroupFactListenerContainer::subscribedConsumers)
                .register(meterRegistry);
        return container;
    }
}

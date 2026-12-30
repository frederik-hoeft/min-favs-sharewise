package de.hsh.favs.sharewise.identity.internal.auth;

import static de.hsh.favs.sharewise.testsupport.execution.Eventually.await;
import static org.junit.jupiter.api.Assertions.assertEquals;

import com.rabbitmq.client.Channel;
import com.rabbitmq.client.Connection;
import com.rabbitmq.client.GetResponse;
import de.hsh.favs.sharewise.ShareWiseApplication;
import de.hsh.favs.sharewise.identity.events.UserRegisteredV1;
import de.hsh.favs.sharewise.identity.events.wire.UserRegisteredV1Wire;
import de.hsh.favs.sharewise.identity.events.wire.WireFact;
import de.hsh.favs.sharewise.identity.internal.auth.credential.PasswordPolicy;
import de.hsh.favs.sharewise.shared.infra.di.OperationDispatcher;
import de.hsh.favs.sharewise.shared.result.Result;
import de.hsh.favs.sharewise.testsupport.integration.IntegrationTestContext;
import de.hsh.favs.sharewise.testsupport.messaging.RabbitTestBroker;
import de.hsh.favs.sharewise.testsupport.postgres.PostgresTestDatabase;
import de.hsh.favs.sharewise.testsupport.postgres.ProductionEntityScanConfiguration;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/** P93A-T01 for IAM: a committed registration reaches the Groups subscription with the D2 envelope. */
@Tag("e2e")
class UserRegisteredBrokerPublicationE2E {

    @Test
    void committedRegistrationIsPublishedAsTheIamWireFact() throws Exception {
        try (RabbitTestBroker broker = RabbitTestBroker.create(Duration.ofSeconds(2));
             IntegrationTestContext fixture = IntegrationTestContext.start(
                 PostgresTestDatabase.ConnectionSettings.fromEnvironment(), database -> { }, Map.of(
                     "sharewise.messaging.broker.enabled", "true",
                     "sharewise.messaging.broker.host", broker.host(),
                     "sharewise.messaging.broker.port", String.valueOf(broker.amqpPort()),
                     "sharewise.messaging.broker.virtual-host", broker.vhost(),
                     "sharewise.messaging.broker.publication-enabled", "true",
                     "sharewise.messaging.broker.iam-publisher.username", broker.user("iam-publisher"),
                     "sharewise.messaging.broker.iam-publisher.password", broker.password("iam-publisher"),
                     "sharewise.messaging.broker.groups-publisher.username", broker.user("groups-publisher"),
                     "sharewise.messaging.broker.groups-publisher.password", broker.password("groups-publisher"),
                     // The test reads the raw message itself instead of the Groups consumer.
                     "sharewise.groups.iam-user-projection.broker-consumer.enabled", "false"),
                 ShareWiseApplication.class, ProductionEntityScanConfiguration.class,
                 IamAuthenticationE2E.Fixtures.class)) {
            Result<AuthenticationResult, RegistrationFailure> registered = fixture.context()
                .getBean(OperationDispatcher.class).dispatch(RegistrationService.class,
                    service -> service.register(RegistrationCommand.from("broker@example.org",
                        "long-enough-password", "Broker user", PasswordPolicy.initial())));
            if (!(registered instanceof Result.Ok<AuthenticationResult, RegistrationFailure> ok)) {
                throw new AssertionError("Expected successful registration but was " + registered);
            }
            AuthenticationResult result = ok.value();

            List<GetResponse> received = new ArrayList<>();
            await("registration on the Groups subscription", () -> {
                try (Connection connection = broker.connectionFactory("groups-iam-consumer").newConnection();
                     Channel channel = connection.createChannel()) {
                    GetResponse message = channel.basicGet("groups.iam-user-projection", true);
                    if (message != null) {
                        received.add(message);
                    }
                }
                return !received.isEmpty();
            });

            GetResponse message = received.getFirst();
            UserRegisteredV1 fact = UserRegisteredV1Wire.decode(new WireFact(message.getProps().getType(),
                message.getProps().getMessageId(), message.getProps().getContentType(), message.getBody()));
            assertEquals(result.userId(), fact.userId());
            assertEquals(UserRegisteredV1Wire.TYPE, message.getEnvelope().getRoutingKey());
            assertEquals("sharewise-iam", message.getProps().getAppId());
            assertEquals(broker.user("iam-publisher"), message.getProps().getUserId());
            assertEquals(2, message.getProps().getDeliveryMode());
        }
    }
}

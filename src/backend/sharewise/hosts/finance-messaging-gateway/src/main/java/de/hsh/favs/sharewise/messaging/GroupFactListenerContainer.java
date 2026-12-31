package de.hsh.favs.sharewise.messaging;

import java.util.concurrent.TimeUnit;
import org.springframework.amqp.rabbit.connection.ConnectionFactory;
import org.springframework.amqp.rabbit.listener.DirectMessageListenerContainer;
import org.springframework.boot.health.contributor.Health;
import org.springframework.boot.health.contributor.HealthIndicator;

/**
 * Listener container that reports whether it is subscribed. The container keeps retrying while the
 * broker, the queue or the credentials are unavailable, so readiness has to expose that state (D7).
 */
final class GroupFactListenerContainer extends DirectMessageListenerContainer implements HealthIndicator {

    private static final long LOCK_WAIT_MILLIS = 500;

    GroupFactListenerContainer(ConnectionFactory connectionFactory) {
        super(connectionFactory);
    }

    /** Up while at least one consumer is subscribed; the lock is held while (re)connecting. */
    @Override
    public Health health() {
        boolean locked = false;
        try {
            locked = consumersLock.tryLock(LOCK_WAIT_MILLIS, TimeUnit.MILLISECONDS);
            return locked && !consumers.isEmpty() ? Health.up().build() : Health.down().build();
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            return Health.down().build();
        } finally {
            if (locked) {
                consumersLock.unlock();
            }
        }
    }
}

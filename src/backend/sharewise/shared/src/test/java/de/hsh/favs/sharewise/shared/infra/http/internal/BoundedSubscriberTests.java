package de.hsh.favs.sharewise.shared.infra.http.internal;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Flow;
import org.junit.jupiter.api.Test;

/** C6: one Flow item of demand at a time; overflow cancels without further request. */
class BoundedSubscriberTests {
    @Test
    void requestsOneItemAtATimeAndCancelsOnOverflowWithoutFurtherDemand() {
        RecordingSubscription subscription = new RecordingSubscription();
        JdkHttpExchange.BoundedSubscriber subscriber = new JdkHttpExchange.BoundedSubscriber();
        subscriber.onSubscribe(subscription);
        assertEquals(List.of(1L), subscription.requests);
        assertFalse(subscription.cancelled);

        subscriber.onNext(List.of(ByteBuffer.wrap(new byte[JdkHttpExchange.MAX_BODY_BYTES - 1])));
        assertEquals(List.of(1L, 1L), subscription.requests);
        assertFalse(subscription.cancelled);
        assertFalse(subscriber.getBody().isDone());

        subscriber.onNext(List.of(ByteBuffer.wrap(new byte[2])));
        assertTrue(subscription.cancelled);
        assertEquals(List.of(1L, 1L), subscription.requests);
        JdkHttpExchange.Body body = subscriber.getBody().join();
        assertTrue(body.overflow());
        assertNull(body.bytes());
    }

    @Test
    void exactLimitDoesNotOverflowAndRequestsTheNextItem() {
        RecordingSubscription subscription = new RecordingSubscription();
        JdkHttpExchange.BoundedSubscriber subscriber = new JdkHttpExchange.BoundedSubscriber();
        subscriber.onSubscribe(subscription);
        subscriber.onNext(List.of(ByteBuffer.wrap(new byte[JdkHttpExchange.MAX_BODY_BYTES])));
        assertFalse(subscription.cancelled);
        assertEquals(List.of(1L, 1L), subscription.requests);
        assertFalse(subscriber.getBody().isDone());

        subscriber.onComplete();
        JdkHttpExchange.Body complete = subscriber.getBody().join();
        assertFalse(complete.overflow());
        assertEquals(JdkHttpExchange.MAX_BODY_BYTES, complete.bytes().length);
    }

    @Test
    void abortCancelsAnActiveSubscription() {
        RecordingSubscription subscription = new RecordingSubscription();
        JdkHttpExchange.BoundedSubscriber subscriber = new JdkHttpExchange.BoundedSubscriber();
        subscriber.onSubscribe(subscription);
        subscriber.abort();
        assertTrue(subscription.cancelled);
        assertTrue(subscriber.getBody().isCancelled());
    }

    @Test
    void abortBeforeSubscribeCancelsTheLaterSubscription() {
        RecordingSubscription subscription = new RecordingSubscription();
        JdkHttpExchange.BoundedSubscriber subscriber = new JdkHttpExchange.BoundedSubscriber();
        subscriber.abort();
        subscriber.onSubscribe(subscription);
        assertTrue(subscription.cancelled);
        assertEquals(List.of(), subscription.requests);
    }

    @Test
    void abortDuringOnNextDoesNotRequestFurtherDemand() {
        RecordingSubscription subscription = new RecordingSubscription();
        JdkHttpExchange.BoundedSubscriber subscriber = new JdkHttpExchange.BoundedSubscriber();
        subscriber.onSubscribe(subscription);
        subscriber.abort();
        subscriber.onNext(List.of(ByteBuffer.wrap(new byte[16])));
        assertEquals(List.of(1L), subscription.requests);
        assertTrue(subscription.cancelled);
    }

    private static final class RecordingSubscription implements Flow.Subscription {
        private final List<Long> requests = new ArrayList<>();
        private boolean cancelled;

        @Override
        public void request(long n) {
            requests.add(n);
        }

        @Override
        public void cancel() {
            cancelled = true;
        }
    }
}

package de.hsh.favs.sharewise.messaging;

import com.rabbitmq.client.AMQP;
import com.rabbitmq.client.Envelope;
import org.springframework.amqp.core.MessageProperties;
import org.springframework.amqp.rabbit.support.DefaultMessagePropertiesConverter;

/**
 * Passes on what the producer sent, so that the decoder judges every message.
 *
 * <p>The default converter throws on an unknown delivery mode before the listener runs, which
 * closes the channel and requeues the message at once. It also reports a missing content type as
 * {@code application/octet-stream}.
 */
final class GroupFactPropertiesConverter extends DefaultMessagePropertiesConverter {

    @Override
    public MessageProperties toMessageProperties(AMQP.BasicProperties source, Envelope envelope, String charset) {
        Integer mode = source.getDeliveryMode();
        boolean known = mode == null || mode == 1 || mode == 2;
        MessageProperties properties = super.toMessageProperties(
                known ? source : source.builder().deliveryMode(null).build(), envelope, charset);
        properties.setContentType(source.getContentType());
        return properties;
    }
}

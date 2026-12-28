package de.hsh.favs.sharewise.identity.events.wire;

import java.util.Arrays;
import java.util.Objects;
import java.util.Set;

/**
 * One integration fact as it travels through the broker (P9.3a, D2).
 *
 * @param type logical type, conveyed as the AMQP {@code type} property and used as routing key
 * @param messageId the fact's {@code eventId}, conveyed as the AMQP {@code message_id} property;
 *     {@code null} when a received message carries none
 * @param contentType the AMQP {@code content_type} property; {@code application/json} when encoded
 * @param body UTF-8 encoded JSON object with exactly the fact's fields
 * @param headers names of the AMQP application headers the message carries; empty when encoded
 */
public record WireFact(String type, String messageId, String contentType, byte[] body, Set<String> headers) {

    /** Content type of every encoded fact. */
    public static final String CONTENT_TYPE = "application/json";

    public WireFact {
        Objects.requireNonNull(type, "type");
        Objects.requireNonNull(contentType, "contentType");
        Objects.requireNonNull(body, "body");
        body = body.clone();
        headers = Set.copyOf(headers);
    }

    /** A message without application headers. */
    public WireFact(String type, String messageId, String contentType, byte[] body) {
        this(type, messageId, contentType, body, Set.of());
    }

    @Override
    public byte[] body() {
        return body.clone();
    }

    @Override
    public boolean equals(Object other) {
        return other instanceof WireFact that && type.equals(that.type)
            && Objects.equals(messageId, that.messageId) && contentType.equals(that.contentType)
            && Arrays.equals(body, that.body) && headers.equals(that.headers);
    }

    @Override
    public int hashCode() {
        return Objects.hash(type, messageId, contentType, Arrays.hashCode(body), headers);
    }

    @Override
    public String toString() {
        return "WireFact[type=" + type + ", messageId=" + messageId + ", contentType=" + contentType
            + ", bodyBytes=" + body.length + ", headers=" + headers + "]";
    }
}

package de.hsh.favs.sharewise.messaging;

import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

/**
 * Immutable, transport-neutral representation of a consumed Group fact message (D1, D2).
 * Carries AMQP properties and raw UTF-8 body bytes without depending on Spring AMQP.
 */
public record IncomingGroupMessage(
        String type,
        String messageId,
        String contentType,
        String appId,
        String userId,
        Map<String, Object> headers,
        byte[] body) {

    public IncomingGroupMessage {
        if (headers == null || headers.isEmpty()) {
            headers = Map.of();
        } else {
            Map<String, Object> copy = new LinkedHashMap<>(headers);
            headers = Collections.unmodifiableMap(copy);
        }
        body = body == null ? new byte[0] : body.clone();
    }

    @Override
    public byte[] body() {
        return body.clone();
    }

    /** Size of the body, without copying it. */
    public int bodyLength() {
        return body.length;
    }

    @Override
    public boolean equals(Object other) {
        if (this == other) {
            return true;
        }
        if (!(other instanceof IncomingGroupMessage that)) {
            return false;
        }
        return Objects.equals(type, that.type)
                && Objects.equals(messageId, that.messageId)
                && Objects.equals(contentType, that.contentType)
                && Objects.equals(appId, that.appId)
                && Objects.equals(userId, that.userId)
                && Objects.equals(headers, that.headers)
                && Arrays.equals(body, that.body);
    }

    @Override
    public int hashCode() {
        int result = Objects.hash(type, messageId, contentType, appId, userId, headers);
        result = 31 * result + Arrays.hashCode(body);
        return result;
    }

    /** Omits raw body bytes, headers and userId to prevent leaking payloads or metadata in logs. */
    @Override
    public String toString() {
        return "IncomingGroupMessage[type=" + type
                + ", contentType=" + contentType
                + ", appId=" + appId
                + ", bodyLength=" + body.length + "]";
    }
}

package de.hsh.favs.sharewise.shared.infra.http.internal;

import java.util.Optional;
import org.springframework.http.InvalidMediaTypeException;
import org.springframework.http.MediaType;

/** Wire-level metadata: overflow, ambiguous Content-Type, and parsed media type. */
final class WireMetadata {
    private WireMetadata() {
    }

    static boolean protocolViolation(JdkHttpExchange.WireResponse wire) {
        return wire.overflow() || wire.ambiguousContentType();
    }

    static Optional<MediaType> contentType(Optional<String> raw) {
        if (raw.isEmpty()) {
            return Optional.empty();
        }
        String value = raw.get().trim();
        if (value.isEmpty()) {
            return Optional.empty();
        }
        try {
            return Optional.of(MediaType.parseMediaType(value));
        } catch (InvalidMediaTypeException invalid) {
            return Optional.empty();
        }
    }
}

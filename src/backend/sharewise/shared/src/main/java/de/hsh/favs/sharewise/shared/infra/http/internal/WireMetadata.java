package de.hsh.favs.sharewise.shared.infra.http.internal;

import java.util.Optional;
import org.springframework.http.InvalidMediaTypeException;
import org.springframework.http.MediaType;

/** Wire-level metadata: overflow, absent/valid/invalid Content-Type, and parsed media type. */
final class WireMetadata {
    private WireMetadata() {
    }

    static boolean protocolViolation(JdkHttpExchange.WireResponse wire) {
        return wire.overflow() || wire.ambiguousContentType() || invalidContentType(wire.contentType());
    }

    static Optional<MediaType> contentType(Optional<String> raw) {
        return switch (parse(raw)) {
            case Parsed.Valid(MediaType type) -> Optional.of(type);
            case Parsed.Absent(), Parsed.Invalid() -> Optional.empty();
        };
    }

    static boolean invalidContentType(Optional<String> raw) {
        return parse(raw) instanceof Parsed.Invalid;
    }

    private static Parsed parse(Optional<String> raw) {
        if (raw.isEmpty()) {
            return new Parsed.Absent();
        }
        String value = raw.get().trim();
        if (value.isEmpty()) {
            return new Parsed.Invalid();
        }
        try {
            return new Parsed.Valid(MediaType.parseMediaType(value));
        } catch (InvalidMediaTypeException invalid) {
            return new Parsed.Invalid();
        }
    }

    private sealed interface Parsed {
        record Absent() implements Parsed { }
        record Valid(MediaType type) implements Parsed { }
        record Invalid() implements Parsed { }
    }
}

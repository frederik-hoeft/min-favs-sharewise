package de.hsh.favs.sharewise.shared.infra.identifiers;

import java.time.Clock;
import java.util.Objects;
import java.util.UUID;

/**
 * Thread-safe RFC 9562 UUIDv7 generation using the supplied clock and the JDK's
 * cryptographically strong UUID randomness. The timestamp is metadata, not a
 * monotonic sequence or an authoritative business timestamp.
 */
public final class UuidV7Generator {

    private static final long MAX_TIMESTAMP = 0xFFFF_FFFF_FFFFL;

    private final Clock clock;

    public UuidV7Generator(Clock clock) {
        this.clock = Objects.requireNonNull(clock, "clock");
    }

    public UUID generate() {
        long timestamp = clock.millis();
        if (timestamp < 0 || timestamp > MAX_TIMESTAMP) {
            throw new IllegalStateException("Timestamp exceeds UUIDv7 range: " + timestamp);
        }
        // UUID.randomUUID() has 122 random bits and the RFC variant already set.
        // Replace the high 48 timestamp bits and version; retain the 74 random bits.
        UUID random = UUID.randomUUID();
        long high = (timestamp << 16) | 0x7000L | (random.getMostSignificantBits() & 0x0FFFL);
        return new UUID(high, random.getLeastSignificantBits());
    }
}

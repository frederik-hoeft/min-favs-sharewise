package de.hsh.favs.sharewise.finance.internal.validation;

import java.util.Optional;
import java.util.UUID;

/** The single accepted UUID spelling: lowercase and hyphenated. */
public final class CanonicalUuid {

    private CanonicalUuid() {
    }

    /** Java's parser also accepts uppercase and shortened groups, so the value must round-trip. */
    public static Optional<UUID> parse(String text) {
        if (text == null) {
            return Optional.empty();
        }
        try {
            UUID uuid = UUID.fromString(text);
            return uuid.toString().equals(text) ? Optional.of(uuid) : Optional.empty();
        } catch (IllegalArgumentException malformed) {
            return Optional.empty();
        }
    }
}

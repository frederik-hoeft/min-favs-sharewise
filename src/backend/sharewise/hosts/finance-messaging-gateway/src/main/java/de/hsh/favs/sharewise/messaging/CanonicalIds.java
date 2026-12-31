package de.hsh.favs.sharewise.messaging;

import java.util.regex.Pattern;

/**
 * Pure-Java canonical lowercase UUID validators kept local to the gateway so
 * {@code sharewise-shared} (and its security/persistence dependencies) stays off the classpath.
 * {@link #isCanonicalUuidV7(String)} matches P9.6a's RFC 9562 UUIDv7 rule exactly.
 */
public final class CanonicalIds {

    private static final Pattern CANONICAL_UUID = Pattern.compile(
            "^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$");

    private static final Pattern CANONICAL_UUID_V7 = Pattern.compile(
            "^[0-9a-f]{8}-[0-9a-f]{4}-7[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$");

    private CanonicalIds() {
    }

    public static boolean isCanonicalUuid(String candidate) {
        return candidate != null && CANONICAL_UUID.matcher(candidate).matches();
    }

    public static boolean isCanonicalUuidV7(String candidate) {
        return candidate != null && CANONICAL_UUID_V7.matcher(candidate).matches();
    }
}

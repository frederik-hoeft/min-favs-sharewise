package de.hsh.favs.sharewise.routing;

import java.util.regex.Pattern;

/**
 * Pure-Java RFC 9562 canonical lowercase UUIDv7 validator kept local to the gateway
 * so {@code sharewise-shared} (and its security/persistence dependencies) stays off the classpath.
 */
public final class CanonicalUuidV7 {

    private static final Pattern CANONICAL_UUID_V7 = Pattern.compile(
            "^[0-9a-f]{8}-[0-9a-f]{4}-7[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$");

    private CanonicalUuidV7() {
    }

    public static boolean isValid(String candidate) {
        return candidate != null && CANONICAL_UUID_V7.matcher(candidate).matches();
    }
}

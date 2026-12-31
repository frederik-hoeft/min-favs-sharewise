package de.hsh.favs.sharewise.messaging;

import de.hsh.favs.sharewise.shared.infra.identifiers.CanonicalUuid;
import java.util.regex.Pattern;

/**
 * Identifier rules of Group facts. {@link #isCanonicalUuidV7(String)} matches P9.6a's RFC 9562
 * UUIDv7 rule exactly, so a group ID accepted here is also routable there.
 */
public final class CanonicalIds {

    private static final Pattern CANONICAL_UUID_V7 = Pattern.compile(
            "^[0-9a-f]{8}-[0-9a-f]{4}-7[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$");

    private CanonicalIds() {
    }

    public static boolean isCanonicalUuid(String candidate) {
        return CanonicalUuid.parse(candidate).isPresent();
    }

    public static boolean isCanonicalUuidV7(String candidate) {
        return candidate != null && CANONICAL_UUID_V7.matcher(candidate).matches();
    }
}

package de.hsh.favs.sharewise.shared.infra.security;

import java.util.regex.Pattern;

/**
 * Canonical compact JWS syntax: three Base64URL segments, no padding or extra
 * characters. Nimbus parse/verify is not this check.
 */
public final class CompactJws {
    private static final Pattern CANONICAL =
        Pattern.compile("^[A-Za-z0-9_-]+\\.[A-Za-z0-9_-]+\\.[A-Za-z0-9_-]+$");

    private CompactJws() {
    }

    public static boolean isCanonical(String token) {
        return token != null && CANONICAL.matcher(token).matches();
    }
}

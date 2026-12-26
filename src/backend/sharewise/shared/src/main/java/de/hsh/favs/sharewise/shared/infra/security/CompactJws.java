package de.hsh.favs.sharewise.shared.infra.security;

import java.util.Base64;

/**
 * Canonical compact JWS: three unpadded Base64URL segments with no extra
 * characters. Decode/re-encode equality rejects unused trailing bits.
 * Nimbus parse/verify is not this check.
 */
public final class CompactJws {
    private static final Base64.Encoder ENCODER = Base64.getUrlEncoder().withoutPadding();
    private static final Base64.Decoder DECODER = Base64.getUrlDecoder();

    private CompactJws() {
    }

    public static boolean isCanonical(String token) {
        if (token == null) {
            return false;
        }
        int first = token.indexOf('.');
        int second = token.indexOf('.', first + 1);
        if (first <= 0 || second <= first + 1 || token.indexOf('.', second + 1) >= 0) {
            return false;
        }
        return isCanonicalSegment(token.substring(0, first))
            && isCanonicalSegment(token.substring(first + 1, second))
            && isCanonicalSegment(token.substring(second + 1));
    }

    private static boolean isCanonicalSegment(String segment) {
        if (segment.isEmpty()) {
            return false;
        }
        try {
            byte[] decoded = DECODER.decode(segment);
            return segment.equals(ENCODER.encodeToString(decoded));
        } catch (IllegalArgumentException invalid) {
            return false;
        }
    }
}

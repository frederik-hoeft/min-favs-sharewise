package de.hsh.favs.sharewise.finance.internal.api;

import de.hsh.favs.sharewise.finance.internal.group.FinancialRevision;
import java.util.HexFormat;
import java.util.regex.Pattern;

/** Canonical REST coordinate encoding; no allocation or HTTP responsibilities. */
public final class FinancialRevisionCodec {
    private static final Pattern CANONICAL = Pattern.compile("[0-7][0-9a-f]{15}");

    private FinancialRevisionCodec() {}

    public static String encode(FinancialRevision revision) {
        return HexFormat.of().toHexDigits(revision.value());
    }

    public static FinancialRevision decode(String token) {
        if (token == null || !CANONICAL.matcher(token).matches()) {
            throw new IllegalArgumentException("Invalid financial revision token");
        }
        return new FinancialRevision(Long.parseLong(token, 16));
    }
}

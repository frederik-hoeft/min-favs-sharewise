package de.hsh.favs.sharewise.shared.infra.security;

import java.util.Objects;

/**
 * Original compact credential retained from successful admission.
 *
 * <p>The compact form is available to explicitly intended outbound transport.
 * String conversion, logging and error mapping must use {@link #toString()},
 * which never includes the secret.
 */
public final class OpaqueCredential {
    private final String compact;

    public OpaqueCredential(String compact) {
        Objects.requireNonNull(compact, "compact");
        if (compact.isBlank()) {
            throw new IllegalArgumentException("compact credential must not be blank");
        }
        this.compact = compact;
    }

    /** Compact JWT or other opaque bearer as presented at admission. */
    public String compact() {
        return compact;
    }

    @Override
    public boolean equals(Object other) {
        return other instanceof OpaqueCredential credential && compact.equals(credential.compact);
    }

    @Override
    public int hashCode() {
        return compact.hashCode();
    }

    @Override
    public String toString() {
        return "OpaqueCredential";
    }
}

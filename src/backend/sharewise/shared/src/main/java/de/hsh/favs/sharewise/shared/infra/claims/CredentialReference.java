package de.hsh.favs.sharewise.shared.infra.claims;

import java.util.Objects;

/**
 * Issuer-qualified identity of one admitted credential's raw material.
 *
 * <p>The identifier is the verified credential id ({@code jti}) together with
 * the trusted issuer and profile. It is not a globally unique token name.
 */
public record CredentialReference(String issuer, String profile, String credentialId) {

    /** Copies and rejects blank identifiers. */
    public CredentialReference {
        requireNonBlank(issuer, "issuer");
        requireNonBlank(profile, "profile");
        requireNonBlank(credentialId, "credentialId");
    }

    /** Reference taken from an admitted origin that has a credential id. */
    public static CredentialReference of(ClaimOrigin origin) {
        Objects.requireNonNull(origin, "origin");
        return new CredentialReference(origin.issuer(), origin.profile(),
            origin.credentialId().orElseThrow(() -> new IllegalArgumentException("origin has no credential id")));
    }

    private static void requireNonBlank(String value, String field) {
        Objects.requireNonNull(value, field);
        if (value.isBlank()) {
            throw new IllegalArgumentException(field + " must not be blank");
        }
    }
}

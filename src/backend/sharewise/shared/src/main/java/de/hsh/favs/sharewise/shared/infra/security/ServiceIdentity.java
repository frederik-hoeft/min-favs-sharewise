package de.hsh.favs.sharewise.shared.infra.security;

import java.util.Objects;

/**
 * Logical Service Principal and its certified deployment identity.
 *
 * <p>Capability decisions use {@link #principal()}; {@link #deployment()} is provenance.
 */
public record ServiceIdentity(String principal, String deployment) {

    public static final String ISSUER_PREFIX = "urn:sharewise:service:";

    /** Copies and validates canonical identifier segments. */
    public ServiceIdentity {
        principal = JwtSignerName.requireIdentifier(principal, "principal");
        deployment = JwtSignerName.requireIdentifier(deployment, "deployment");
    }

    /** Issuer value bound to this principal, independent of deployment. */
    public String issuer() {
        return ISSUER_PREFIX + principal;
    }

    /** Parses a configured service issuer into its logical principal. */
    public static String principalFromIssuer(String issuer) {
        Objects.requireNonNull(issuer, "issuer");
        if (!issuer.startsWith(ISSUER_PREFIX)) {
            throw new IllegalArgumentException("Service issuer must use the sharewise service namespace");
        }
        return JwtSignerName.requireIdentifier(issuer.substring(ISSUER_PREFIX.length()), "principal");
    }
}

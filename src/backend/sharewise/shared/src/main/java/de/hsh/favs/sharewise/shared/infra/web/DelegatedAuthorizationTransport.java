package de.hsh.favs.sharewise.shared.infra.web;

/**
 * HTTP transport for a compact IAM primary presented by an authenticated service.
 *
 * <p>{@code Authorization: Bearer} carries the Service JWT; this header carries
 * {@code Bearer} plus the original user compact. Duplicate fields and any combination
 * other than service-plus-IAM are rejected at ingress.
 */
public final class DelegatedAuthorizationTransport {
    public static final String HEADER = "ShareWise-Delegated-Authorization";

    private DelegatedAuthorizationTransport() {
    }
}

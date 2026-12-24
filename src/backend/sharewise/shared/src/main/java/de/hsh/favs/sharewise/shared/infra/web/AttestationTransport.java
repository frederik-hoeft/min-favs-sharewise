package de.hsh.favs.sharewise.shared.infra.web;

/**
 * Supplementary credential wire contract shared by HTTP adapters.
 *
 * <p>These constants are the backend protocol budget for {@code ShareWise-Attestation}:
 * at most {@link #MAX_COUNT} compact JWS values whose combined header line is at most
 * {@link #MAX_HEADER_LENGTH} characters including comma separators. Per-token length
 * is {@link de.hsh.favs.sharewise.shared.infra.security.SupplementaryCredentialRouter#MAX_TOKEN_LENGTH}.
 * The Tomcat/server header ceiling is configured separately in
 * {@code sharewise-http-headers.properties}. See docs/stack/security.md#http-header-budgets.
 */
public final class AttestationTransport {
    public static final String HEADER = "ShareWise-Attestation";
    public static final int MAX_COUNT = 4;
    public static final int MAX_HEADER_LENGTH = 16384;

    private AttestationTransport() { }
}

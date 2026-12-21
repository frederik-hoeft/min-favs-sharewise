package de.hsh.favs.sharewise.shared.infra.security;

import java.net.URI;
import java.util.Objects;
import java.util.regex.Pattern;

/**
 * Certified JWT signing identity encoded as a URI SAN.
 *
 * <p>The namespace is {@code urn:sharewise:signer:<category>:<purpose>:<deployment>}.
 * Each segment is a bounded canonical lowercase ASCII identifier.
 */
public record JwtSignerName(String category, String purpose, String deployment) {

    public static final String URN_PREFIX = "urn:sharewise:signer:";
    static final int MAX_IDENTIFIER_LENGTH = 63;
    private static final Pattern IDENTIFIER = Pattern.compile("[a-z][a-z0-9]*(?:-[a-z0-9]+)*");

    public static final String CATEGORY_IAM = "iam";
    public static final String CATEGORY_GROUPS = "groups";
    public static final String CATEGORY_SERVICE = "service";
    public static final String PURPOSE_ACCESS = "access";
    public static final String PURPOSE_MEMBERSHIP = "membership";

    /** Copies and validates identifier segments. */
    public JwtSignerName {
        category = requireIdentifier(category, "category");
        purpose = requireIdentifier(purpose, "purpose");
        deployment = requireIdentifier(deployment, "deployment");
        if (CATEGORY_IAM.equals(category) && !PURPOSE_ACCESS.equals(purpose)) {
            throw new IllegalArgumentException("IAM signing purpose must be access");
        }
        if (CATEGORY_GROUPS.equals(category) && !PURPOSE_MEMBERSHIP.equals(purpose)) {
            throw new IllegalArgumentException("Group signing purpose must be membership");
        }
    }

    public static JwtSignerName iamAccess(String deployment) {
        return new JwtSignerName(CATEGORY_IAM, PURPOSE_ACCESS, deployment);
    }

    public static JwtSignerName groupsMembership(String deployment) {
        return new JwtSignerName(CATEGORY_GROUPS, PURPOSE_MEMBERSHIP, deployment);
    }

    public static JwtSignerName service(String principal, String deployment) {
        return new JwtSignerName(CATEGORY_SERVICE, principal, deployment);
    }

    /** Canonical URI SAN for this signer. */
    public URI san() {
        return URI.create(URN_PREFIX + category + ":" + purpose + ":" + deployment);
    }

    /** Parses a certified URI SAN into a signer name. */
    public static JwtSignerName parse(URI san) {
        Objects.requireNonNull(san, "san");
        String value = san.toString();
        if (!value.startsWith(URN_PREFIX)) {
            throw new IllegalArgumentException("Signer SAN must use the sharewise signer namespace");
        }
        String rest = value.substring(URN_PREFIX.length());
        int first = rest.indexOf(':');
        int second = rest.indexOf(':', first + 1);
        if (first <= 0 || second <= first + 1 || rest.indexOf(':', second + 1) >= 0) {
            throw new IllegalArgumentException("Signer SAN must have category, purpose and deployment");
        }
        return new JwtSignerName(rest.substring(0, first), rest.substring(first + 1, second),
            rest.substring(second + 1));
    }

    static String requireIdentifier(String value, String field) {
        Objects.requireNonNull(value, field);
        if (value.length() > MAX_IDENTIFIER_LENGTH || !IDENTIFIER.matcher(value).matches()) {
            throw new IllegalArgumentException(field + " must be a canonical lowercase identifier");
        }
        return value;
    }
}

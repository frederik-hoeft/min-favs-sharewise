package de.hsh.favs.sharewise.shared.infra.security;

import java.util.Objects;
import java.util.Optional;

/**
 * Expected certified signer purpose for one JWT profile.
 *
 * <p>Deployment is omitted so verifiers accept any certified deployment of that
 * purpose. Service tokens still bind {@code sub} to the certified deployment.
 */
public record JwtSignerPolicy(String category, String purpose) {

    /** Copies and validates the expected purpose pair. */
    public JwtSignerPolicy {
        category = JwtSignerName.requireIdentifier(category, "category");
        purpose = JwtSignerName.requireIdentifier(purpose, "purpose");
    }

    public static JwtSignerPolicy iamAccess() {
        return new JwtSignerPolicy(JwtSignerName.CATEGORY_IAM, JwtSignerName.PURPOSE_ACCESS);
    }

    public static JwtSignerPolicy groupsMembership() {
        return new JwtSignerPolicy(JwtSignerName.CATEGORY_GROUPS, JwtSignerName.PURPOSE_MEMBERSHIP);
    }

    public static JwtSignerPolicy service(String principal) {
        return new JwtSignerPolicy(JwtSignerName.CATEGORY_SERVICE, principal);
    }

    /** Whether the certified signer satisfies this profile's purpose. */
    public boolean matches(JwtSignerName name) {
        Objects.requireNonNull(name, "name");
        return category.equals(name.category()) && purpose.equals(name.purpose());
    }

    /** Service policy principal, empty for IAM and Group authorities. */
    public Optional<String> servicePrincipal() {
        return JwtSignerName.CATEGORY_SERVICE.equals(category) ? Optional.of(purpose) : Optional.empty();
    }
}

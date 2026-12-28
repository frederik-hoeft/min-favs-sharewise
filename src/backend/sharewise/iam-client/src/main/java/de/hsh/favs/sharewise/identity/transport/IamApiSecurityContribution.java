package de.hsh.favs.sharewise.identity.transport;

import de.hsh.favs.sharewise.shared.infra.security.ServiceIdentity;
import jakarta.servlet.http.HttpServletRequest;
import java.util.Optional;
import java.util.Set;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;

/**
 * Host integration hook for HTTP credential admission. The application owns matching and filter-chain order.
 * A contributor configures the supplied chain but must not build or register one.
 *
 * <p>Route policy and supplementary admission consume this verified source snapshot.
 * They do not re-parse transport headers to infer caller mode.
 */
public interface IamApiSecurityContribution {

    /** Correlated bearer source already verified by ingress. */
    enum CallerMode {
        ANONYMOUS,
        DIRECT_USER,
        SERVICE_ONLY,
        DELEGATED
    }

    void contribute(HttpSecurity api);

    /** Direct IAM user: {@code Authorization} is a verified primary and no delegated header was supplied. */
    boolean hasVerifiedIdentity(HttpServletRequest request);

    /** IAM primary is present, either presented directly or delegated by a verified service. */
    boolean hasVerifiedPrimary(HttpServletRequest request);

    /** Independently authenticated Service Principal, if ingress admitted one. */
    Optional<ServiceIdentity> verifiedService(HttpServletRequest request);

    /**
     * Trusted Service JWT profile audiences from ingress verification.
     * Empty when no service credential was admitted.
     */
    Optional<Set<String>> verifiedServiceAudiences(HttpServletRequest request);

    /** Verified caller mode for this request; anonymous when ingress stored no snapshot. */
    CallerMode callerMode(HttpServletRequest request);
}

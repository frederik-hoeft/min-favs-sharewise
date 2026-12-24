package de.hsh.favs.sharewise.identity.internal.web;

import de.hsh.favs.sharewise.identity.transport.IamApiSecurityContribution;
import de.hsh.favs.sharewise.shared.infra.security.VerifiedJwtCredentialCandidate;
import java.util.Objects;
import java.util.Optional;

/** Request-local snapshot of independently verified bearer sources. */
final class VerifiedBearerIngress {
    private final IamApiSecurityContribution.CallerMode mode;
    private final Optional<VerifiedJwtCredentialCandidate> iam;
    private final Optional<VerifiedJwtCredentialCandidate> service;

    private VerifiedBearerIngress(
        IamApiSecurityContribution.CallerMode mode,
        Optional<VerifiedJwtCredentialCandidate> iam,
        Optional<VerifiedJwtCredentialCandidate> service
    ) {
        this.mode = Objects.requireNonNull(mode, "mode");
        this.iam = Objects.requireNonNull(iam, "iam");
        this.service = Objects.requireNonNull(service, "service");
    }

    static VerifiedBearerIngress anonymous() {
        return new VerifiedBearerIngress(IamApiSecurityContribution.CallerMode.ANONYMOUS,
            Optional.empty(), Optional.empty());
    }

    static VerifiedBearerIngress directUser(VerifiedJwtCredentialCandidate iam) {
        return new VerifiedBearerIngress(IamApiSecurityContribution.CallerMode.DIRECT_USER,
            Optional.of(iam), Optional.empty());
    }

    static VerifiedBearerIngress serviceOnly(VerifiedJwtCredentialCandidate service) {
        return new VerifiedBearerIngress(IamApiSecurityContribution.CallerMode.SERVICE_ONLY,
            Optional.empty(), Optional.of(service));
    }

    static VerifiedBearerIngress delegated(VerifiedJwtCredentialCandidate service, VerifiedJwtCredentialCandidate iam) {
        return new VerifiedBearerIngress(IamApiSecurityContribution.CallerMode.DELEGATED,
            Optional.of(iam), Optional.of(service));
    }

    IamApiSecurityContribution.CallerMode mode() {
        return mode;
    }

    Optional<VerifiedJwtCredentialCandidate> iam() {
        return iam;
    }

    Optional<VerifiedJwtCredentialCandidate> service() {
        return service;
    }
}

package de.hsh.favs.sharewise.identity.internal.web;

import de.hsh.favs.sharewise.shared.infra.di.OperationInputContributor;
import de.hsh.favs.sharewise.shared.infra.di.OperationInputRegistry;
import de.hsh.favs.sharewise.shared.infra.security.VerifiedJwtCredentialCandidate;
import de.hsh.favs.sharewise.shared.infra.security.VerifiedServiceCredential;
import jakarta.servlet.http.HttpServletRequest;
import java.util.Objects;
import org.springframework.context.annotation.ScopedProxyMode;
import org.springframework.stereotype.Component;
import org.springframework.web.context.annotation.RequestScope;

/** Contributes the bearer middleware's verified result from the enclosing HTTP request. */
@Component
@RequestScope(proxyMode = ScopedProxyMode.INTERFACES)
public final class HttpIamInputContributor implements OperationInputContributor {

    private final HttpServletRequest request;

    HttpIamInputContributor(HttpServletRequest request) {
        this.request = Objects.requireNonNull(request);
    }

    @Override
    public void contribute(OperationInputRegistry inputs) {
        Object evidence = request.getAttribute(IamBearerIngressFilter.VERIFIED_INGRESS_ATTRIBUTE);
        if (!(evidence instanceof VerifiedBearerIngress ingress)) {
            throw new IllegalStateException("Trusted IAM HTTP middleware did not process this request");
        }
        ingress.iam().ifPresent(verified -> inputs.add(VerifiedJwtCredentialCandidate.class, verified));
        ingress.service().ifPresent(verified ->
            inputs.add(VerifiedServiceCredential.class, new VerifiedServiceCredential(verified)));
    }
}

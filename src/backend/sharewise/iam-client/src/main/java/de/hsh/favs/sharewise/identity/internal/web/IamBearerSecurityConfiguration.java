package de.hsh.favs.sharewise.identity.internal.web;

import de.hsh.favs.sharewise.identity.internal.IamCredentialVerifier;
import de.hsh.favs.sharewise.identity.transport.IamApiSecurityContribution;
import de.hsh.favs.sharewise.shared.infra.security.ServiceCredentialVerifier;
import de.hsh.favs.sharewise.shared.infra.security.ServiceIdentity;
import de.hsh.favs.sharewise.shared.infra.web.HttpProblemWriter;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.util.Optional;
import java.util.Set;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpHeaders;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.web.csrf.CsrfFilter;

/** Primary bearer admission for a host, with no credential-entry or cookie policy. */
@Configuration(proxyBeanMethods = false)
public class IamBearerSecurityConfiguration {

    @Bean
    IamApiSecurityContribution iamApiSecurityContribution(IamCredentialVerifier verifier,
            ObjectProvider<ServiceCredentialVerifier> services, HttpProblemWriter problems) {
        IamBearerIngressFilter filter = new IamBearerIngressFilter(verifier, services.getIfAvailable(), problems);
        return new IamApiSecurityContribution() {
            @Override
            public boolean hasVerifiedIdentity(HttpServletRequest request) {
                return callerMode(request) == CallerMode.DIRECT_USER;
            }

            @Override
            public boolean hasVerifiedPrimary(HttpServletRequest request) {
                CallerMode mode = callerMode(request);
                return mode == CallerMode.DIRECT_USER || mode == CallerMode.DELEGATED;
            }

            @Override
            public Optional<ServiceIdentity> verifiedService(HttpServletRequest request) {
                Object evidence = request.getAttribute(IamBearerIngressFilter.VERIFIED_INGRESS_ATTRIBUTE);
                if (evidence instanceof VerifiedBearerIngress ingress) {
                    return ingress.service().flatMap(candidate -> candidate.serviceIdentity());
                }
                return Optional.empty();
            }

            @Override
            public Optional<Set<String>> verifiedServiceAudiences(HttpServletRequest request) {
                Object evidence = request.getAttribute(IamBearerIngressFilter.VERIFIED_INGRESS_ATTRIBUTE);
                if (evidence instanceof VerifiedBearerIngress ingress) {
                    return ingress.service().map(candidate -> candidate.profile().audiences());
                }
                return Optional.empty();
            }

            @Override
            public CallerMode callerMode(HttpServletRequest request) {
                Object evidence = request.getAttribute(IamBearerIngressFilter.VERIFIED_INGRESS_ATTRIBUTE);
                if (evidence instanceof VerifiedBearerIngress ingress) {
                    return ingress.mode();
                }
                return CallerMode.ANONYMOUS;
            }

            @Override
            public void contribute(HttpSecurity http) {
                http
                    .exceptionHandling(errors -> errors.authenticationEntryPoint((request, response, exception) -> {
                        if (callerMode(request) != CallerMode.ANONYMOUS) {
                            problems.write(response, HttpServletResponse.SC_FORBIDDEN,
                                "access_denied", "Access Denied");
                        } else {
                            response.setHeader(HttpHeaders.WWW_AUTHENTICATE, "Bearer");
                            problems.write(response, HttpServletResponse.SC_UNAUTHORIZED,
                                "authentication_required", "IAM Authentication Required");
                        }
                    }).accessDeniedHandler((request, response, exception) ->
                        problems.write(response, HttpServletResponse.SC_FORBIDDEN, "access_denied", "Access Denied")))
                    .addFilterBefore(filter, CsrfFilter.class);
            }
        };
    }
}

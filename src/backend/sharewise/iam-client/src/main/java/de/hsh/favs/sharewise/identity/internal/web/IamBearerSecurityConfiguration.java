package de.hsh.favs.sharewise.identity.internal.web;

import de.hsh.favs.sharewise.identity.internal.IamCredentialVerifier;
import de.hsh.favs.sharewise.identity.transport.IamApiSecurityContribution;
import de.hsh.favs.sharewise.shared.infra.web.HttpProblemWriter;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.util.Optional;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.web.csrf.CsrfFilter;

/** Primary bearer admission for a host, with no credential-entry or cookie policy. */
@Configuration(proxyBeanMethods = false)
public class IamBearerSecurityConfiguration {

    @Bean
    IamApiSecurityContribution iamApiSecurityContribution(IamCredentialVerifier verifier, HttpProblemWriter problems) {
        return new IamApiSecurityContribution() {
            @Override
            public boolean hasVerifiedIdentity(HttpServletRequest request) {
                Object evidence = request.getAttribute(IamBearerIngressFilter.VERIFIED_INGRESS_ATTRIBUTE);
                return evidence instanceof Optional<?> verified && verified.isPresent();
            }

            @Override
            public void contribute(HttpSecurity http) {
                http
                    .exceptionHandling(errors -> errors.authenticationEntryPoint((request, response, exception) -> {
                        if (hasVerifiedIdentity(request)) {
                            problems.write(response, HttpServletResponse.SC_FORBIDDEN,
                                "access_denied", "Access Denied");
                        } else {
                            response.setHeader(org.springframework.http.HttpHeaders.WWW_AUTHENTICATE, "Bearer");
                            problems.write(response, HttpServletResponse.SC_UNAUTHORIZED,
                                "authentication_required", "IAM Authentication Required");
                        }
                    }).accessDeniedHandler((request, response, exception) ->
                        problems.write(response, HttpServletResponse.SC_FORBIDDEN, "access_denied", "Access Denied")))
                    .addFilterBefore(new IamBearerIngressFilter(verifier, problems), CsrfFilter.class);
            }
        };
    }
}

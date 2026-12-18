package de.hsh.favs.sharewise.identity.internal.web;

import de.hsh.favs.sharewise.identity.transport.IamCredentialEntrySecurityContribution;
import de.hsh.favs.sharewise.shared.infra.web.HttpProblemWriter;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.web.csrf.CookieCsrfTokenRepository;
import org.springframework.security.web.csrf.CsrfException;
import org.springframework.security.web.csrf.CsrfTokenRepository;
import org.springframework.security.web.csrf.XorCsrfTokenRequestAttributeHandler;

/** Authority-only credential-entry protections, installed after primary bearer admission. */
@Configuration(proxyBeanMethods = false)
public class IamHttpSecurityConfiguration {

    @Bean
    CsrfTokenRepository iamCsrfTokenRepository() {
        CookieCsrfTokenRepository repository = new CookieCsrfTokenRepository();
        repository.setCookieName("__Host-sharewise-csrf");
        repository.setHeaderName("X-XSRF-TOKEN");
        repository.setCookieCustomizer(cookie -> cookie.path("/").secure(true).httpOnly(true).sameSite("Strict"));
        return repository;
    }

    @Bean
    IamCredentialEntrySecurityContribution iamCredentialEntrySecurityContribution(
            CsrfTokenRepository iamCsrfTokenRepository, HttpProblemWriter problems) {
        return http -> http.csrf(csrf -> csrf.csrfTokenRepository(iamCsrfTokenRepository)
                .csrfTokenRequestHandler(new XorCsrfTokenRequestAttributeHandler())
                .requireCsrfProtectionMatcher(IamCredentialEntryFilter::isAuthMutation))
            .exceptionHandling(errors -> errors.accessDeniedHandler((request, response, exception) -> {
                boolean csrfFailure = exception instanceof CsrfException;
                problems.write(response, HttpServletResponse.SC_FORBIDDEN,
                    csrfFailure ? "csrf_invalid" : "access_denied",
                    csrfFailure ? "CSRF Validation Failed" : "Access Denied");
            }))
            .addFilterAfter(new IamCredentialEntryFilter(problems), IamBearerIngressFilter.class);
    }
}

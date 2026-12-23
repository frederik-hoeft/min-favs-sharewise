package de.hsh.favs.sharewise.identity.internal.web;

import de.hsh.favs.sharewise.identity.internal.IamCredentialVerifier;
import de.hsh.favs.sharewise.shared.infra.security.JwtCredentialException;
import de.hsh.favs.sharewise.shared.infra.security.JwtProtectedHeaders;
import de.hsh.favs.sharewise.shared.infra.security.OpaqueCredential;
import de.hsh.favs.sharewise.shared.infra.security.ServiceCredentialVerifier;
import de.hsh.favs.sharewise.shared.infra.security.VerifiedJwtCredentialCandidate;
import de.hsh.favs.sharewise.shared.infra.web.DelegatedAuthorizationTransport;
import de.hsh.favs.sharewise.shared.infra.web.HttpProblemWriter;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import org.springframework.http.HttpHeaders;
import org.springframework.security.web.servlet.util.matcher.PathPatternRequestMatcher;
import org.springframework.security.web.util.matcher.RequestMatcher;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * Verifies Authorization and delegated-user bearers once before entering an API handler.
 * Ingress evidence is request-local and removed on exit; no application semantic service uses
 * servlet request scope or Spring's thread-local security context.
 *
 * <p>This foundation does not define endpoint authorization policies or login routes.
 */
public final class IamBearerIngressFilter extends OncePerRequestFilter {

    public static final String VERIFIED_INGRESS_ATTRIBUTE = IamBearerIngressFilter.class.getName() + ".verified";
    private static final RequestMatcher HEALTH = PathPatternRequestMatcher.withDefaults().matcher("/api/system/v1/health");
    private final IamCredentialVerifier verifier;
    private final Optional<ServiceCredentialVerifier> services;
    private final HttpProblemWriter problems;

    public IamBearerIngressFilter(IamCredentialVerifier verifier, HttpProblemWriter problems) {
        this(verifier, null, problems);
    }

    public IamBearerIngressFilter(IamCredentialVerifier verifier, ServiceCredentialVerifier services,
            HttpProblemWriter problems) {
        this.problems = Objects.requireNonNull(problems);
        this.verifier = Objects.requireNonNull(verifier);
        this.services = Optional.ofNullable(services);
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        // Use the same decoded route semantics as MVC, including encoded path segments.
        return HEALTH.matches(request);
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
        throws ServletException, IOException {
        VerifiedBearerIngress identity;
        try {
            // Even anonymous operations require trusted IAM profile configuration.
            verifier.requireCodec();
            Optional<String> authorization = singleBearer(request, HttpHeaders.AUTHORIZATION,
                IamCredentialVerifier.MAX_HTTP_ACCESS_TOKEN_LENGTH);
            Optional<String> delegated = singleBearer(request, DelegatedAuthorizationTransport.HEADER,
                IamCredentialVerifier.MAX_HTTP_ACCESS_TOKEN_LENGTH);
            identity = admit(authorization, delegated);
        } catch (JwtCredentialException exception) {
            // Invalid or conflicting supplied credentials never become anonymous.
            response.setHeader(HttpHeaders.WWW_AUTHENTICATE, "Bearer");
            problems.write(response, HttpServletResponse.SC_UNAUTHORIZED, "invalid_credential", "Invalid Bearer Credential");
            return;
        } catch (IllegalStateException exception) {
            problems.write(response, HttpServletResponse.SC_SERVICE_UNAVAILABLE,
                "security_unavailable", "Security Configuration Unavailable");
            return;
        }
        request.setAttribute(VERIFIED_INGRESS_ATTRIBUTE, identity);
        try {
            chain.doFilter(request, response);
        } finally {
            request.removeAttribute(VERIFIED_INGRESS_ATTRIBUTE);
        }
    }

    private VerifiedBearerIngress admit(Optional<String> authorization, Optional<String> delegated) {
        if (authorization.isEmpty()) {
            if (delegated.isPresent()) {
                throw new JwtCredentialException();
            }
            return VerifiedBearerIngress.anonymous();
        }
        String bearer = authorization.get();
        String type = JwtProtectedHeaders.tokenType(bearer);
        String iamType = verifier.requireCodec().profile().tokenType();
        if (iamType.equals(type)) {
            if (delegated.isPresent()) {
                throw new JwtCredentialException();
            }
            return VerifiedBearerIngress.directUser(verifyIam(bearer));
        }
        if (ServiceCredentialVerifier.TOKEN_TYPE.equals(type)) {
            VerifiedJwtCredentialCandidate service = verifyService(bearer);
            if (delegated.isEmpty()) {
                return VerifiedBearerIngress.serviceOnly(service);
            }
            String delegatedToken = delegated.get();
            if (!iamType.equals(JwtProtectedHeaders.tokenType(delegatedToken))) {
                throw new JwtCredentialException();
            }
            return VerifiedBearerIngress.delegated(service, verifyIam(delegatedToken));
        }
        throw new JwtCredentialException();
    }

    private VerifiedJwtCredentialCandidate verifyIam(String token) {
        if (token.length() > IamCredentialVerifier.MAX_HTTP_ACCESS_TOKEN_LENGTH) {
            throw new JwtCredentialException();
        }
        return verifier.verify(token).withMaterial(new OpaqueCredential(token));
    }

    private VerifiedJwtCredentialCandidate verifyService(String token) {
        ServiceCredentialVerifier inbound = services.orElseThrow(JwtCredentialException::new);
        if (token.length() > ServiceCredentialVerifier.MAX_HTTP_SERVICE_TOKEN_LENGTH) {
            throw new JwtCredentialException();
        }
        return inbound.verify(token).withMaterial(new OpaqueCredential(token));
    }

    private static Optional<String> singleBearer(HttpServletRequest request, String headerName, int maxLength) {
        List<String> headers = Collections.list(request.getHeaders(headerName));
        if (headers.isEmpty()) {
            return Optional.empty();
        }
        if (headers.size() != 1) {
            throw new JwtCredentialException();
        }
        String header = headers.getFirst();
        if (header == null || !header.regionMatches(true, 0, "Bearer ", 0, 7)) {
            throw new JwtCredentialException();
        }
        String token = header.substring(7);
        if (token.isEmpty() || token.length() > maxLength
            || token.indexOf(' ') >= 0 || token.indexOf('\t') >= 0 || token.indexOf(',') >= 0) {
            throw new JwtCredentialException();
        }
        return Optional.of(token);
    }

}

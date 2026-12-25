package de.hsh.favs.sharewise.routing;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.Objects;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * High-precedence servlet filter that classifies the raw request URI and receiving port
 * before gateway route matching, returning RFC 9457 {@code ProblemDetail} JSON on rejection.
 */
@Order(Ordered.HIGHEST_PRECEDENCE)
public final class RouteClassificationFilter extends OncePerRequestFilter {

    public static final String CLASSIFICATION_ATTRIBUTE = RouteClassificationFilter.class.getName() + ".CLASSIFICATION";

    private final FinanceRouteClassifier classifier;

    public RouteClassificationFilter(FinanceRouteClassifier classifier) {
        this.classifier = Objects.requireNonNull(classifier, "classifier");
    }

    @Override
    protected void doFilterInternal(
            HttpServletRequest request,
            HttpServletResponse response,
            FilterChain filterChain) throws ServletException, IOException {
        RouteClassification classification = classifier.classify(request.getLocalPort(), request.getRequestURI());
        if (classification instanceof RouteClassification.Rejected rejected) {
            writeProblem(response, new GatewayProblem(
                    rejected.status(), rejected.code(), rejected.title(), rejected.detail()));
            return;
        }
        request.setAttribute(CLASSIFICATION_ATTRIBUTE, classification);
        filterChain.doFilter(request, response);
    }

    private static void writeProblem(HttpServletResponse response, GatewayProblem problem)
            throws IOException {
        response.setStatus(problem.status());
        response.setContentType(GatewayProblem.PROBLEM_JSON_HEADER);
        response.setHeader("Cache-Control", "no-store");
        byte[] bytes = problem.toJsonBytes();
        response.setContentLength(bytes.length);
        response.getOutputStream().write(bytes);
    }
}

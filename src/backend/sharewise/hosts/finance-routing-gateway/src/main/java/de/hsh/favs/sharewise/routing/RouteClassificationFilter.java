package de.hsh.favs.sharewise.routing;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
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
    private static final String PROBLEM_JSON = "application/problem+json;charset=UTF-8";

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
            writeProblem(response, rejected);
            return;
        }
        request.setAttribute(CLASSIFICATION_ATTRIBUTE, classification);
        filterChain.doFilter(request, response);
    }

    private static void writeProblem(HttpServletResponse response, RouteClassification.Rejected rejected)
            throws IOException {
        response.setStatus(rejected.status());
        response.setContentType(PROBLEM_JSON);
        response.setHeader("Cache-Control", "no-store");
        // All ProblemDetail values are gateway-owned literals; no request URI, headers or secrets are echoed.
        String body = "{\"type\":\"about:blank\",\"title\":\"" + escapeJson(rejected.title())
                + "\",\"status\":" + rejected.status()
                + ",\"detail\":\"" + escapeJson(rejected.detail())
                + "\",\"code\":\"" + escapeJson(rejected.code()) + "\"}";
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        response.setContentLength(bytes.length);
        response.getOutputStream().write(bytes);
    }

    private static String escapeJson(String value) {
        StringBuilder builder = new StringBuilder(value.length());
        for (int index = 0; index < value.length(); index++) {
            char ch = value.charAt(index);
            if (ch == '\\' || ch == '"') {
                builder.append('\\').append(ch);
            } else if (ch < 0x20) {
                builder.append(String.format("\\u%04x", (int) ch));
            } else {
                builder.append(ch);
            }
        }
        return builder.toString();
    }
}

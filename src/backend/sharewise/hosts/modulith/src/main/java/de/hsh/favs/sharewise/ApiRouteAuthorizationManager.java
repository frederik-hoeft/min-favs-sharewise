package de.hsh.favs.sharewise;

import de.hsh.favs.sharewise.identity.transport.IamApiSecurityContribution;
import de.hsh.favs.sharewise.shared.infra.web.ApiAccess;
import de.hsh.favs.sharewise.shared.infra.web.ApiCustomAccessPolicy;
import jakarta.servlet.http.HttpServletRequest;
import java.util.Collections;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Supplier;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.core.annotation.AnnotatedElementUtils;
import org.springframework.security.core.Authentication;
import org.springframework.security.authorization.AuthorizationDecision;
import org.springframework.security.authorization.AuthorizationManager;
import org.springframework.security.web.access.intercept.RequestAuthorizationContext;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.mvc.method.RequestMappingInfo;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;

/**
 * HTTP admission against the actual MVC route table, including controller/method
 * metadata. An unmapped URL remains an MVC 404; a mapped but unclassified API
 * endpoint is denied by default. Domain authorization still happens in operations.
 */
final class ApiRouteAuthorizationManager implements AuthorizationManager<RequestAuthorizationContext> {
    private final ObjectProvider<RequestMappingHandlerMapping> mappings;
    private final IamApiSecurityContribution iam;
    private final Map<String, ApiCustomAccessPolicy> customPolicies;

    ApiRouteAuthorizationManager(ObjectProvider<RequestMappingHandlerMapping> mappings,
            IamApiSecurityContribution iam, List<ApiCustomAccessPolicy> policies) {
        this.mappings = Objects.requireNonNull(mappings);
        this.iam = Objects.requireNonNull(iam);
        Map<String, ApiCustomAccessPolicy> registered = new HashMap<>();
        for (ApiCustomAccessPolicy policy : policies) {
            if (policy.name() == null || policy.name().isBlank()
                    || registered.putIfAbsent(policy.name(), policy) != null) {
                throw new IllegalStateException("Duplicate or empty API access policy name");
            }
        }
        this.customPolicies = Map.copyOf(registered);
    }

    @Override
    public AuthorizationDecision authorize(Supplier<? extends Authentication> authentication,
            RequestAuthorizationContext context) {
        HttpServletRequest request = context.getRequest();
        RequestMappingHandlerMapping mapping = mappings.getObject();
        RequestMappingInfo best = null;
        HandlerMethod selected = null;
        boolean ambiguous = false;
        // Spring MVC orders matching mappings by specificity. Reproduce that
        // selection, never whichever HashMap entry happens to be visited first:
        // a permissive wildcard must not override a protected exact route.
        for (Map.Entry<RequestMappingInfo, HandlerMethod> entry : mapping.getHandlerMethods().entrySet()) {
            RequestMappingInfo candidate = entry.getKey().getMatchingCondition(request);
            if (candidate == null) {
                continue;
            }
            int comparison = best == null ? -1 : candidate.compareTo(best, request);
            if (comparison < 0) {
                best = candidate;
                selected = entry.getValue();
                ambiguous = false;
            } else if (comparison == 0) {
                // MVC would fail on an ambiguous mapping. Our security layer
                // must never select the more permissive declaration instead.
                ambiguous = true;
            }
        }
        if (selected == null) {
            // There is no MVC endpoint. Preserve ordinary 404/method handling.
            return new AuthorizationDecision(true);
        }
        if (ambiguous) {
            return new AuthorizationDecision(false);
        }
        ApiAccess access = AnnotatedElementUtils.findMergedAnnotation(selected.getMethod(), ApiAccess.class);
        if (access == null) {
            access = AnnotatedElementUtils.findMergedAnnotation(selected.getBeanType(), ApiAccess.class);
        }
        return new AuthorizationDecision(allowed(access, request));
    }

    private boolean allowed(ApiAccess access, HttpServletRequest request) {
        if (access == null) {
            return false;
        }
        EnumSet<ApiAccess.Mode> modes = EnumSet.of(access.value());
        Collections.addAll(modes, access.also());
        IamApiSecurityContribution.CallerMode caller = iam.callerMode(request);
        if (modes.contains(ApiAccess.Mode.ANONYMOUS)) {
            return modes.size() == 1 && access.policy().isBlank() && access.principals().length == 0
                && access.audience().isBlank()
                && (caller == IamApiSecurityContribution.CallerMode.ANONYMOUS
                    || caller == IamApiSecurityContribution.CallerMode.DIRECT_USER);
        }
        if (modes.contains(ApiAccess.Mode.CUSTOM)) {
            if (modes.size() != 1 || access.policy().isBlank() || access.principals().length != 0
                    || !access.audience().isBlank()
                    || caller != IamApiSecurityContribution.CallerMode.DIRECT_USER) {
                return false;
            }
            ApiCustomAccessPolicy custom = customPolicies.get(access.policy());
            return custom != null && custom.allows(request);
        }
        if (!access.policy().isBlank()) {
            return false;
        }
        Set<String> principals = new LinkedHashSet<>();
        Collections.addAll(principals, access.principals());
        boolean needsPrincipals = modes.contains(ApiAccess.Mode.SERVICE) || modes.contains(ApiAccess.Mode.DELEGATED);
        if (needsPrincipals == principals.isEmpty()) {
            return false;
        }
        if (caller == IamApiSecurityContribution.CallerMode.DIRECT_USER
                && modes.contains(ApiAccess.Mode.AUTHENTICATED_IAM)) {
            return true;
        }
        if (caller == IamApiSecurityContribution.CallerMode.SERVICE_ONLY
                && modes.contains(ApiAccess.Mode.SERVICE)) {
            return principalAllowed(request, principals);
        }
        if (caller == IamApiSecurityContribution.CallerMode.DELEGATED
                && modes.contains(ApiAccess.Mode.DELEGATED)) {
            return principalAllowed(request, principals) && audienceAllowed(access, request);
        }
        return false;
    }

    private boolean principalAllowed(HttpServletRequest request, Set<String> principals) {
        return iam.verifiedService(request).map(service -> principals.contains(service.principal())).orElse(false);
    }

    private boolean audienceAllowed(ApiAccess access, HttpServletRequest request) {
        String audience = access.audience();
        if (audience.isBlank()) {
            return false;
        }
        return iam.verifiedServiceAudiences(request)
            .filter(audiences -> audiences.equals(Set.of(audience)))
            .isPresent();
    }
}

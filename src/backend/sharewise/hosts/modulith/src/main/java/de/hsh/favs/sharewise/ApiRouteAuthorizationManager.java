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
        if (!declarationValid(access, modes)) {
            return false;
        }
        return switch (iam.callerMode(request)) {
            case ANONYMOUS -> modes.contains(ApiAccess.Mode.ANONYMOUS);
            case DIRECT_USER -> admitsDirectUser(access, modes, request);
            case SERVICE_ONLY -> admitsServiceEvidence(access, modes, request, ApiAccess.Mode.SERVICE);
            case DELEGATED -> admitsServiceEvidence(access, modes, request, ApiAccess.Mode.DELEGATED);
        };
    }

    /**
     * Anonymous is exclusive and also admits a later direct user on the same
     * route. Custom policies are exclusive and only run for direct users.
     * Service or delegated modes require both principals and the capability
     * audience; a blank audience is an invalid declaration, not a wildcard.
     */
    private boolean declarationValid(ApiAccess access, EnumSet<ApiAccess.Mode> modes) {
        if (modes.contains(ApiAccess.Mode.ANONYMOUS)) {
            return exclusiveMode(modes) && access.policy().isBlank()
                && !declaresPrincipals(access) && !declaresAudience(access);
        }
        if (modes.contains(ApiAccess.Mode.CUSTOM)) {
            return exclusiveMode(modes) && !access.policy().isBlank()
                && !declaresPrincipals(access) && !declaresAudience(access);
        }
        if (!access.policy().isBlank()) {
            return false;
        }
        if (requiresServiceEvidence(modes) != declaresPrincipals(access)) {
            return false;
        }
        if (requiresServiceEvidence(modes) != declaresAudience(access)) {
            return false;
        }
        return true;
    }

    private boolean admitsDirectUser(ApiAccess access, EnumSet<ApiAccess.Mode> modes, HttpServletRequest request) {
        if (modes.contains(ApiAccess.Mode.CUSTOM)) {
            ApiCustomAccessPolicy custom = customPolicies.get(access.policy());
            return custom != null && custom.allows(request);
        }
        return modes.contains(ApiAccess.Mode.ANONYMOUS)
            || modes.contains(ApiAccess.Mode.AUTHENTICATED_IAM);
    }

    private boolean admitsServiceEvidence(
            ApiAccess access, EnumSet<ApiAccess.Mode> modes, HttpServletRequest request, ApiAccess.Mode required) {
        return modes.contains(required)
            && principalAllowed(request, principals(access))
            && audienceAllowed(access, request);
    }

    private static boolean exclusiveMode(EnumSet<ApiAccess.Mode> modes) {
        return modes.size() == 1;
    }

    private static boolean requiresServiceEvidence(EnumSet<ApiAccess.Mode> modes) {
        return modes.contains(ApiAccess.Mode.SERVICE) || modes.contains(ApiAccess.Mode.DELEGATED);
    }

    private static boolean declaresPrincipals(ApiAccess access) {
        return access.principals().length > 0;
    }

    private static boolean declaresAudience(ApiAccess access) {
        return !access.audience().isBlank();
    }

    private static Set<String> principals(ApiAccess access) {
        Set<String> principals = new LinkedHashSet<>();
        Collections.addAll(principals, access.principals());
        return principals;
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

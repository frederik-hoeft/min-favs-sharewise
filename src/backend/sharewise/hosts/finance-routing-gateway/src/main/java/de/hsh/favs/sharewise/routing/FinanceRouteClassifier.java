package de.hsh.favs.sharewise.routing;

import java.util.Objects;

/**
 * Classifies a raw request URI and receiving connector port strictly according to P9.6a D3.
 * Performs no fuzzy matching, trailing-slash rewriting or custom path normalization.
 */
public final class FinanceRouteClassifier {

    private static final String GROUPS_PREFIX = "/api/finance/v1/groups/";
    private static final String INTERNAL_SEGMENT = "/internal";
    private static final String INTERNAL_PREFIX = "/internal/";
    private static final String INTERNAL_EVENTS_PREFIX = "/internal/events/";

    private final PartitionMap partitionMap;
    private final int publicPort;
    private final int internalPort;

    public FinanceRouteClassifier(PartitionMap partitionMap, int publicPort, int internalPort) {
        this.partitionMap = Objects.requireNonNull(partitionMap, "partitionMap");
        if (publicPort <= 0 || publicPort > 65535) {
            throw new IllegalArgumentException("publicPort must be between 1 and 65535: " + publicPort);
        }
        if (internalPort <= 0 || internalPort > 65535) {
            throw new IllegalArgumentException("internalPort must be between 1 and 65535: " + internalPort);
        }
        if (publicPort == internalPort) {
            throw new IllegalArgumentException("publicPort and internalPort must be distinct: " + publicPort);
        }
        this.publicPort = publicPort;
        this.internalPort = internalPort;
    }

    /**
     * Classifies a raw request path (before any query string, as returned by {@code HttpServletRequest.getRequestURI()})
     * against the receiving connector port.
     */
    public RouteClassification classify(int localPort, String rawRequestUri) {
        if (rawRequestUri == null || rawRequestUri.isEmpty() || rawRequestUri.charAt(0) != '/') {
            return RouteClassification.Rejected.invalidRoutingPath("Request path must start with '/'.");
        }
        RouteClassification.Rejected syntaxRejection = checkPathSyntax(rawRequestUri);
        if (syntaxRejection != null) {
            return syntaxRejection;
        }
        if (!rawRequestUri.startsWith(GROUPS_PREFIX)) {
            return RouteClassification.Rejected.routeNotFound("Request path is outside Finance group routes.");
        }

        String afterPrefix = rawRequestUri.substring(GROUPS_PREFIX.length());
        if (afterPrefix.isEmpty()) {
            return RouteClassification.Rejected.routeNotFound("Missing Finance group ID.");
        }
        int nextSlash = afterPrefix.indexOf('/');
        String groupId = nextSlash < 0 ? afterPrefix : afterPrefix.substring(0, nextSlash);
        if (!CanonicalUuidV7.isValid(groupId)) {
            return RouteClassification.Rejected.invalidRoutingPath(
                    "Group ID must be a canonical lowercase RFC 9562 UUIDv7.");
        }

        String remainder = nextSlash < 0 ? "" : afterPrefix.substring(nextSlash);
        if (remainder.endsWith("/")) {
            return RouteClassification.Rejected.routeNotFound("Trailing slashes are not accepted.");
        }

        RouteClass routeClass = determineRouteClass(remainder);
        if (routeClass == null) {
            return RouteClassification.Rejected.routeNotFound("Request path is not an accepted Finance route.");
        }
        if (!isPortAllowed(routeClass, localPort)) {
            return RouteClassification.Rejected.routeNotFound("Route class is not exposed on this port.");
        }

        PartitionMap.ShardDestination destination = partitionMap.resolve(groupId);
        return new RouteClassification.Accepted(routeClass, groupId, destination.shardId(), destination.baseUri());
    }

    private RouteClass determineRouteClass(String remainder) {
        if (remainder.isEmpty()) {
            return RouteClass.PUBLIC_REST;
        }
        if (remainder.equals(INTERNAL_SEGMENT) || remainder.startsWith(INTERNAL_PREFIX)) {
            if (remainder.startsWith(INTERNAL_EVENTS_PREFIX)
                    && remainder.length() > INTERNAL_EVENTS_PREFIX.length()) {
                return RouteClass.PRIVATE_EVENT;
            }
            return null;
        }
        return RouteClass.PUBLIC_REST;
    }

    private boolean isPortAllowed(RouteClass routeClass, int localPort) {
        return switch (routeClass) {
            case PUBLIC_REST -> localPort == publicPort;
            case PRIVATE_EVENT -> localPort == internalPort;
        };
    }

    private static RouteClassification.Rejected checkPathSyntax(String path) {
        boolean previousWasSlash = false;
        int segmentStart = 1;
        for (int index = 0; index < path.length(); index++) {
            char ch = path.charAt(index);
            if (ch <= 0x1F || ch == 0x7F) {
                return RouteClassification.Rejected.invalidRoutingPath("Request path contains control characters.");
            }
            if (ch == '\\') {
                return RouteClassification.Rejected.invalidRoutingPath("Request path contains backslashes.");
            }
            if (ch == ';') {
                return RouteClassification.Rejected.invalidRoutingPath("Request path contains matrix parameters.");
            }
            if (ch == '%' && index + 2 < path.length() && isForbiddenPercentEncoding(path, index)) {
                return RouteClassification.Rejected.invalidRoutingPath(
                        "Request path contains encoded separator or dot characters.");
            }
            if (ch == '/') {
                if (previousWasSlash) {
                    return RouteClassification.Rejected.invalidRoutingPath("Request path contains empty segments.");
                }
                if (index > segmentStart && isDotSegment(path, segmentStart, index)) {
                    return RouteClassification.Rejected.invalidRoutingPath("Request path contains dot segments.");
                }
                previousWasSlash = true;
                segmentStart = index + 1;
            } else {
                previousWasSlash = false;
            }
        }
        if (path.length() > segmentStart && isDotSegment(path, segmentStart, path.length())) {
            return RouteClassification.Rejected.invalidRoutingPath("Request path contains dot segments.");
        }
        return null;
    }

    private static boolean isForbiddenPercentEncoding(String path, int percentIndex) {
        char first = Character.toLowerCase(path.charAt(percentIndex + 1));
        char second = Character.toLowerCase(path.charAt(percentIndex + 2));
        return (first == '2' && (second == 'f' || second == 'e'))
                || (first == '5' && second == 'c');
    }

    private static boolean isDotSegment(String path, int start, int end) {
        int length = end - start;
        if (length == 1) {
            return path.charAt(start) == '.';
        }
        if (length == 2) {
            return path.charAt(start) == '.' && path.charAt(start + 1) == '.';
        }
        return false;
    }
}

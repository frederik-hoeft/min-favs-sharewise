package de.hsh.favs.sharewise.routing;

import java.net.URI;
import java.util.Objects;

/** Immutable outcome of classifying a raw incoming request before proxy dispatch. */
public sealed interface RouteClassification {

    record Accepted(
            RouteClass routeClass,
            String groupId,
            String shardId,
            URI upstreamBaseUri) implements RouteClassification {

        public Accepted {
            Objects.requireNonNull(routeClass, "routeClass");
            Objects.requireNonNull(groupId, "groupId");
            Objects.requireNonNull(shardId, "shardId");
            Objects.requireNonNull(upstreamBaseUri, "upstreamBaseUri");
        }
    }

    record Rejected(int status, String code, String title, String detail) implements RouteClassification {

        public static Rejected invalidRoutingPath(String detail) {
            return new Rejected(400, "invalid_routing_path", "Invalid routing path", detail);
        }

        public static Rejected routeNotFound(String detail) {
            return new Rejected(404, "route_not_found", "Route not found", detail);
        }
    }
}

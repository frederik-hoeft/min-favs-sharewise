package de.hsh.favs.sharewise.routing;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;

import de.hsh.favs.sharewise.routing.PartitionMap.PartitionRule;
import de.hsh.favs.sharewise.routing.PartitionMap.ShardConfig;
import java.net.URI;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** Covers P96A-T03 and P96A-T04 (plus port separation from P96A-T11 at unit level). */
class FinanceRouteClassifierTests {

    private static final int PUBLIC_PORT = 8080;
    private static final int INTERNAL_PORT = 8443;
    private static final String GROUP_A = "01900000-0000-7000-8000-000000000002";
    private static final String GROUP_B = "01900000-0000-7000-8000-00000000000c";

    private FinanceRouteClassifier classifier;

    @BeforeEach
    void setUp() {
        String hex = "0123456789abcdef";
        List<PartitionRule> rules = new ArrayList<>();
        for (int index = 0; index < hex.length(); index++) {
            rules.add(new PartitionRule(String.valueOf(hex.charAt(index)), index < 8 ? "shard-a" : "shard-b"));
        }
        PartitionMap map = PartitionMap.build(
                Map.of(
                        "shard-a", new ShardConfig(URI.create("https://finance-a.internal:8443")),
                        "shard-b", new ShardConfig(URI.create("https://finance-b.internal:8443"))),
                rules,
                false);
        classifier = new FinanceRouteClassifier(map, PUBLIC_PORT, INTERNAL_PORT);
    }

    @Test
    void p96aT03ResolvesSameShardForPublicRestAndPrivateEventPaths() {
        RouteClassification.Accepted publicRoot = assertInstanceOf(
                RouteClassification.Accepted.class,
                classifier.classify(PUBLIC_PORT, "/api/finance/v1/groups/" + GROUP_A));
        assertEquals(RouteClass.PUBLIC_REST, publicRoot.routeClass());
        assertEquals("shard-a", publicRoot.shardId());
        assertEquals(GROUP_A, publicRoot.groupId());

        RouteClassification.Accepted publicExpenses = assertInstanceOf(
                RouteClassification.Accepted.class,
                classifier.classify(PUBLIC_PORT, "/api/finance/v1/groups/" + GROUP_A + "/expenses"));
        assertEquals(RouteClass.PUBLIC_REST, publicExpenses.routeClass());
        assertEquals("shard-a", publicExpenses.shardId());

        RouteClassification.Accepted privateEvent = assertInstanceOf(
                RouteClassification.Accepted.class,
                classifier.classify(INTERNAL_PORT, "/api/finance/v1/groups/" + GROUP_A + "/internal/events/member-added"));
        assertEquals(RouteClass.PRIVATE_EVENT, privateEvent.routeClass());
        assertEquals("shard-a", privateEvent.shardId());

        RouteClassification.Accepted shardB = assertInstanceOf(
                RouteClassification.Accepted.class,
                classifier.classify(INTERNAL_PORT, "/api/finance/v1/groups/" + GROUP_B + "/internal/events/group-created"));
        assertEquals("shard-b", shardB.shardId());
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "/api/finance/v1/groups/01900000-0000-7000-8000-00000000000A/expenses",
            "/api/finance/v1/groups/01900000-0000-4000-8000-000000000002/expenses",
            "/api/finance/v1/groups/" + GROUP_A + "/expenses%2f1",
            "/api/finance/v1/groups/" + GROUP_A + "/expenses%2F1",
            "/api/finance/v1/groups/" + GROUP_A + "/expenses%5c1",
            "/api/finance/v1/groups/" + GROUP_A + "/expenses\\1",
            "/api/finance/v1/groups/" + GROUP_A + "/../groups/" + GROUP_B,
            "/api/finance/v1/groups/" + GROUP_A + "/./expenses",
            "/api/finance/v1/groups/" + GROUP_A + "/%2e%2e/other",
            "/api/finance/v1/groups/" + GROUP_A + "//expenses",
            "/api/finance/v1/groups/" + GROUP_A + ";v=1/expenses",
            "/api/finance/v1/groups/" + GROUP_A + "/exp\nenses"
    })
    void p96aT04RejectsMalformedPathsWith400InvalidRoutingPath(String path) {
        RouteClassification.Rejected rejected = assertInstanceOf(
                RouteClassification.Rejected.class,
                classifier.classify(PUBLIC_PORT, path));
        assertEquals(400, rejected.status());
        assertEquals("invalid_routing_path", rejected.code());
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "/api/finance/v1/groups",
            "/api/finance/v1/groups/",
            "/api/iam/v1/users/me",
            "/api/finance/v1/groups/" + GROUP_A + "/",
            "/api/finance/v1/groups/" + GROUP_A + "/expenses/",
            "/api/finance/v1/groups/" + GROUP_A + "/internal",
            "/api/finance/v1/groups/" + GROUP_A + "/internal/",
            "/api/finance/v1/groups/" + GROUP_A + "/internal/events",
            "/api/finance/v1/groups/" + GROUP_A + "/internal/events/",
            "/api/finance/v1/groups/" + GROUP_A + "/internal/other",
            "/api/finance/v1/groups/" + GROUP_A + "/internal/events/member-added"
    })
    void p96aT04AndT11RejectUnknownAndCrossPortPathsOnPublicPort(String path) {
        RouteClassification.Rejected rejected = assertInstanceOf(
                RouteClassification.Rejected.class,
                classifier.classify(PUBLIC_PORT, path));
        assertEquals(404, rejected.status());
        assertEquals("route_not_found", rejected.code());
    }

    @Test
    void rejectsPublicRestOnInternalPortAndUnknownPorts() {
        RouteClassification.Rejected onInternal = assertInstanceOf(
                RouteClassification.Rejected.class,
                classifier.classify(INTERNAL_PORT, "/api/finance/v1/groups/" + GROUP_A + "/expenses"));
        assertEquals(404, onInternal.status());
        assertEquals("route_not_found", onInternal.code());

        RouteClassification.Rejected onUnknown = assertInstanceOf(
                RouteClassification.Rejected.class,
                classifier.classify(9999, "/api/finance/v1/groups/" + GROUP_A + "/expenses"));
        assertEquals(404, onUnknown.status());
        assertEquals("route_not_found", onUnknown.code());
    }

    @Test
    void rejectsInvalidOrDuplicateConnectorPorts() {
        PartitionMap map = PartitionMap.build(
                Map.of("shard-a", new ShardConfig(URI.create("https://finance-a.internal:8443"))),
                allToA(),
                false);
        assertThrows(IllegalArgumentException.class, () -> new FinanceRouteClassifier(map, 0, 8443));
        assertThrows(IllegalArgumentException.class, () -> new FinanceRouteClassifier(map, 8080, 0));
        assertThrows(IllegalArgumentException.class, () -> new FinanceRouteClassifier(map, 8080, 8080));
    }

    private static List<PartitionRule> allToA() {
        String hex = "0123456789abcdef";
        List<PartitionRule> rules = new ArrayList<>();
        for (int index = 0; index < hex.length(); index++) {
            rules.add(new PartitionRule(String.valueOf(hex.charAt(index)), "shard-a"));
        }
        return rules;
    }
}

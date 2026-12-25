package de.hsh.favs.sharewise.routing;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import de.hsh.favs.sharewise.routing.PartitionMap.PartitionRule;
import de.hsh.favs.sharewise.routing.PartitionMap.ShardConfig;
import java.net.URI;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

class RouteClassificationFilterTests {

    private static final String GROUP_ID = "01900000-0000-7000-8000-000000000002";

    @Test
    void writesProblemDetailAndStopsChainOnRejectionWithoutEchoingSecrets() throws Exception {
        RouteClassificationFilter filter = new RouteClassificationFilter(classifier());
        MockHttpServletRequest request = new MockHttpServletRequest(
                "GET", "/api/finance/v1/groups/01900000-0000-4000-8000-000000000002/expenses");
        request.setLocalPort(8080);
        request.addHeader("Authorization", "Bearer top-secret-token");
        MockHttpServletResponse response = new MockHttpServletResponse();
        AtomicBoolean chainCalled = new AtomicBoolean();

        filter.doFilter(request, response, (req, res) -> chainCalled.set(true));

        assertFalse(chainCalled.get());
        assertEquals(400, response.getStatus());
        assertEquals("application/problem+json;charset=UTF-8", response.getContentType());
        assertEquals("no-store", response.getHeader("Cache-Control"));
        String body = response.getContentAsString();
        assertTrue(body.contains("\"code\":\"invalid_routing_path\""));
        assertTrue(body.contains("\"status\":400"));
        assertFalse(body.contains("top-secret-token"));
        assertFalse(body.contains("01900000-0000-4000-8000-000000000002"));
    }

    @Test
    void attachesClassificationAttributeAndContinuesChainWhenAccepted() throws Exception {
        RouteClassificationFilter filter = new RouteClassificationFilter(classifier());
        MockHttpServletRequest request = new MockHttpServletRequest(
                "POST", "/api/finance/v1/groups/" + GROUP_ID + "/internal/events/member-added");
        request.setLocalPort(8443);
        MockHttpServletResponse response = new MockHttpServletResponse();
        AtomicBoolean chainCalled = new AtomicBoolean();

        filter.doFilter(request, response, (req, res) -> chainCalled.set(true));

        assertTrue(chainCalled.get());
        RouteClassification.Accepted accepted = (RouteClassification.Accepted) request.getAttribute(
                RouteClassificationFilter.CLASSIFICATION_ATTRIBUTE);
        assertNotNull(accepted);
        assertEquals(RouteClass.PRIVATE_EVENT, accepted.routeClass());
        assertEquals("shard-a", accepted.shardId());
    }

    private static FinanceRouteClassifier classifier() {
        String hex = "0123456789abcdef";
        List<PartitionRule> rules = new ArrayList<>();
        for (int index = 0; index < hex.length(); index++) {
            rules.add(new PartitionRule(String.valueOf(hex.charAt(index)), "shard-a"));
        }
        PartitionMap map = PartitionMap.build(
                Map.of("shard-a", new ShardConfig(URI.create("https://finance-a.internal:8443"))),
                rules,
                false);
        return new FinanceRouteClassifier(map, 8080, 8443);
    }
}

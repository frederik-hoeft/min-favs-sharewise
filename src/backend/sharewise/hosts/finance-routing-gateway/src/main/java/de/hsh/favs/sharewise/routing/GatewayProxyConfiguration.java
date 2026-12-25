package de.hsh.favs.sharewise.routing;

import static org.springframework.cloud.gateway.server.mvc.filter.BeforeFilterFunctions.removeRequestHeader;
import static org.springframework.cloud.gateway.server.mvc.filter.BeforeFilterFunctions.uri;
import static org.springframework.cloud.gateway.server.mvc.handler.GatewayRouterFunctions.route;
import static org.springframework.cloud.gateway.server.mvc.handler.HandlerFunctions.http;

import de.hsh.favs.sharewise.routing.PartitionMap.ShardDestination;
import de.hsh.favs.sharewise.routing.RoutingProperties.ResilienceConfig;
import io.github.resilience4j.bulkhead.Bulkhead;
import io.github.resilience4j.bulkhead.BulkheadConfig;
import io.github.resilience4j.bulkhead.BulkheadRegistry;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerConfig;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import java.net.http.HttpClient;
import java.time.Duration;
import java.util.Comparator;
import java.util.List;
import org.apache.catalina.connector.Connector;
import org.apache.coyote.http11.Http11NioProtocol;
import org.springframework.boot.tomcat.servlet.TomcatServletWebServerFactory;
import org.springframework.boot.web.server.WebServerFactoryCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.client.ClientHttpRequestFactory;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.web.servlet.function.RequestPredicate;
import org.springframework.web.servlet.function.RouterFunction;
import org.springframework.web.servlet.function.ServerResponse;

/**
 * Wires the dual application connector, JDK {@link HttpClient} transport (no redirects, no retries),
 * per-shard Resilience4j registries and one Spring Cloud Gateway WebMVC route per allowlisted shard.
 */
@Configuration
public class GatewayProxyConfiguration {

    private static final int MAX_HTTP_REQUEST_HEADER_SIZE_BYTES = 32 * 1024;

    @Bean
    public WebServerFactoryCustomizer<TomcatServletWebServerFactory> internalConnectorCustomizer(
            RoutingProperties properties) {
        return factory -> {
            Connector internalConnector = new Connector(Http11NioProtocol.class.getName());
            internalConnector.setPort(properties.internalPort());
            if (internalConnector.getProtocolHandler() instanceof Http11NioProtocol protocol) {
                protocol.setMaxHttpHeaderSize(MAX_HTTP_REQUEST_HEADER_SIZE_BYTES);
            }
            factory.addAdditionalConnectors(internalConnector);
        };
    }

    @Bean
    public ClientHttpRequestFactory gatewayClientHttpRequestFactory(RoutingProperties properties) {
        ResilienceConfig resilience = properties.resilience();
        HttpClient httpClient = HttpClient.newBuilder()
                .version(HttpClient.Version.HTTP_1_1)
                .followRedirects(HttpClient.Redirect.NEVER)
                .connectTimeout(resilience.connectTimeout())
                .build();
        JdkClientHttpRequestFactory factory = new JdkClientHttpRequestFactory(httpClient);
        factory.setReadTimeout(resilience.readTimeout());
        return factory;
    }

    @Bean
    public CircuitBreakerRegistry shardCircuitBreakerRegistry(RoutingProperties properties) {
        ResilienceConfig resilience = properties.resilience();
        CircuitBreakerConfig config = CircuitBreakerConfig.custom()
                .failureRateThreshold(resilience.circuitBreakerFailureRateThreshold())
                .minimumNumberOfCalls(resilience.circuitBreakerMinimumNumberOfCalls())
                .slidingWindowType(CircuitBreakerConfig.SlidingWindowType.COUNT_BASED)
                .slidingWindowSize(resilience.circuitBreakerSlidingWindowSize())
                .waitDurationInOpenState(resilience.circuitBreakerWaitDurationInOpenState())
                .permittedNumberOfCallsInHalfOpenState(resilience.circuitBreakerPermittedNumberOfCallsInHalfOpenState())
                .automaticTransitionFromOpenToHalfOpenEnabled(true)
                .recordResult(result -> result instanceof Integer status
                        && ShardResilienceFilter.isUpstreamFailureStatus(status))
                .build();
        return CircuitBreakerRegistry.of(config);
    }

    @Bean
    public BulkheadRegistry shardBulkheadRegistry(RoutingProperties properties) {
        ResilienceConfig resilience = properties.resilience();
        BulkheadConfig config = BulkheadConfig.custom()
                .maxConcurrentCalls(resilience.bulkheadMaxConcurrentCalls())
                .maxWaitDuration(Duration.ZERO)
                .build();
        return BulkheadRegistry.of(config);
    }

    @Bean
    public RouterFunction<ServerResponse> financeShardRoutes(
            PartitionMap partitionMap,
            CircuitBreakerRegistry circuitBreakerRegistry,
            BulkheadRegistry bulkheadRegistry) {
        List<ShardDestination> destinations = partitionMap.shards().values().stream()
                .sorted(Comparator.comparing(ShardDestination::shardId))
                .toList();

        RouterFunction<ServerResponse> combined = null;
        for (ShardDestination destination : destinations) {
            String shardId = destination.shardId();
            CircuitBreaker breaker = circuitBreakerRegistry.circuitBreaker(shardId);
            Bulkhead bulkhead = bulkheadRegistry.bulkhead(shardId);
            RequestPredicate matchesShard = request -> {
                Object attribute = request.servletRequest()
                        .getAttribute(RouteClassificationFilter.CLASSIFICATION_ATTRIBUTE);
                return attribute instanceof RouteClassification.Accepted accepted
                        && shardId.equals(accepted.shardId());
            };
            RouterFunction<ServerResponse> shardRoute = route(shardId)
                    .route(matchesShard, http())
                    .before(uri(destination.baseUri()))
                    .before(removeRequestHeader("Host"))
                    .filter(new ShardResilienceFilter(shardId, breaker, bulkhead))
                    .build();
            combined = combined == null ? shardRoute : combined.and(shardRoute);
        }
        return combined;
    }
}

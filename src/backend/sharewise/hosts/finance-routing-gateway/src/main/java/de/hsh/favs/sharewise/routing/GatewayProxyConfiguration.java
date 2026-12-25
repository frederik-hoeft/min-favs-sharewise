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
import io.github.resilience4j.micrometer.tagged.TaggedBulkheadMetrics;
import io.github.resilience4j.micrometer.tagged.TaggedCircuitBreakerMetrics;
import io.micrometer.core.instrument.Meter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Tag;
import io.micrometer.core.instrument.config.MeterFilter;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import org.apache.catalina.connector.Connector;
import org.apache.commons.logging.Log;
import org.apache.commons.logging.LogFactory;
import org.apache.coyote.http11.Http11NioProtocol;
import org.springframework.boot.ssl.SslBundle;
import org.springframework.boot.ssl.SslBundles;
import org.springframework.boot.tomcat.SslConnectorCustomizer;
import org.springframework.boot.tomcat.servlet.TomcatServletWebServerFactory;
import org.springframework.boot.web.server.Ssl;
import org.springframework.boot.web.server.WebServerFactoryCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.client.ClientHttpRequestFactory;
import org.springframework.web.servlet.function.RequestPredicate;
import org.springframework.web.servlet.function.RouterFunction;
import org.springframework.web.servlet.function.ServerResponse;

/**
 * Wires the dual application connector (with optional SSL bundle termination), reloadable JDK {@code HttpClient}
 * transport (no redirects, no retries, fail-closed TLS), per-shard Resilience4j registries, bounded Micrometer
 * metrics and one Spring Cloud Gateway WebMVC route per allowlisted shard.
 */
@Configuration
public class GatewayProxyConfiguration {

    private static final Log LOG = LogFactory.getLog(GatewayProxyConfiguration.class);
    private static final int MAX_HTTP_REQUEST_HEADER_SIZE_BYTES = 32 * 1024;
    private static final String GROUPS_PREFIX = "/api/finance/v1/groups/";

    @Bean
    public WebServerFactoryCustomizer<TomcatServletWebServerFactory> internalConnectorCustomizer(
            RoutingProperties properties,
            SslBundles sslBundles) {
        return factory -> {
            Connector internalConnector = new Connector(Http11NioProtocol.class.getName());
            internalConnector.setPort(properties.internalPort());
            if (internalConnector.getProtocolHandler() instanceof Http11NioProtocol protocol) {
                protocol.setMaxHttpHeaderSize(MAX_HTTP_REQUEST_HEADER_SIZE_BYTES);
            }
            String internalBundleName = properties.tls().internalSslBundle();
            if (internalBundleName != null) {
                SslBundle initialBundle = requireKeyBundle(internalBundleName, sslBundles.getBundle(internalBundleName));
                SslConnectorCustomizer sslCustomizer = new SslConnectorCustomizer(
                        LOG, internalConnector, Ssl.ClientAuth.NONE);
                sslCustomizer.customize(initialBundle, Map.of());
                sslBundles.addBundleUpdateHandler(
                        internalBundleName,
                        updatedBundle -> sslCustomizer.update(null, requireKeyBundle(internalBundleName, updatedBundle)));
            }
            factory.addAdditionalConnectors(internalConnector);
        };
    }

    @Bean
    public ClientHttpRequestFactory gatewayClientHttpRequestFactory(
            RoutingProperties properties,
            SslBundles sslBundles) {
        return ReloadableJdkClientHttpRequestFactory.create(properties, sslBundles);
    }

    @Bean
    public CircuitBreakerRegistry shardCircuitBreakerRegistry(
            RoutingProperties properties,
            MeterRegistry meterRegistry) {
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
        CircuitBreakerRegistry registry = CircuitBreakerRegistry.of(config);
        TaggedCircuitBreakerMetrics.ofCircuitBreakerRegistry(registry).bindTo(meterRegistry);
        return registry;
    }

    @Bean
    public BulkheadRegistry shardBulkheadRegistry(
            RoutingProperties properties,
            MeterRegistry meterRegistry) {
        ResilienceConfig resilience = properties.resilience();
        BulkheadConfig config = BulkheadConfig.custom()
                .maxConcurrentCalls(resilience.bulkheadMaxConcurrentCalls())
                .maxWaitDuration(Duration.ZERO)
                .build();
        BulkheadRegistry registry = BulkheadRegistry.of(config);
        TaggedBulkheadMetrics.ofBulkheadRegistry(registry).bindTo(meterRegistry);
        return registry;
    }

    @Bean
    public MeterFilter redactFinanceGroupUriTags() {
        return new MeterFilter() {
            @Override
            public Meter.Id map(Meter.Id id) {
                String uriTag = id.getTag("uri");
                if (uriTag == null || !uriTag.startsWith(GROUPS_PREFIX)) {
                    return id;
                }
                List<Tag> tags = new ArrayList<>();
                for (Tag tag : id.getTags()) {
                    if ("uri".equals(tag.getKey())) {
                        tags.add(Tag.of("uri", "/api/finance/v1/groups/{groupId}"));
                    } else {
                        tags.add(tag);
                    }
                }
                return id.replaceTags(tags);
            }
        };
    }

    @Bean
    public RouterFunction<ServerResponse> financeShardRoutes(
            PartitionMap partitionMap,
            CircuitBreakerRegistry circuitBreakerRegistry,
            BulkheadRegistry bulkheadRegistry,
            MeterRegistry meterRegistry) {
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
                    .filter(new ShardResilienceFilter(shardId, breaker, bulkhead, meterRegistry))
                    .build();
            combined = combined == null ? shardRoute : combined.and(shardRoute);
        }
        return combined;
    }

    private static SslBundle requireKeyBundle(String bundleName, SslBundle bundle) {
        if (bundle.getStores() == null || bundle.getStores().getKeyStore() == null) {
            throw new IllegalStateException(
                    "Internal connector SSL bundle '" + bundleName + "' must configure key store material.");
        }
        return bundle;
    }
}

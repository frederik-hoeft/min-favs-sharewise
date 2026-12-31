package de.hsh.favs.sharewise.routing;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** Wires the fail-closed partition map, route classifier and classification filter. */
@Configuration
@EnableConfigurationProperties(RoutingProperties.class)
public class RoutingConfiguration {

    @Bean
    public PartitionMap partitionMap(RoutingProperties properties) {
        return PartitionMap.build(
                properties.shards(), properties.partitions(), properties.allowPlaintextUpstreams());
    }

    @Bean
    public FinanceRouteClassifier financeRouteClassifier(PartitionMap partitionMap, RoutingProperties properties) {
        return new FinanceRouteClassifier(partitionMap, properties.publicPort(), properties.internalPort());
    }

    @Bean
    public RouteClassificationFilter routeClassificationFilter(FinanceRouteClassifier classifier) {
        return new RouteClassificationFilter(classifier);
    }
}

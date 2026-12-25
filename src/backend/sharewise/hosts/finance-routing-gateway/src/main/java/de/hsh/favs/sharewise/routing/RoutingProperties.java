package de.hsh.favs.sharewise.routing;

import de.hsh.favs.sharewise.routing.PartitionMap.PartitionRule;
import de.hsh.favs.sharewise.routing.PartitionMap.ShardConfig;
import java.util.List;
import java.util.Map;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Immutable routing configuration bound from {@code sharewise.routing.*}.
 * Covers the three distinct listener ports (public, internal, management), the plaintext upstream flag,
 * allowlisted shards and partition rules. Validation is enforced fail-closed at startup.
 */
@ConfigurationProperties("sharewise.routing")
public record RoutingProperties(
        int publicPort,
        int internalPort,
        int managementPort,
        boolean allowPlaintextUpstreams,
        Map<String, ShardConfig> shards,
        List<PartitionRule> partitions) {

    public RoutingProperties {
        validatePort("publicPort", publicPort);
        validatePort("internalPort", internalPort);
        validatePort("managementPort", managementPort);
        if (publicPort == internalPort || publicPort == managementPort || internalPort == managementPort) {
            throw new IllegalArgumentException(
                    "publicPort, internalPort and managementPort must be pairwise distinct: "
                            + "publicPort=" + publicPort
                            + ", internalPort=" + internalPort
                            + ", managementPort=" + managementPort);
        }
        shards = shards == null ? Map.of() : Map.copyOf(shards);
        partitions = partitions == null ? List.of() : List.copyOf(partitions);
    }

    private static void validatePort(String name, int port) {
        if (port <= 0 || port > 65535) {
            throw new IllegalArgumentException(name + " must be between 1 and 65535: " + port);
        }
    }
}

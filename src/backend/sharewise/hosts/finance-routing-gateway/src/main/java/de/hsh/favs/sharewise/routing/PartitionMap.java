package de.hsh.favs.sharewise.routing;

import java.net.URI;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Immutable hierarchical radix-16 partition map over canonical lowercase UUIDv7 suffixes.
 * Digits are indexed from the last character backwards; lookup selects the longest matching suffix.
 * Construction fails closed on incomplete coverage, overlaps, duplicates, unknown shards or invalid URIs.
 */
public final class PartitionMap {

    private static final int RADIX = 16;

    private final Node root;
    private final Map<String, ShardDestination> shards;

    private PartitionMap(Node root, Map<String, ShardDestination> shards) {
        this.root = root;
        this.shards = shards;
    }

    public static PartitionMap build(
            Map<String, ShardConfig> rawShards,
            List<PartitionRule> rules,
            boolean allowPlaintextUpstreams) {
        Objects.requireNonNull(rawShards, "rawShards");
        Objects.requireNonNull(rules, "rules");

        if (rawShards.isEmpty()) {
            throw new IllegalArgumentException("At least one Finance shard must be configured.");
        }
        Map<String, ShardDestination> validatedShards = validateShards(rawShards, allowPlaintextUpstreams);

        if (rules.isEmpty()) {
            throw new IllegalArgumentException("Partition map must not be empty.");
        }
        Node root = new Node("");
        for (PartitionRule rule : rules) {
            if (rule == null) {
                throw new IllegalArgumentException("Partition rule must not be null.");
            }
            insertRule(root, rule, validatedShards);
        }
        validateComplete(root);
        return new PartitionMap(root, Map.copyOf(validatedShards));
    }

    /**
     * Resolves a canonical lowercase RFC 9562 UUIDv7 group ID to its unique shard destination.
     *
     * @throws IllegalArgumentException if {@code groupId} is not a canonical lowercase UUIDv7.
     */
    public ShardDestination resolve(String groupId) {
        if (!CanonicalUuidV7.isValid(groupId)) {
            throw new IllegalArgumentException("Expected canonical lowercase UUIDv7 group ID.");
        }
        Node current = root;
        for (int index = groupId.length() - 1; index >= 0; index--) {
            char ch = groupId.charAt(index);
            if (ch == '-') {
                continue;
            }
            int digit = hexDigitValue(ch);
            Node next = current.children[digit];
            if (next == null) {
                break;
            }
            current = next;
            if (current.destination != null) {
                return current.destination;
            }
        }
        throw new IllegalStateException("Partition map failed to resolve a valid UUIDv7 group ID.");
    }

    public Map<String, ShardDestination> shards() {
        return shards;
    }

    private static Map<String, ShardDestination> validateShards(
            Map<String, ShardConfig> rawShards,
            boolean allowPlaintextUpstreams) {
        Map<String, ShardDestination> validated = new HashMap<>();
        for (Map.Entry<String, ShardConfig> entry : rawShards.entrySet()) {
            String shardId = entry.getKey();
            if (shardId == null || shardId.isBlank()) {
                throw new IllegalArgumentException("Shard ID must not be blank.");
            }
            ShardConfig config = entry.getValue();
            if (config == null || config.baseUri() == null) {
                throw new IllegalArgumentException("Shard '" + shardId + "' must configure a baseUri.");
            }
            URI baseUri = validateBaseUri(shardId, config.baseUri(), allowPlaintextUpstreams);
            validated.put(shardId, new ShardDestination(shardId, baseUri));
        }
        return validated;
    }

    private static URI validateBaseUri(String shardId, URI uri, boolean allowPlaintextUpstreams) {
        String scheme = uri.getScheme();
        boolean isHttps = "https".equalsIgnoreCase(scheme);
        boolean isHttp = "http".equalsIgnoreCase(scheme);
        if (!isHttps && !(isHttp && allowPlaintextUpstreams)) {
            throw new IllegalArgumentException(
                    "Shard '" + shardId + "' baseUri must use https unless allowPlaintextUpstreams is enabled: " + uri);
        }
        if (uri.getHost() == null || uri.getHost().isBlank()) {
            throw new IllegalArgumentException("Shard '" + shardId + "' baseUri must include a host: " + uri);
        }
        if (uri.getRawUserInfo() != null) {
            throw new IllegalArgumentException("Shard '" + shardId + "' baseUri must not contain userinfo.");
        }
        if (uri.getRawQuery() != null) {
            throw new IllegalArgumentException("Shard '" + shardId + "' baseUri must not contain a query string.");
        }
        if (uri.getRawFragment() != null) {
            throw new IllegalArgumentException("Shard '" + shardId + "' baseUri must not contain a fragment.");
        }
        return uri;
    }

    private static void insertRule(
            Node root,
            PartitionRule rule,
            Map<String, ShardDestination> validatedShards) {
        String suffix = rule.suffix();
        if (suffix == null || suffix.isEmpty()) {
            throw new IllegalArgumentException("Partition suffix must not be empty.");
        }
        for (int index = 0; index < suffix.length(); index++) {
            if (hexDigitValue(suffix.charAt(index)) < 0) {
                throw new IllegalArgumentException(
                        "Partition suffix '" + suffix + "' must contain only lowercase hexadecimal digits [0-9a-f].");
            }
        }
        String shardId = rule.shard();
        if (shardId == null || !validatedShards.containsKey(shardId)) {
            throw new IllegalArgumentException(
                    "Partition suffix '" + suffix + "' references unknown shard '" + shardId + "'.");
        }

        Node current = root;
        for (int index = suffix.length() - 1; index >= 0; index--) {
            if (current.destination != null) {
                throw new IllegalArgumentException(
                        "Partition suffix '" + suffix + "' overlaps already assigned ancestor suffix '"
                                + current.suffix + "'.");
            }
            char ch = suffix.charAt(index);
            int digit = hexDigitValue(ch);
            Node child = current.children[digit];
            if (child == null) {
                child = new Node(ch + current.suffix);
                current.children[digit] = child;
                current.hasChildren = true;
            }
            current = child;
        }
        if (current.destination != null) {
            throw new IllegalArgumentException("Duplicate partition suffix '" + suffix + "'.");
        }
        if (current.hasChildren) {
            throw new IllegalArgumentException(
                    "Partition suffix '" + suffix + "' cannot be both assigned and subdivided.");
        }
        current.destination = validatedShards.get(shardId);
    }

    private static void validateComplete(Node node) {
        if (node.destination != null) {
            if (node.hasChildren) {
                throw new IllegalArgumentException(
                        "Partition suffix '" + node.suffix + "' cannot be both assigned and subdivided.");
            }
            return;
        }
        for (int digit = 0; digit < RADIX; digit++) {
            Node child = node.children[digit];
            if (child == null) {
                String missingSuffix = Character.forDigit(digit, RADIX) + node.suffix;
                throw new IllegalArgumentException(
                        "Incomplete partition map: missing coverage for suffix '" + missingSuffix + "'.");
            }
            validateComplete(child);
        }
    }

    private static int hexDigitValue(char ch) {
        if (ch >= '0' && ch <= '9') {
            return ch - '0';
        }
        if (ch >= 'a' && ch <= 'f') {
            return 10 + (ch - 'a');
        }
        return -1;
    }

    /** Allowlisted upstream destination for one logical shard. */
    public record ShardConfig(URI baseUri) {
    }

    /** Assignment of one lowercase hexadecimal UUIDv7 suffix to an allowlisted shard ID. */
    public record PartitionRule(String suffix, String shard) {
    }

    /** Validated target shard resolved from the partition map. */
    public record ShardDestination(String shardId, URI baseUri) {
    }

    private static final class Node {
        private final String suffix;
        private final Node[] children = new Node[RADIX];
        private boolean hasChildren;
        private ShardDestination destination;

        private Node(String suffix) {
            this.suffix = suffix;
        }
    }
}

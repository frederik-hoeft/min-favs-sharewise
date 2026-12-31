package de.hsh.favs.sharewise.routing;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import de.hsh.favs.sharewise.routing.PartitionMap.PartitionRule;
import de.hsh.favs.sharewise.routing.PartitionMap.ShardConfig;
import java.net.URI;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** Covers P96A-T01 and P96A-T02. */
class PartitionMapTests {

    private static final String HEX = "0123456789abcdef";
    private static final Map<String, ShardConfig> HTTPS_SHARDS = Map.of(
            "shard-a", new ShardConfig(URI.create("https://finance-a.internal:8443")),
            "shard-b", new ShardConfig(URI.create("https://finance-b.internal:8443")));

    @Test
    void p96aT01FlatAndSubdividedMapsResolveLongestMatchingSuffix() {
        List<PartitionRule> flatRules = new ArrayList<>();
        for (int index = 0; index < HEX.length(); index++) {
            String digit = String.valueOf(HEX.charAt(index));
            flatRules.add(new PartitionRule(digit, index < 8 ? "shard-a" : "shard-b"));
        }
        PartitionMap flat = PartitionMap.build(HTTPS_SHARDS, flatRules, false);

        for (int index = 0; index < HEX.length(); index++) {
            String groupId = uuidEndingWith(String.valueOf(HEX.charAt(index)));
            String expected = index < 8 ? "shard-a" : "shard-b";
            assertEquals(expected, flat.resolve(groupId).shardId(), "groupId=" + groupId);
        }

        List<PartitionRule> subdividedRules = new ArrayList<>();
        for (int index = 0; index < HEX.length(); index++) {
            String digit = String.valueOf(HEX.charAt(index));
            if ("5".equals(digit)) {
                for (int inner = 0; inner < HEX.length(); inner++) {
                    String prefix = String.valueOf(HEX.charAt(inner));
                    subdividedRules.add(new PartitionRule(prefix + "5", "a".equals(prefix) ? "shard-b" : "shard-a"));
                }
            } else {
                subdividedRules.add(new PartitionRule(digit, index < 8 ? "shard-a" : "shard-b"));
            }
        }
        PartitionMap subdivided = PartitionMap.build(HTTPS_SHARDS, subdividedRules, false);

        for (int last = 0; last < HEX.length(); last++) {
            String lastDigit = String.valueOf(HEX.charAt(last));
            for (int prev = 0; prev < HEX.length(); prev++) {
                String prevDigit = String.valueOf(HEX.charAt(prev));
                String groupId = uuidEndingWith(prevDigit + lastDigit);
                String flatShard = flat.resolve(groupId).shardId();
                String subdividedShard = subdivided.resolve(groupId).shardId();
                if ("a".equals(prevDigit) && "5".equals(lastDigit)) {
                    assertEquals("shard-b", subdividedShard);
                } else {
                    assertEquals(flatShard, subdividedShard, "Subdivision must change only a5: " + groupId);
                }
            }
        }
    }

    @Test
    void p96aT02RejectsIncompleteOrAmbiguousMapsAndInvalidUris() {
        List<PartitionRule> missingDigit = flatAllToA();
        missingDigit.removeFirst();
        assertInvalidMap(HTTPS_SHARDS, missingDigit, false, "0");

        List<PartitionRule> duplicate = flatAllToA();
        duplicate.add(new PartitionRule("a", "shard-b"));
        assertInvalidMap(HTTPS_SHARDS, duplicate, false, "a");

        List<PartitionRule> incompleteSubdivision = flatAllToA();
        incompleteSubdivision.removeIf(rule -> "5".equals(rule.suffix()));
        for (int index = 0; index < HEX.length() - 1; index++) {
            incompleteSubdivision.add(new PartitionRule(HEX.charAt(index) + "5", "shard-a"));
        }
        assertInvalidMap(HTTPS_SHARDS, incompleteSubdivision, false, "f5");

        List<PartitionRule> assignedAndSubdivided = flatAllToA();
        for (int index = 0; index < HEX.length(); index++) {
            assignedAndSubdivided.add(new PartitionRule(HEX.charAt(index) + "5", "shard-b"));
        }
        assertInvalidMap(HTTPS_SHARDS, assignedAndSubdivided, false, "5");

        List<PartitionRule> subdividedThenAssigned = new ArrayList<>();
        for (int index = 0; index < HEX.length(); index++) {
            String digit = String.valueOf(HEX.charAt(index));
            if ("5".equals(digit)) {
                for (int inner = 0; inner < HEX.length(); inner++) {
                    subdividedThenAssigned.add(new PartitionRule(HEX.charAt(inner) + "5", "shard-a"));
                }
            } else {
                subdividedThenAssigned.add(new PartitionRule(digit, "shard-a"));
            }
        }
        subdividedThenAssigned.add(new PartitionRule("5", "shard-b"));
        assertInvalidMap(HTTPS_SHARDS, subdividedThenAssigned, false, "5");

        List<PartitionRule> unknownShard = flatAllToA();
        unknownShard.set(0, new PartitionRule("0", "shard-missing"));
        assertInvalidMap(HTTPS_SHARDS, unknownShard, false, "shard-missing");

        List<PartitionRule> uppercase = flatAllToA();
        uppercase.set(10, new PartitionRule("A", "shard-a"));
        assertInvalidMap(HTTPS_SHARDS, uppercase, false, "A");

        List<PartitionRule> nonHex = flatAllToA();
        nonHex.set(0, new PartitionRule("g", "shard-a"));
        assertInvalidMap(HTTPS_SHARDS, nonHex, false, "g");

        Map<String, ShardConfig> plaintext = Map.of(
                "shard-a", new ShardConfig(URI.create("http://finance-a.internal:8080")));
        assertInvalidMap(plaintext, flatAllToA(), false, "https");

        PartitionMap allowedPlaintext = PartitionMap.build(plaintext, flatAllToA(), true);
        assertEquals("shard-a", allowedPlaintext.resolve(uuidEndingWith("0")).shardId());
    }

    @Test
    void rejectsShardUrisWithUserinfoQueryFragmentOrMissingHost() {
        assertInvalidMap(
                Map.of("shard-a", new ShardConfig(URI.create("https://user:secret@finance-a.internal:8443"))),
                flatAllToA(), false, "userinfo");
        assertInvalidMap(
                Map.of("shard-a", new ShardConfig(URI.create("https://finance-a.internal:8443?x=1"))),
                flatAllToA(), false, "query");
        assertInvalidMap(
                Map.of("shard-a", new ShardConfig(URI.create("https://finance-a.internal:8443#frag"))),
                flatAllToA(), false, "fragment");
        assertInvalidMap(
                Map.of("shard-a", new ShardConfig(URI.create("https:///relative"))),
                flatAllToA(), false, "host");
    }

    @Test
    void rejectsEmptyShardsEmptyRulesAndEmptyOrNullSuffixes() {
        assertInvalidMap(Map.of(), flatAllToA(), false, "At least one Finance shard");
        assertInvalidMap(HTTPS_SHARDS, List.of(), false, "must not be empty");

        List<PartitionRule> emptySuffix = flatAllToA();
        emptySuffix.set(0, new PartitionRule("", "shard-a"));
        assertInvalidMap(HTTPS_SHARDS, emptySuffix, false, "must not be empty");

        List<PartitionRule> nullSuffix = flatAllToA();
        nullSuffix.set(0, new PartitionRule(null, "shard-a"));
        assertInvalidMap(HTTPS_SHARDS, nullSuffix, false, "must not be empty");
    }

    @Test
    void resolvesThreeDigitSubdivisionWithoutAffectingOtherSuffixes() {
        List<PartitionRule> rules = new ArrayList<>();
        for (int index = 0; index < HEX.length(); index++) {
            String first = String.valueOf(HEX.charAt(index));
            if ("5".equals(first)) {
                for (int secondIdx = 0; secondIdx < HEX.length(); secondIdx++) {
                    String second = String.valueOf(HEX.charAt(secondIdx));
                    if ("a".equals(second)) {
                        for (int thirdIdx = 0; thirdIdx < HEX.length(); thirdIdx++) {
                            String third = String.valueOf(HEX.charAt(thirdIdx));
                            rules.add(new PartitionRule(third + "a5", "c".equals(third) ? "shard-b" : "shard-a"));
                        }
                    } else {
                        rules.add(new PartitionRule(second + "5", "shard-a"));
                    }
                }
            } else {
                rules.add(new PartitionRule(first, "shard-a"));
            }
        }
        PartitionMap map = PartitionMap.build(HTTPS_SHARDS, rules, false);

        assertEquals("shard-b", map.resolve(uuidEndingWith("ca5")).shardId());
        assertEquals("shard-a", map.resolve(uuidEndingWith("da5")).shardId());
        assertEquals("shard-a", map.resolve(uuidEndingWith("cb5")).shardId());
        assertEquals("shard-a", map.resolve(uuidEndingWith("ca4")).shardId());
    }

    private static void assertInvalidMap(
            Map<String, ShardConfig> shards,
            List<PartitionRule> rules,
            boolean allowPlaintext,
            String expectedToken) {
        IllegalArgumentException error = assertThrows(
                IllegalArgumentException.class,
                () -> PartitionMap.build(shards, rules, allowPlaintext));
        assertTrue(
                error.getMessage().contains(expectedToken),
                "Expected message containing '" + expectedToken + "', got: " + error.getMessage());
    }

    private static List<PartitionRule> flatAllToA() {
        List<PartitionRule> rules = new ArrayList<>();
        for (int index = 0; index < HEX.length(); index++) {
            rules.add(new PartitionRule(String.valueOf(HEX.charAt(index)), "shard-a"));
        }
        return rules;
    }

    static String uuidEndingWith(String suffix) {
        String tail = "000000000000";
        String replacedTail = tail.substring(0, tail.length() - suffix.length()) + suffix;
        return "01900000-0000-7000-8000-" + replacedTail;
    }
}

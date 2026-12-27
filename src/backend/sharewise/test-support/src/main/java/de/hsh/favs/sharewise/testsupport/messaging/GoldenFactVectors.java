package de.hsh.favs.sharewise.testsupport.messaging;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Shared golden test vectors for the P9.3a broker wire contract (D2).
 *
 * <p>The vectors live in {@code integration-facts/v1/golden-vectors.json} so that every producer
 * and consumer codec, including the Finance Messaging Gateway (P9.6b), runs the same cases.
 * A valid vector's body is byte-identical to the producer's encoding. Bodies that are not UTF-8
 * text are stored as {@code bodyBase64} instead of {@code bodyText}.
 */
public final class GoldenFactVectors {

    private static final String RESOURCE = "/integration-facts/v1/golden-vectors.json";

    private GoldenFactVectors() {
    }

    /**
     * One wire message and whether the contract accepts it.
     *
     * @param messageId AMQP {@code message_id}, or {@code null} when absent
     * @param body raw body bytes
     * @param headers names of the AMQP application headers
     */
    public record Vector(String name, String owner, boolean valid, String type, String messageId,
            String contentType, byte[] body, Set<String> headers) {

        public Vector {
            body = body.clone();
            headers = Set.copyOf(headers);
        }

        @Override
        public byte[] body() {
            return body.clone();
        }

        @Override
        public String toString() {
            return name;
        }
    }

    /** All vectors of one producer: {@code iam} or {@code groups}. */
    public static List<Vector> forOwner(String owner) {
        List<Vector> vectors = new ArrayList<>();
        for (JsonNode node : load()) {
            if (owner.equals(node.get("owner").asString())) {
                JsonNode messageId = node.get("messageId");
                Set<String> headers = new LinkedHashSet<>();
                if (node.has("headers")) {
                    for (JsonNode header : node.get("headers")) {
                        headers.add(header.asString());
                    }
                }
                byte[] body = node.has("bodyBase64")
                    ? Base64.getDecoder().decode(node.get("bodyBase64").asString())
                    : node.get("bodyText").asString().getBytes(StandardCharsets.UTF_8);
                vectors.add(new Vector(node.get("name").asString(), owner, node.get("valid").asBoolean(),
                    node.get("type").asString(), messageId.isNull() ? null : messageId.asString(),
                    node.get("contentType").asString(), body, headers));
            }
        }
        if (vectors.isEmpty()) {
            throw new IllegalArgumentException("no golden vectors for owner " + owner);
        }
        return vectors;
    }

    private static JsonNode load() {
        try (InputStream in = GoldenFactVectors.class.getResourceAsStream(RESOURCE)) {
            if (in == null) {
                throw new IllegalStateException("missing " + RESOURCE);
            }
            return JsonMapper.builder().build().readTree(in);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}

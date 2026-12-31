package de.hsh.favs.sharewise.testsupport.messaging;

import com.rabbitmq.client.ConnectionFactory;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * A disposable RabbitMQ vhost with the production topology for broker tests (P9.3a, D3/D4).
 *
 * <p>Connects to an external broker with administrative credentials: the dev-container
 * {@code rabbitmq} service by default, or the broker given by {@code SHAREWISE_TEST_BROKER_HOST},
 * {@code SHAREWISE_TEST_BROKER_AMQP_PORT}, {@code SHAREWISE_TEST_BROKER_MANAGEMENT_PORT},
 * {@code SHAREWISE_TEST_BROKER_ADMIN_USER} and {@code SHAREWISE_TEST_BROKER_ADMIN_PASSWORD}.
 * Each instance applies {@code deploy/rabbitmq/topology.json} to its own vhost, creates one user
 * per broker identity with a random password and the production permissions, and deletes vhost
 * and users on {@link #close()}. Only the retry delay may be shortened, so tests need not wait
 * thirty seconds. If no broker is reachable, creation fails; tests never fall back to fakes.
 */
public final class RabbitTestBroker implements AutoCloseable {

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final Duration READY_TIMEOUT = Duration.ofSeconds(60);

    private final Settings settings;
    // HTTP/1.1 keep-alive: the management server closes idle connections after about five seconds.
    private static final HttpClient HTTP = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1)
        .connectTimeout(Duration.ofSeconds(5)).build();
    private final Duration retryDelay;
    private final String vhost;
    private final String suffix;
    private final Map<String, String> passwords = new HashMap<>();
    private final List<String> users = new ArrayList<>();
    private JsonNode topology;

    /** Broker coordinates and administrative credentials. */
    public record Settings(String host, int amqpPort, int managementPort, String adminUser,
            String adminPassword) {

        public Settings {
            Objects.requireNonNull(host, "host");
            Objects.requireNonNull(adminUser, "adminUser");
            Objects.requireNonNull(adminPassword, "adminPassword");
        }

        public static Settings fromEnvironment() {
            return new Settings(setting("SHAREWISE_TEST_BROKER_HOST", "rabbitmq"),
                Integer.parseInt(setting("SHAREWISE_TEST_BROKER_AMQP_PORT", "5672")),
                Integer.parseInt(setting("SHAREWISE_TEST_BROKER_MANAGEMENT_PORT", "15672")),
                setting("SHAREWISE_TEST_BROKER_ADMIN_USER", "sharewise-admin"),
                setting("SHAREWISE_TEST_BROKER_ADMIN_PASSWORD", "rabbitmq_dev"));
        }

        private static String setting(String name, String fallback) {
            String value = System.getenv(name);
            return value == null || value.isBlank() ? fallback : value;
        }
    }

    private RabbitTestBroker(Settings settings, Duration retryDelay) {
        this.settings = settings;
        this.retryDelay = retryDelay;
        this.suffix = UUID.randomUUID().toString().substring(0, 8);
        this.vhost = "sharewise-test-" + suffix;
    }

    /** Production topology with the production retry delay. */
    public static RabbitTestBroker create() {
        return create(null);
    }

    /**
     * Production topology; {@code retryDelay} replaces the {@code x-message-ttl} of the retry
     * queues when not {@code null}.
     */
    public static RabbitTestBroker create(Duration retryDelay) {
        RabbitTestBroker broker = new RabbitTestBroker(Settings.fromEnvironment(), retryDelay);
        try {
            broker.awaitReady();
            broker.topology = topology();
            broker.provision(broker.topology);
            return broker;
        } catch (RuntimeException e) {
            try {
                broker.close();
            } catch (RuntimeException cleanup) {
                e.addSuppressed(cleanup);
            }
            throw e;
        }
    }

    /** The production topology file shared with {@code deploy/rabbitmq/broker.py}. */
    public static JsonNode topology() {
        Path start = Path.of(System.getProperty("sharewise.reactor.root", "")).toAbsolutePath().normalize();
        Path file = null;
        for (Path directory = start; directory != null; directory = directory.getParent()) {
            Path candidate = directory.resolve("deploy/rabbitmq/topology.json");
            if (Files.isRegularFile(candidate)) {
                file = candidate;
                break;
            }
        }
        if (file == null) {
            throw new IllegalStateException("deploy/rabbitmq/topology.json not found above " + start);
        }
        try {
            return JSON.readTree(Files.readString(file));
        } catch (IOException e) {
            throw new UncheckedIOException("cannot read broker topology " + file, e);
        }
    }

    public String vhost() {
        return vhost;
    }

    /** The broker user name of a topology identity in this vhost. */
    public String user(String identity) {
        return identity + "." + suffix;
    }

    /** A connection factory authenticated as one topology identity. */
    public ConnectionFactory connectionFactory(String identity) {
        String password = passwords.get(identity);
        if (password == null) {
            throw new IllegalArgumentException("unknown identity " + identity);
        }
        ConnectionFactory factory = new ConnectionFactory();
        factory.setHost(settings.host());
        factory.setPort(settings.amqpPort());
        factory.setVirtualHost(vhost);
        factory.setUsername(user(identity));
        factory.setPassword(password);
        factory.setAutomaticRecoveryEnabled(false);
        return factory;
    }

    public String host() {
        return settings.host();
    }

    public int amqpPort() {
        return settings.amqpPort();
    }

    /** The random password of a topology identity in this vhost. */
    public String password(String identity) {
        String password = passwords.get(identity);
        if (password == null) {
            throw new IllegalArgumentException("unknown identity " + identity);
        }
        return password;
    }

    /** Removes one binding, as a broken topology would. */
    public void unbind(String exchange, String queue, String routingKey) {
        request("DELETE", "/api/bindings/" + encode(vhost) + "/e/" + encode(exchange) + "/q/" + encode(queue)
            + "/" + encode(routingKey), null);
    }

    /** Adds one binding without arguments. */
    public void bind(String exchange, String queue, String routingKey) {
        ObjectNode body = JSON.createObjectNode();
        body.put("routing_key", routingKey);
        request("POST", "/api/bindings/" + encode(vhost) + "/e/" + encode(exchange) + "/q/" + encode(queue), body);
    }

    /** Takes all write permission from an identity, so its publications are refused. */
    public void revokeWrite(String identity) {
        JsonNode production = identity(identity);
        ObjectNode permissions = JSON.createObjectNode();
        permissions.put("configure", production.get("configure").asString());
        permissions.put("write", "^$");
        permissions.put("read", production.get("read").asString());
        request("PUT", "/api/permissions/" + encode(vhost) + "/" + encode(user(identity)), permissions);
    }

    /** Restores the production permissions of an identity. */
    public void restorePermissions(String identity) {
        JsonNode production = identity(identity);
        ObjectNode permissions = JSON.createObjectNode();
        permissions.put("configure", production.get("configure").asString());
        permissions.put("write", production.get("write").asString());
        permissions.put("read", production.get("read").asString());
        request("PUT", "/api/permissions/" + encode(vhost) + "/" + encode(user(identity)), permissions);
    }

    /**
     * A classic queue that refuses every message, so publications routed to it are confirmed
     * negatively (a quorum queue would still accept the first message over its length limit).
     */
    public void addRejectingQueue(String queue, String exchange, String routingKey) {
        ObjectNode arguments = JSON.createObjectNode();
        arguments.put("x-queue-type", "classic");
        arguments.put("x-max-length", 0);
        arguments.put("x-overflow", "reject-publish");
        ObjectNode body = JSON.createObjectNode();
        body.put("durable", true);
        body.put("auto_delete", false);
        body.set("arguments", arguments);
        request("PUT", "/api/queues/" + encode(vhost) + "/" + encode(queue), body);
        bind(exchange, queue, routingKey);
    }

    public void deleteQueue(String queue) {
        request("DELETE", "/api/queues/" + encode(vhost) + "/" + encode(queue), null);
    }

    /** Declares a deleted queue of the production topology again, with its bindings. */
    public void restoreQueue(String queue) {
        for (JsonNode declared : topology.get("queues")) {
            if (declared.get("name").asString().equals(queue)) {
                declareQueue(declared);
            }
        }
        for (JsonNode binding : topology.get("bindings")) {
            if (binding.get("destination").asString().equals(queue)) {
                bind(binding);
            }
        }
    }

    private void declareQueue(JsonNode queue) {
        ObjectNode arguments = ((ObjectNode) queue.get("arguments")).deepCopy();
        if (retryDelay != null && arguments.has("x-message-ttl")) {
            arguments.put("x-message-ttl", retryDelay.toMillis());
        }
        ObjectNode body = JSON.createObjectNode();
        body.put("durable", true);
        body.put("auto_delete", false);
        body.set("arguments", arguments);
        request("PUT", "/api/queues/" + encode(vhost) + "/" + encode(queue.get("name").asString()), body);
    }

    private void bind(JsonNode binding) {
        bind(binding.get("source").asString(), binding.get("destination").asString(),
            binding.get("routing_key").asString());
    }

    /** Changes the broker's password of an identity, so its known password is refused. */
    public void refuseLogin(String identity) {
        putUser(identity(identity), UUID.randomUUID().toString());
    }

    /** Accepts the known password of an identity again. */
    public void acceptLogin(String identity) {
        putUser(identity(identity), password(identity));
    }

    private void putUser(JsonNode identity, String password) {
        List<String> tags = new ArrayList<>();
        for (JsonNode tag : identity.get("tags")) {
            tags.add(tag.asString());
        }
        ObjectNode user = JSON.createObjectNode();
        user.put("password", password);
        user.put("tags", String.join(",", tags));
        request("PUT", "/api/users/" + encode(user(identity.get("name").asString())), user);
    }

    private JsonNode identity(String name) {
        for (JsonNode identity : topology.get("identities")) {
            if (identity.get("name").asString().equals(name)) {
                return identity;
            }
        }
        throw new IllegalArgumentException("unknown identity " + name);
    }

    /**
     * Exact number of ready messages, from a passive declaration as the administrator (who owns
     * full permissions on the vhost). Unacknowledged messages count once their consumer is gone.
     */
    public long depth(String queue) {
        ConnectionFactory factory = new ConnectionFactory();
        factory.setHost(settings.host());
        factory.setPort(settings.amqpPort());
        factory.setVirtualHost(vhost);
        factory.setUsername(settings.adminUser());
        factory.setPassword(settings.adminPassword());
        factory.setAutomaticRecoveryEnabled(false);
        try (com.rabbitmq.client.Connection connection = factory.newConnection();
             com.rabbitmq.client.Channel channel = connection.createChannel()) {
            return channel.queueDeclarePassive(queue).getMessageCount();
        } catch (IOException | java.util.concurrent.TimeoutException e) {
            throw new IllegalStateException("cannot inspect queue " + queue, e);
        }
    }

    /** Ready messages in a queue as reported by the management API (eventually consistent). */
    public long messages(String queue) {
        JsonNode node = request("GET", "/api/queues/" + encode(vhost) + "/" + encode(queue), null);
        JsonNode ready = node.get("messages_ready");
        return ready == null || ready.isNull() ? 0 : ready.longValue();
    }

    /** Starts the operator replay shovel exactly as {@code broker.py replay} does. */
    public void replay(String queue) {
        String uri = "amqp://" + encode(user("sharewise-operator")) + ":"
            + encode(passwords.get("sharewise-operator")) + "@localhost:5672/" + encode(vhost);
        ObjectNode value = JSON.createObjectNode();
        value.put("src-protocol", "amqp091");
        value.put("src-uri", uri);
        value.put("src-queue", queue + ".dead-letter");
        value.put("src-predeclared", true);
        value.put("src-delete-after", "queue-length");
        value.put("dest-protocol", "amqp091");
        value.put("dest-uri", uri);
        value.put("dest-exchange", "sharewise.redeliver");
        value.put("dest-exchange-key", queue);
        value.put("dest-add-forward-headers", false);
        value.put("ack-mode", "on-confirm");
        ObjectNode body = JSON.createObjectNode();
        body.set("value", value);
        request("PUT", "/api/parameters/shovel/" + encode(vhost) + "/replay-" + encode(queue), body);
    }

    @Override
    public void close() {
        RuntimeException failure = null;
        for (String user : users) {
            try {
                request("DELETE", "/api/users/" + encode(user), null);
            } catch (RuntimeException e) {
                failure = failure == null ? e : failure;
            }
        }
        try {
            request("DELETE", "/api/vhosts/" + encode(vhost), null);
        } catch (RuntimeException e) {
            failure = failure == null ? e : failure;
        }
        if (failure != null) {
            throw failure;
        }
    }

    private void awaitReady() {
        Instant deadline = Instant.now().plus(READY_TIMEOUT);
        while (true) {
            try {
                request("GET", "/api/overview", null);
                return;
            } catch (BrokerUnavailableException e) {
                if (Instant.now().isAfter(deadline)) {
                    throw new IllegalStateException("RabbitMQ management API at " + settings.host() + ":"
                        + settings.managementPort() + " unavailable; start the dev-container rabbitmq service", e);
                }
                sleep(Duration.ofSeconds(1));
            }
        }
    }

    private void provision(JsonNode topology) {
        String v = encode(vhost);
        request("PUT", "/api/vhosts/" + v, JSON.createObjectNode());
        for (JsonNode exchange : topology.get("exchanges")) {
            ObjectNode body = JSON.createObjectNode();
            body.put("type", exchange.get("type").asString());
            body.put("durable", true);
            body.put("auto_delete", false);
            body.put("internal", false);
            request("PUT", "/api/exchanges/" + v + "/" + encode(exchange.get("name").asString()), body);
        }
        for (JsonNode queue : topology.get("queues")) {
            declareQueue(queue);
        }
        for (JsonNode binding : topology.get("bindings")) {
            bind(binding);
        }
        for (JsonNode identity : topology.get("identities")) {
            String name = identity.get("name").asString();
            String password = UUID.randomUUID().toString();
            putUser(identity, password);
            users.add(user(name));
            passwords.put(name, password);
            ObjectNode permissions = JSON.createObjectNode();
            permissions.put("configure", identity.get("configure").asString());
            permissions.put("write", identity.get("write").asString());
            permissions.put("read", identity.get("read").asString());
            request("PUT", "/api/permissions/" + v + "/" + encode(user(name)), permissions);
            for (JsonNode topic : identity.get("topic")) {
                request("PUT", "/api/topic-permissions/" + v + "/" + encode(user(name)), topic);
            }
        }
    }

    private JsonNode request(String method, String path, JsonNode body) {
        String credentials = settings.adminUser() + ":" + settings.adminPassword();
        HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create(
                "http://" + settings.host() + ":" + settings.managementPort() + path))
            .timeout(Duration.ofSeconds(30))
            .header("Authorization", "Basic " + Base64.getEncoder()
                .encodeToString(credentials.getBytes(StandardCharsets.UTF_8)));
        if (body == null) {
            builder.method(method, HttpRequest.BodyPublishers.noBody());
        } else {
            builder.header("Content-Type", "application/json")
                .method(method, HttpRequest.BodyPublishers.ofString(JSON.writeValueAsString(body)));
        }
        // A pooled connection may already be closed by the server; the JDK retries only GET and
        // HEAD then. All management calls used here are idempotent, so retry transport failures.
        HttpRequest httpRequest = builder.build();
        HttpResponse<String> response = null;
        IOException transport = null;
        for (int attempt = 0; attempt < 3 && response == null; attempt++) {
            try {
                response = HTTP.send(httpRequest, HttpResponse.BodyHandlers.ofString());
            } catch (IOException e) {
                transport = e;
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException(method + " " + path + " interrupted", e);
            }
        }
        if (response == null) {
            throw new BrokerUnavailableException(method + " " + path + " failed: " + transport, transport);
        }
        if (response.statusCode() == 503) {
            throw new BrokerUnavailableException(method + " " + path + " returned HTTP 503", null);
        }
        if (response.statusCode() >= 300) {
            throw new IllegalStateException(method + " " + path + " failed with HTTP " + response.statusCode()
                + ": " + response.body());
        }
        return response.body().isBlank() ? JSON.createObjectNode() : JSON.readTree(response.body());
    }

    private static String encode(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8).replace("+", "%20");
    }

    private static void sleep(Duration duration) {
        try {
            Thread.sleep(duration);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("interrupted", e);
        }
    }

    /** The management API cannot be reached yet; retried while waiting for the broker. */
    private static final class BrokerUnavailableException extends IllegalStateException {

        private static final long serialVersionUID = 1L;

        BrokerUnavailableException(String message, Throwable cause) {
            super(message, cause);
        }
    }
}

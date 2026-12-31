package de.hsh.favs.sharewise.messaging;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpHandler;
import com.sun.net.httpserver.HttpsConfigurator;
import com.sun.net.httpserver.HttpsServer;
import de.hsh.favs.sharewise.testsupport.security.HttpsTestMaterial;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.security.KeyStore;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** An HTTPS server in place of the Finance projection target. */
public final class MockFinance implements AutoCloseable {

    private static final JsonMapper JSON = JsonMapper.builder().build();

    private final HttpsServer server;
    private final ExecutorService executor;

    private MockFinance(HttpsServer server, ExecutorService executor) {
        this.server = server;
        this.executor = executor;
    }

    public static MockFinance start(HttpsTestMaterial material, HttpHandler handler) throws Exception {
        HttpsServer server = HttpsServer.create(new InetSocketAddress(InetAddress.getByName("localhost"), 0), 0);
        server.setHttpsConfigurator(new HttpsConfigurator(serverContext(material)));
        ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor();
        server.setExecutor(executor);
        server.createContext("/", handler);
        server.start();
        return new MockFinance(server, executor);
    }

    static SSLContext serverContext(HttpsTestMaterial material) throws Exception {
        char[] password = HttpsTestMaterial.KEYSTORE_PASSWORD.toCharArray();
        KeyStore keys = KeyStore.getInstance("PKCS12");
        try (InputStream input = Files.newInputStream(material.keystore())) {
            keys.load(input, password);
        }
        KeyManagerFactory managers = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
        managers.init(keys, password);
        SSLContext context = SSLContext.getInstance("TLS");
        context.init(managers.getKeyManagers(), null, null);
        return context;
    }

    public URI baseUrl() {
        return URI.create("https://localhost:" + server.getAddress().getPort());
    }

    /** Answers like Finance after committing the submitted fact. */
    public static void commit(HttpExchange exchange) throws IOException {
        JsonNode fact = JSON.readTree(exchange.getRequestBody().readAllBytes());
        respond(exchange, 200, "application/json", "{\"eventId\":\"" + fact.get("eventId").asString()
                + "\",\"groupId\":\"" + fact.get("groupId").asString() + "\",\"outcome\":\"COMMITTED\"}");
    }

    public static void problem(HttpExchange exchange, int status, String code) throws IOException {
        respond(exchange, status, "application/problem+json",
                "{\"status\":" + status + ",\"code\":\"" + code + "\"}");
    }

    static void respond(HttpExchange exchange, int status, String contentType, String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", contentType);
        exchange.getResponseHeaders().set("Cache-Control", "no-store");
        exchange.sendResponseHeaders(status, bytes.length == 0 ? -1 : bytes.length);
        try (OutputStream output = exchange.getResponseBody()) {
            output.write(bytes);
        }
    }

    @Override
    public void close() {
        server.stop(0);
        executor.shutdownNow();
    }
}

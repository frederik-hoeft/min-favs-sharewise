package de.hsh.favs.sharewise.groups.internal.persistence;

import static org.junit.jupiter.api.Assertions.assertTrue;

import com.jayway.jsonpath.JsonPath;
import de.hsh.favs.sharewise.shared.infra.security.JwtSignerName;
import de.hsh.favs.sharewise.testsupport.execution.Eventually;
import de.hsh.favs.sharewise.testsupport.messaging.RabbitTestBroker;
import de.hsh.favs.sharewise.testsupport.security.CredentialCertificates;
import de.hsh.favs.sharewise.testsupport.security.HttpsTestMaterial;
import java.io.IOException;
import java.net.ServerSocket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.TimeUnit;

/** The packaged Finance Messaging Gateway as its own JVM process, configured as in a deployment. */
final class MessagingGatewayProcess implements AutoCloseable {

    /** Limit of one Finance attempt; tests delay a response beyond it to lose the response. */
    static final Duration REQUEST_TIMEOUT = Duration.ofSeconds(2);

    private static final String BROKER_IDENTITY = "finance-messaging-gateway";
    private static final Duration START_TIMEOUT = Duration.ofSeconds(60);

    private final ProcessBuilder command;
    private final Process process;
    private final Path log;
    private final int managementPort;
    private final HttpClient http = HttpClient.newHttpClient();

    private MessagingGatewayProcess(ProcessBuilder command, Path log, int managementPort) throws IOException {
        this.command = command;
        this.process = command.start();
        this.log = log;
        this.managementPort = managementPort;
    }

    static Path jar() {
        Path jar = Path.of(System.getProperty("sharewise.reactor.root"), "hosts/finance-messaging-gateway/target",
            "sharewise-finance-messaging-gateway-0.0.1-SNAPSHOT.jar");
        assertTrue(Files.isRegularFile(jar), () -> "the reactor must package the gateway first: " + jar);
        return jar;
    }

    /** Starts the gateway and waits until it consumes from the broker. */
    static MessagingGatewayProcess start(Path directory, RabbitTestBroker broker, URI finance,
            HttpsTestMaterial https, CredentialCertificates.Authority credentialCa) throws Exception {
        Path jar = jar();
        CredentialCertificates.Issued signer = CredentialCertificates.issue(credentialCa, JwtSignerName.service(
            "finance-messaging-gateway", "finance-messaging-gateway-main"), https.notBefore(), https.notAfter());
        int managementPort = freePort();
        String prefix = "sharewise.messaging-gateway.";
        Path configuration = directory.resolve("gateway.properties");
        Files.write(configuration, List.of(
            prefix + "management-port=" + managementPort,
            prefix + "finance-base-url=" + finance,
            prefix + "transport-trust-anchor-file=" + https.transportAnchor(),
            prefix + "request-timeout=" + REQUEST_TIMEOUT,
            prefix + "credential.trust-anchor-file="
                + CredentialCertificates.writePem(directory, "gateway-ca.pem", credentialCa.pem()),
            prefix + "credential.signing-certificate-file="
                + CredentialCertificates.writePem(directory, "gateway-signer.pem", signer.certificatePem()),
            prefix + "credential.signing-key-file="
                + CredentialCertificates.writePem(directory, "gateway-key.pem", signer.privateKeyPem()),
            prefix + "broker.host=" + broker.host(),
            prefix + "broker.port=" + broker.amqpPort(),
            prefix + "broker.virtual-host=" + broker.vhost(),
            prefix + "broker.username=" + broker.user(BROKER_IDENTITY),
            prefix + "broker.password=" + broker.password(BROKER_IDENTITY),
            prefix + "broker.allow-plaintext=true"));
        Path log = directory.resolve("gateway.log");
        MessagingGatewayProcess gateway = new MessagingGatewayProcess(new ProcessBuilder(
            Path.of(System.getProperty("java.home"), "bin", "java").toString(), "-Xmx256m",
            "-Djdk.httpclient.disableRetryConnect=true", "-Djdk.httpclient.enableAllMethodRetry=false",
            "-jar", jar.toString(), "--spring.config.additional-location=" + configuration.toUri())
            .redirectErrorStream(true).redirectOutput(ProcessBuilder.Redirect.appendTo(log.toFile())), log, managementPort);
        try {
            Eventually.await("gateway readiness", START_TIMEOUT, gateway::ready);
            return gateway;
        } catch (AssertionError failure) {
            gateway.process.destroyForcibly();
            throw new AssertionError(failure.getMessage() + "\n" + gateway.log(), failure);
        }
    }

    /** Starts the closed gateway again with the same settings, without waiting until it consumes. */
    MessagingGatewayProcess restart() throws IOException {
        return new MessagingGatewayProcess(command, log, managementPort);
    }

    boolean ready() throws Exception {
        return healthy("readiness");
    }

    boolean live() throws Exception {
        return healthy("liveness");
    }

    private boolean healthy(String probe) throws Exception {
        if (!process.isAlive()) {
            throw new AssertionError("gateway exited with " + process.exitValue());
        }
        try {
            return get("/actuator/health/" + probe).statusCode() == 200;
        } catch (IOException notListening) {
            return false;
        }
    }

    /** Deliveries that ended with this decision: {@code acknowledge}, {@code retry_transient} or {@code dead_letter}. */
    int deliveries(String decision) throws Exception {
        HttpResponse<String> response =
            get("/actuator/metrics/sharewise.messaging.deliveries?tag=decision:" + decision);
        if (response.statusCode() == 404) {
            return 0;
        }
        Number count = JsonPath.read(response.body(), "$.measurements[0].value");
        return count.intValue();
    }

    String log() throws IOException {
        return Files.readString(log);
    }

    /** Ends the process like Kubernetes does; it must stop on its own within the grace period. */
    @Override
    public void close() throws Exception {
        http.close();
        process.destroy();
        if (!process.waitFor(30, TimeUnit.SECONDS)) {
            process.destroyForcibly();
            throw new AssertionError("gateway ignored its termination signal:\n" + log());
        }
    }

    private HttpResponse<String> get(String path) throws Exception {
        return http.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + managementPort + path))
            .timeout(Duration.ofSeconds(5)).build(), HttpResponse.BodyHandlers.ofString());
    }

    private static int freePort() throws IOException {
        try (ServerSocket socket = new ServerSocket(0)) {
            return socket.getLocalPort();
        }
    }
}

package de.hsh.favs.sharewise.shared.infra.http.internal;

import de.hsh.favs.sharewise.shared.infra.http.DestinationCall;
import de.hsh.favs.sharewise.shared.infra.http.DestinationCallAuth;
import de.hsh.favs.sharewise.shared.infra.http.DestinationCallSafety;
import de.hsh.favs.sharewise.shared.infra.http.DestinationEndpoint;
import de.hsh.favs.sharewise.shared.infra.http.DestinationHttpClient;
import de.hsh.favs.sharewise.shared.infra.http.DestinationHttpFailure;
import de.hsh.favs.sharewise.shared.infra.http.DestinationId;
import de.hsh.favs.sharewise.shared.infra.http.DirectUserCredentialSource;
import de.hsh.favs.sharewise.shared.infra.security.OpaqueCredential;
import de.hsh.favs.sharewise.shared.infra.web.ApiProblems;
import de.hsh.favs.sharewise.shared.infra.web.DelegatedAuthorizationTransport;
import de.hsh.favs.sharewise.shared.infra.web.internal.StrictJson;
import de.hsh.favs.sharewise.shared.result.Result;
import io.github.resilience4j.circuitbreaker.CallNotPermittedException;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerConfig;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import javax.net.ssl.SSLContext;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.client.ClientHttpResponse;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Destination-scoped RestClient calls with Service JWT, optional direct IAM, and a circuit breaker.
 *
 * <p>Response bodies are capped at 8 KiB so Jackson never materializes an unbounded stream.
 * That is large enough for a problem document with a {@code code} or a small success DTO, and
 * is independent of inbound JWT character budgets. It is not a monotonic full-call budget
 * (P9.2b2/b3). Success DTOs and problem documents use {@link StrictJson} so outbound parsing
 * matches REST ingress: unknown properties, duplicates, null primitives, numeric enum
 * ordinals and scalar coercions are unavailability, and the wire status is preserved.
 */
public final class DefaultDestinationHttpClient implements DestinationHttpClient {
    static final int MAX_PROBLEM_BODY_BYTES = 8_192;
    static final int MAX_SUCCESS_BODY_BYTES = 8_192;
    private static final JsonMapper JSON = StrictJson.mapper();

    private final Map<DestinationId, BoundDestination> destinations;
    private final ServiceAudienceSigner signer;
    private final ObjectProvider<DirectUserCredentialSource> userCredentials;
    private final Clock clock;

    public DefaultDestinationHttpClient(List<DestinationEndpoint> endpoints, ServiceAudienceSigner signer,
            SSLContext trust, ObjectProvider<DirectUserCredentialSource> userCredentials, Clock clock) {
        Objects.requireNonNull(endpoints, "endpoints");
        this.signer = Objects.requireNonNull(signer, "signer");
        this.userCredentials = Objects.requireNonNull(userCredentials, "userCredentials");
        this.clock = Objects.requireNonNull(clock, "clock");
        Map<DestinationId, BoundDestination> bound = new LinkedHashMap<>();
        for (DestinationEndpoint endpoint : endpoints) {
            if (bound.putIfAbsent(endpoint.id(), bind(endpoint, trust)) != null) {
                throw new IllegalStateException("Duplicate HTTP destination: " + endpoint.id().name());
            }
        }
        if (bound.isEmpty()) {
            throw new IllegalStateException("At least one HTTP destination is required");
        }
        this.destinations = Map.copyOf(bound);
    }

    @Override
    public <T> Result<T, DestinationHttpFailure> execute(DestinationId destination, DestinationCall call, Class<T> type) {
        Objects.requireNonNull(destination, "destination");
        Objects.requireNonNull(call, "call");
        Objects.requireNonNull(type, "type");
        BoundDestination bound = destinations.get(destination);
        if (bound == null) {
            throw new IllegalArgumentException("Unknown HTTP destination: " + destination.name());
        }
        if (TransactionSynchronizationManager.isActualTransactionActive()) {
            return Result.err(DestinationHttpFailure.unavailable(destination, "transaction_active"));
        }
        Instant deadline = clock.instant().plus(bound.endpoint.callTimeout());
        Result<T, DestinationHttpFailure> first = attempt(bound, call, type, deadline);
        // Replay-safe GET may retry once. An open breaker is not retried: Resilience4j already
        // shed the call locally, so a second attempt cannot succeed until waitDuration elapses.
        // Uncertain writes never replay.
        if (call.safety() == DestinationCallSafety.REPLAY_SAFE
                && first instanceof Result.Err<T, DestinationHttpFailure> err
                && err.error() instanceof DestinationHttpFailure.Unavailable unavailable
                && !"circuit_open".equals(unavailable.reason())
                && remainingCoversAttempt(bound.endpoint, deadline)) {
            return attempt(bound, call, type, deadline);
        }
        return first;
    }

    private <T> Result<T, DestinationHttpFailure> attempt(BoundDestination bound, DestinationCall call,
            Class<T> type, Instant deadline) {
        if (!clock.instant().isBefore(deadline)) {
            return Result.err(DestinationHttpFailure.unavailable(bound.endpoint.id(), "deadline"));
        }
        try {
            T body = bound.breaker.executeSupplier(() -> exchange(bound, call, type));
            return Result.ok(body);
        } catch (CallNotPermittedException open) {
            return Result.err(DestinationHttpFailure.unavailable(bound.endpoint.id(), "circuit_open"));
        } catch (UnavailableException unavailable) {
            return Result.err(unavailable.failure);
        } catch (RuntimeException failure) {
            return Result.err(DestinationHttpFailure.unavailable(bound.endpoint.id(), "transport"));
        }
    }

    private boolean remainingCoversAttempt(DestinationEndpoint endpoint, Instant deadline) {
        Duration remaining = Duration.between(clock.instant(), deadline);
        Duration attempt = endpoint.connectTimeout().plus(endpoint.responseTimeout());
        return remaining.compareTo(attempt) >= 0;
    }

    private <T> T exchange(BoundDestination bound, DestinationCall call, Class<T> type) {
        URI target = bound.endpoint.baseUri().resolve(call.path());
        if (!sameOrigin(bound.endpoint.baseUri(), target)) {
            throw new UnavailableException(DestinationHttpFailure.unavailable(bound.endpoint.id(), "retarget"));
        }
        // Audience-bound Service JWT authenticates this deployment. Direct IAM is attached only
        // when the call asked for delegation; SERVICE_ONLY never forwards a user token.
        String serviceToken = signer.sign(bound.endpoint.audience());
        RestClient.RequestBodySpec request = bound.client.method(call.method()).uri(target)
            .header(HttpHeaders.AUTHORIZATION, "Bearer " + serviceToken);
        if (call.body().isPresent()) {
            request = request.contentType(MediaType.APPLICATION_JSON).body(call.body().get());
        }
        if (call.auth() == DestinationCallAuth.DELEGATED) {
            if (!bound.endpoint.allowDirectUserDelegation()) {
                throw new UnavailableException(
                    DestinationHttpFailure.unavailable(bound.endpoint.id(), "delegation_forbidden"));
            }
            DirectUserCredentialSource source = userCredentials.getIfAvailable();
            Optional<OpaqueCredential> user =
                source == null ? Optional.empty() : source.directIamCredential();
            if (user.isEmpty()) {
                throw new UnavailableException(
                    DestinationHttpFailure.unavailable(bound.endpoint.id(), "delegation_missing"));
            }
            request = request.header(DelegatedAuthorizationTransport.HEADER, "Bearer " + user.get().compact());
        }
        try {
            T body = request.exchange((req, response) -> readResponse(bound.endpoint.id(), response, type));
            if (body == null) {
                throw new UnavailableException(
                    DestinationHttpFailure.unavailable(bound.endpoint.id(), "http_error"));
            }
            return body;
        } catch (UnavailableException unavailable) {
            throw unavailable;
        } catch (RuntimeException failure) {
            Throwable cause = failure;
            while (cause.getCause() != null && cause.getCause() != cause) {
                cause = cause.getCause();
            }
            String kind = cause.getClass().getSimpleName().contains("Cert")
                || cause.getClass().getSimpleName().contains("SSL") ? "tls" : "transport";
            throw new UnavailableException(DestinationHttpFailure.unavailable(bound.endpoint.id(), kind));
        }
    }

    private static BoundDestination bind(DestinationEndpoint endpoint, SSLContext trust) {
        HttpClient jdk = HttpClient.newBuilder()
            .connectTimeout(endpoint.connectTimeout())
            .followRedirects(HttpClient.Redirect.NEVER)
            .sslContext(trust)
            .build();
        JdkClientHttpRequestFactory factory = new JdkClientHttpRequestFactory(jdk);
        factory.setReadTimeout(endpoint.responseTimeout());
        RestClient client = RestClient.builder()
            .requestFactory(factory)
            .baseUrl(endpoint.baseUri())
            .build();
        CircuitBreakerConfig breakerConfig = CircuitBreakerConfig.custom()
            .failureRateThreshold(50)
            .slidingWindowSize(8)
            .minimumNumberOfCalls(4)
            .waitDurationInOpenState(endpoint.breakerWait())
            .build();
        return new BoundDestination(endpoint, client, CircuitBreaker.of(endpoint.id().name(), breakerConfig));
    }

    private <T> T readResponse(DestinationId destination, ClientHttpResponse response, Class<T> type)
            throws IOException {
        boolean success = response.getStatusCode().is2xxSuccessful();
        int limit = success ? MAX_SUCCESS_BODY_BYTES : MAX_PROBLEM_BODY_BYTES;
        byte[] bytes = readBounded(response.getBody(), limit);
        if (!success) {
            throw statusFailure(destination, response.getStatusCode().value(),
                bytes == null ? Optional.empty() : problemCode(bytes));
        }
        int status = response.getStatusCode().value();
        if (bytes == null) {
            throw new UnavailableException(DestinationHttpFailure.unavailable(destination, "http_error", status));
        }
        try {
            T parsed = JSON.readValue(bytes, type);
            if (parsed == null) {
                throw new UnavailableException(DestinationHttpFailure.unavailable(destination, "http_error", status));
            }
            return parsed;
        } catch (RuntimeException invalid) {
            throw new UnavailableException(DestinationHttpFailure.unavailable(destination, "http_error", status));
        }
    }

    private static byte[] readBounded(InputStream body, int max) throws IOException {
        // One extra byte distinguishes "exactly max" from overflow without a Content-Length.
        byte[] data = body.readNBytes(max + 1);
        if (data.length > max) {
            try {
                body.close();
            } catch (IOException ignored) {
                // Abort remaining chunks instead of draining them on ClientHttpResponse.close().
            }
            return null;
        }
        return data;
    }

    private static UnavailableException statusFailure(DestinationId destination, int status,
            Optional<String> problemCode) {
        String reason;
        // Capability/ingress 403 is unavailability. Only typed adapters construct Denied.
        if (status >= 300 && status < 400) {
            reason = "redirect";
        } else if (status == 401 || problemCode.filter("invalid_credential"::equals).isPresent()) {
            reason = "unauthorized";
        } else {
            reason = "http_error";
        }
        if (problemCode.isPresent()) {
            return new UnavailableException(
                DestinationHttpFailure.unavailable(destination, reason, status, problemCode.get()));
        }
        if (status > 0) {
            return new UnavailableException(DestinationHttpFailure.unavailable(destination, reason, status));
        }
        return new UnavailableException(DestinationHttpFailure.unavailable(destination, reason));
    }

    private static Optional<String> problemCode(byte[] body) {
        if (body.length == 0) {
            return Optional.empty();
        }
        try {
            JsonNode root = JSON.readTree(body);
            if (root == null || !root.isObject()) {
                return Optional.empty();
            }
            JsonNode code = root.get(ApiProblems.CODE_PROPERTY);
            if (code == null || !code.isString()) {
                return Optional.empty();
            }
            String value = code.asString();
            if (value == null || value.isBlank()) {
                return Optional.empty();
            }
            return Optional.of(value);
        } catch (RuntimeException invalid) {
            return Optional.empty();
        }
    }

    private static boolean sameOrigin(URI base, URI target) {
        return Objects.equals(base.getScheme(), target.getScheme())
            && Objects.equals(base.getHost(), target.getHost())
            && effectivePort(base) == effectivePort(target);
    }

    private static int effectivePort(URI uri) {
        if (uri.getPort() >= 0) {
            return uri.getPort();
        }
        return "https".equalsIgnoreCase(uri.getScheme()) ? 443 : -1;
    }

    private record BoundDestination(DestinationEndpoint endpoint, RestClient client, CircuitBreaker breaker) { }

    static final class UnavailableException extends RuntimeException {
        private final DestinationHttpFailure.Unavailable failure;

        UnavailableException(DestinationHttpFailure.Unavailable failure) {
            this.failure = failure;
        }
    }
}

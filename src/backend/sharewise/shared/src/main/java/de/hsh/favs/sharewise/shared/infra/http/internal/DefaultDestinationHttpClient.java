package de.hsh.favs.sharewise.shared.infra.http.internal;

import de.hsh.favs.sharewise.shared.infra.http.DestinationCall;
import de.hsh.favs.sharewise.shared.infra.http.DestinationCallAuth;
import de.hsh.favs.sharewise.shared.infra.http.DestinationCallSafety;
import de.hsh.favs.sharewise.shared.infra.http.DestinationEndpoint;
import de.hsh.favs.sharewise.shared.infra.http.DestinationHttpClient;
import de.hsh.favs.sharewise.shared.infra.http.DestinationHttpFailure;
import de.hsh.favs.sharewise.shared.infra.http.DestinationId;
import de.hsh.favs.sharewise.shared.infra.http.DirectUserCredentialSource;
import de.hsh.favs.sharewise.shared.infra.web.DelegatedAuthorizationTransport;
import de.hsh.favs.sharewise.shared.result.Result;
import io.github.resilience4j.circuitbreaker.CallNotPermittedException;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerConfig;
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
import org.springframework.web.client.RestClientResponseException;

/** Destination-scoped RestClient calls with Service JWT, optional direct IAM, and a circuit breaker. */
public final class DefaultDestinationHttpClient implements DestinationHttpClient {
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
        } catch (DeniedException denied) {
            return Result.err(denied.failure);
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
            Optional<de.hsh.favs.sharewise.shared.infra.security.OpaqueCredential> user =
                source == null ? Optional.empty() : source.directIamCredential();
            if (user.isEmpty()) {
                throw new UnavailableException(
                    DestinationHttpFailure.unavailable(bound.endpoint.id(), "delegation_missing"));
            }
            request = request.header(DelegatedAuthorizationTransport.HEADER, "Bearer " + user.get().compact());
        }
        try {
            T body = request.retrieve()
                .onStatus(status -> !status.is2xxSuccessful(), (req, response) -> {
                    throw statusFailure(bound.endpoint.id(), response);
                })
                .body(type);
            if (body == null) {
                throw new UnavailableException(
                    DestinationHttpFailure.unavailable(bound.endpoint.id(), "http_error"));
            }
            return body;
        } catch (DeniedException denied) {
            throw denied;
        } catch (UnavailableException unavailable) {
            throw unavailable;
        } catch (RestClientResponseException response) {
            throw statusFailure(bound.endpoint.id(), response.getStatusCode().value(), problemCode(response.getResponseBodyAsString()));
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
            .ignoreException(DeniedException.class::isInstance)
            .build();
        return new BoundDestination(endpoint, client, CircuitBreaker.of(endpoint.id().name(), breakerConfig));
    }

    private static RuntimeException statusFailure(DestinationId destination, ClientHttpResponse response)
            throws java.io.IOException {
        String code = problemCode(new String(response.getBody().readAllBytes(), java.nio.charset.StandardCharsets.UTF_8));
        return statusFailure(destination, response.getStatusCode().value(), code);
    }

    private static RuntimeException statusFailure(DestinationId destination, int status, String problemCode) {
        if (status == 401 || "invalid_credential".equals(problemCode)) {
            if (problemCode == null || problemCode.isBlank()) {
                return new UnavailableException(DestinationHttpFailure.unavailable(destination, "unauthorized"));
            }
            return new UnavailableException(
                DestinationHttpFailure.unavailable(destination, "unauthorized", status, problemCode));
        }
        if (status == 403) {
            if (problemCode == null || problemCode.isBlank()) {
                return new DeniedException(DestinationHttpFailure.denied(destination, status));
            }
            return new DeniedException(DestinationHttpFailure.denied(destination, status, problemCode));
        }
        if (status >= 300 && status < 400) {
            return new UnavailableException(DestinationHttpFailure.unavailable(destination, "redirect"));
        }
        return new UnavailableException(DestinationHttpFailure.unavailable(destination, "http_error"));
    }

    private static String problemCode(String body) {
        if (body == null || body.isBlank()) {
            return "";
        }
        int key = body.indexOf("\"code\"");
        if (key < 0) {
            return "";
        }
        int colon = body.indexOf(':', key);
        int firstQuote = body.indexOf('"', colon + 1);
        int secondQuote = firstQuote < 0 ? -1 : body.indexOf('"', firstQuote + 1);
        if (firstQuote < 0 || secondQuote < 0) {
            return "";
        }
        return body.substring(firstQuote + 1, secondQuote);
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

    static final class DeniedException extends RuntimeException {
        private final DestinationHttpFailure.Denied failure;

        DeniedException(DestinationHttpFailure.Denied failure) {
            this.failure = failure;
        }
    }

    static final class UnavailableException extends RuntimeException {
        private final DestinationHttpFailure.Unavailable failure;

        UnavailableException(DestinationHttpFailure.Unavailable failure) {
            this.failure = failure;
        }
    }
}

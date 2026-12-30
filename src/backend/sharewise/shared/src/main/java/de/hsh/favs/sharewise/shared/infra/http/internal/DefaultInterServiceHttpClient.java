package de.hsh.favs.sharewise.shared.infra.http.internal;

import de.hsh.favs.sharewise.shared.infra.http.GuardRejection;
import de.hsh.favs.sharewise.shared.infra.http.InterServiceCall;
import de.hsh.favs.sharewise.shared.infra.http.InterServiceCallAuth;
import de.hsh.favs.sharewise.shared.infra.http.HttpDestination;
import de.hsh.favs.sharewise.shared.infra.http.InterServiceHttpFailure;
import de.hsh.favs.sharewise.shared.infra.http.DestinationId;
import de.hsh.favs.sharewise.shared.infra.http.DirectUserCredentialSource;
import de.hsh.favs.sharewise.shared.infra.http.InterServiceHttpClient;
import de.hsh.favs.sharewise.shared.infra.http.InterServicePipeline;
import de.hsh.favs.sharewise.shared.infra.http.JdkHttpClientProcessPolicy;
import de.hsh.favs.sharewise.shared.infra.http.JsonResponseContract;
import de.hsh.favs.sharewise.shared.infra.http.PreExecutionGuard;
import de.hsh.favs.sharewise.shared.infra.http.ResponseContract;
import de.hsh.favs.sharewise.shared.infra.security.OpaqueCredential;
import de.hsh.favs.sharewise.shared.infra.web.internal.StrictJson;
import de.hsh.favs.sharewise.shared.result.Result;
import java.net.URI;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import javax.net.ssl.SSLContext;
import org.springframework.beans.factory.ObjectProvider;
import tools.jackson.databind.json.JsonMapper;

/**
 * Destination-scoped JDK HTTPS with Service JWT, optional captured IAM proof
 * and a published {@link de.hsh.favs.sharewise.shared.infra.http.InterServicePipeline}
 * factory set.
 */
public final class DefaultInterServiceHttpClient implements InterServiceHttpClient {
    private static final JsonMapper JSON = StrictJson.mapper();

    private final Map<DestinationId, DestinationRuntime> destinations;
    private final ObjectProvider<DirectUserCredentialSource> userCredentials;
    private final List<PreExecutionGuard> guards;

    public DefaultInterServiceHttpClient(
            List<HttpDestination> destinations,
            ServiceAudienceSigner signer,
            SSLContext trust,
            ObjectProvider<DirectUserCredentialSource> userCredentials,
            List<PreExecutionGuard> guards) {
        this(destinations, signer, trust, userCredentials, guards, InterServicePipeline.AUTHORITY);
    }

    public DefaultInterServiceHttpClient(
            List<HttpDestination> destinations,
            ServiceAudienceSigner signer,
            SSLContext trust,
            ObjectProvider<DirectUserCredentialSource> userCredentials,
            List<PreExecutionGuard> guards,
            InterServicePipeline pipeline) {
        List<PreExecutionGuard> boundGuards = List.copyOf(Objects.requireNonNull(guards, "guards"));
        this(destinations, signer, trust, userCredentials, boundGuards,
            destination -> new DestinationRuntime(destination, trust, signer, boundGuards,
                Objects.requireNonNull(pipeline, "pipeline")));
    }

    /**
     * Test composition: retry adapter, attempt gate and prepared HTTPS without
     * a circuit-breaker factory. Not a published pipeline.
     */
    public static InterServiceHttpClient retryWithoutBreaker(
            List<HttpDestination> destinations,
            ServiceAudienceSigner signer,
            SSLContext trust,
            ObjectProvider<DirectUserCredentialSource> userCredentials,
            List<PreExecutionGuard> guards) {
        List<PreExecutionGuard> boundGuards = List.copyOf(Objects.requireNonNull(guards, "guards"));
        return new DefaultInterServiceHttpClient(destinations, signer, trust, userCredentials, boundGuards,
            destination -> new DestinationRuntime(destination, trust, signer, boundGuards,
                new RetryAdapterFactory(), List.of()));
    }

    private DefaultInterServiceHttpClient(
            List<HttpDestination> destinations,
            ServiceAudienceSigner signer,
            SSLContext trust,
            ObjectProvider<DirectUserCredentialSource> userCredentials,
            List<PreExecutionGuard> guards,
            RuntimeFactory runtimes) {
        Objects.requireNonNull(destinations, "destinations");
        Objects.requireNonNull(signer, "signer");
        Objects.requireNonNull(trust, "trust");
        Objects.requireNonNull(runtimes, "runtimes");
        this.userCredentials = Objects.requireNonNull(userCredentials, "userCredentials");
        this.guards = List.copyOf(Objects.requireNonNull(guards, "guards"));
        JdkHttpClientProcessPolicy.require();
        Map<DestinationId, DestinationRuntime> bound = new LinkedHashMap<>();
        try {
            for (HttpDestination destination : destinations) {
                DestinationRuntime runtime = runtimes.create(destination);
                if (bound.putIfAbsent(destination.id(), runtime) != null) {
                    runtime.close();
                    throw new IllegalStateException("Duplicate HTTP destination: " + destination.id().name());
                }
            }
            if (bound.isEmpty()) {
                throw new IllegalStateException("At least one HTTP destination is required");
            }
            this.destinations = Map.copyOf(bound);
        } catch (RuntimeException | Error failure) {
            closeAll(bound.values());
            throw failure;
        }
    }

    @FunctionalInterface
    private interface RuntimeFactory {
        DestinationRuntime create(HttpDestination destination);
    }

    @Override
    public <T> Result<T, InterServiceHttpFailure> execute(
            DestinationId destination, InterServiceCall call, Class<T> type) {
        return execute(destination, call, JsonResponseContract.of(type));
    }

    @Override
    public <T> Result<T, InterServiceHttpFailure> execute(
            DestinationId destination, InterServiceCall call, ResponseContract<T> contract) {
        Objects.requireNonNull(destination, "destination");
        Objects.requireNonNull(call, "call");
        Objects.requireNonNull(contract, "contract");
        DestinationRuntime runtime = destinations.get(destination);
        if (runtime == null) {
            throw new IllegalArgumentException("Unknown HTTP destination: " + destination.name());
        }
        enforceGuards(destination, call);
        Result<PreparedCall<T>, InterServiceHttpFailure> prepared = prepare(runtime, call, contract);
        return prepared.fold(runtime::dispatch, error -> Result.err(error));
    }

    private void enforceGuards(DestinationId destination, InterServiceCall call) {
        for (PreExecutionGuard guard : guards) {
            Optional<GuardRejection> rejected =
                    Objects.requireNonNull(guard.reject(destination, call), "reject");
            if (rejected.isPresent()) {
                throw Objects.requireNonNull(rejected.get().toException(), "toException");
            }
        }
    }

    @Override
    public void requireDestination(DestinationId destination) {
        Objects.requireNonNull(destination, "destination");
        if (!destinations.containsKey(destination)) {
            throw new IllegalStateException("Unknown HTTP destination: " + destination.name());
        }
    }

    @Override
    public void close() {
        closeAll(destinations.values());
    }

    DestinationRuntime runtime(DestinationId destination) {
        return destinations.get(destination);
    }

    static void closeAll(Iterable<DestinationRuntime> runtimes) {
        RuntimeException failure = null;
        for (DestinationRuntime runtime : runtimes) {
            try {
                runtime.close();
            } catch (RuntimeException exception) {
                if (failure == null) {
                    failure = exception;
                } else {
                    failure.addSuppressed(exception);
                }
            }
        }
        if (failure != null) {
            throw failure;
        }
    }

    private <T> Result<PreparedCall<T>, InterServiceHttpFailure> prepare(
            DestinationRuntime runtime, InterServiceCall call, ResponseContract<T> contract) {
        URI target = runtime.endpoint().baseUri().resolve(call.path());
        if (!sameOrigin(runtime.endpoint().baseUri(), target)) {
            return Result.err(InterServiceHttpFailure.unavailable(runtime.endpoint().id(), "retarget"));
        }
        Optional<byte[]> body;
        try {
            body = call.body().map(JSON::writeValueAsBytes);
        } catch (RuntimeException invalid) {
            return Result.err(InterServiceHttpFailure.unavailable(runtime.endpoint().id(), "http_error"));
        }
        Optional<OpaqueCredential> delegated = Optional.empty();
        if (call.auth() == InterServiceCallAuth.DELEGATED) {
            if (!runtime.endpoint().allowDirectUserDelegation()) {
                return Result.err(InterServiceHttpFailure.unavailable(runtime.endpoint().id(), "delegation_forbidden"));
            }
            DirectUserCredentialSource source = userCredentials.getIfAvailable();
            Optional<OpaqueCredential> user = source == null ? Optional.empty() : source.directIamCredential();
            if (user.isEmpty()) {
                return Result.err(InterServiceHttpFailure.unavailable(runtime.endpoint().id(), "delegation_missing"));
            }
            delegated = user;
        }
        return Result.ok(new PreparedCall<>(runtime.endpoint(), call, target, body, delegated, contract));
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
}

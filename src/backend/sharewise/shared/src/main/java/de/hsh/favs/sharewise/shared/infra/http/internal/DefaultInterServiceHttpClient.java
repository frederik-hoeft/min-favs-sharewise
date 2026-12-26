package de.hsh.favs.sharewise.shared.infra.http.internal;

import de.hsh.favs.sharewise.shared.infra.http.DestinationCall;
import de.hsh.favs.sharewise.shared.infra.http.DestinationCallAuth;
import de.hsh.favs.sharewise.shared.infra.http.DestinationEndpoint;
import de.hsh.favs.sharewise.shared.infra.http.DestinationHttpFailure;
import de.hsh.favs.sharewise.shared.infra.http.DestinationId;
import de.hsh.favs.sharewise.shared.infra.http.DirectUserCredentialSource;
import de.hsh.favs.sharewise.shared.infra.http.InterServiceHttpClient;
import de.hsh.favs.sharewise.shared.infra.http.JsonResponseContract;
import de.hsh.favs.sharewise.shared.infra.http.ResponseContract;
import de.hsh.favs.sharewise.shared.infra.security.OpaqueCredential;
import de.hsh.favs.sharewise.shared.infra.web.internal.StrictJson;
import de.hsh.favs.sharewise.shared.result.Result;
import java.net.URI;
import java.time.Clock;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import javax.net.ssl.SSLContext;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import tools.jackson.databind.json.JsonMapper;

/**
 * Destination-scoped JDK HTTPS with Service JWT, optional captured IAM proof,
 * bulkhead, classified retry and attempt-level circuit accounting.
 */
public final class DefaultInterServiceHttpClient implements InterServiceHttpClient {
    static {
        // JDK retries ConnectException for every method unless this net property is true.
        // One application attempt must be one dispatch (D4.1). Set only when unset.
        if (System.getProperty("jdk.httpclient.disableRetryConnect") == null) {
            System.setProperty("jdk.httpclient.disableRetryConnect", "true");
        }
    }

    private static final JsonMapper JSON = StrictJson.mapper();

    private final Map<DestinationId, DestinationRuntime> destinations;
    private final ObjectProvider<DirectUserCredentialSource> userCredentials;
    private final Clock clock;

    public DefaultInterServiceHttpClient(
            List<DestinationEndpoint> endpoints,
            ServiceAudienceSigner signer,
            SSLContext trust,
            ObjectProvider<DirectUserCredentialSource> userCredentials,
            Clock clock) {
        Objects.requireNonNull(endpoints, "endpoints");
        Objects.requireNonNull(signer, "signer");
        Objects.requireNonNull(trust, "trust");
        this.userCredentials = Objects.requireNonNull(userCredentials, "userCredentials");
        this.clock = Objects.requireNonNull(clock, "clock");
        Map<DestinationId, DestinationRuntime> bound = new LinkedHashMap<>();
        for (DestinationEndpoint endpoint : endpoints) {
            if (bound.putIfAbsent(endpoint.id(), new DestinationRuntime(endpoint, trust, signer)) != null) {
                throw new IllegalStateException("Duplicate HTTP destination: " + endpoint.id().name());
            }
        }
        if (bound.isEmpty()) {
            throw new IllegalStateException("At least one HTTP destination is required");
        }
        this.destinations = Map.copyOf(bound);
    }

    @Override
    public <T> Result<T, DestinationHttpFailure> execute(
            DestinationId destination, DestinationCall call, Class<T> type) {
        return execute(destination, call, JsonResponseContract.of(type));
    }

    @Override
    public <T> Result<T, DestinationHttpFailure> execute(
            DestinationId destination, DestinationCall call, ResponseContract<T> contract) {
        Objects.requireNonNull(destination, "destination");
        Objects.requireNonNull(call, "call");
        Objects.requireNonNull(contract, "contract");
        DestinationRuntime runtime = destinations.get(destination);
        if (runtime == null) {
            throw new IllegalArgumentException("Unknown HTTP destination: " + destination.name());
        }
        if (TransactionSynchronizationManager.isActualTransactionActive()) {
            return Result.err(DestinationHttpFailure.unavailable(destination, "transaction_active"));
        }
        Result<PreparedCall<T>, DestinationHttpFailure> prepared = prepare(runtime, call, contract);
        return prepared.fold(runtime::dispatch, error -> Result.err(error));
    }

    @Override
    public void close() {
        for (DestinationRuntime runtime : destinations.values()) {
            runtime.close();
        }
    }

    private <T> Result<PreparedCall<T>, DestinationHttpFailure> prepare(
            DestinationRuntime runtime, DestinationCall call, ResponseContract<T> contract) {
        URI target = runtime.endpoint().baseUri().resolve(call.path());
        if (!sameOrigin(runtime.endpoint().baseUri(), target)) {
            return Result.err(DestinationHttpFailure.unavailable(runtime.endpoint().id(), "retarget"));
        }
        Optional<byte[]> body;
        try {
            body = call.body().map(JSON::writeValueAsBytes);
        } catch (RuntimeException invalid) {
            return Result.err(DestinationHttpFailure.unavailable(runtime.endpoint().id(), "http_error"));
        }
        Optional<OpaqueCredential> delegated = Optional.empty();
        if (call.auth() == DestinationCallAuth.DELEGATED) {
            if (!runtime.endpoint().allowDirectUserDelegation()) {
                return Result.err(DestinationHttpFailure.unavailable(runtime.endpoint().id(), "delegation_forbidden"));
            }
            DirectUserCredentialSource source = userCredentials.getIfAvailable();
            Optional<OpaqueCredential> user = source == null ? Optional.empty() : source.directIamCredential();
            if (user.isEmpty()) {
                return Result.err(DestinationHttpFailure.unavailable(runtime.endpoint().id(), "delegation_missing"));
            }
            delegated = user;
        }
        return Result.ok(new PreparedCall<>(runtime, call, target, body, delegated, contract, clock));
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

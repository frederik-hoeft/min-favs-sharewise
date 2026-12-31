package de.hsh.favs.sharewise.shared.infra.http.internal;

import de.hsh.favs.sharewise.shared.infra.http.InterServiceCall;
import de.hsh.favs.sharewise.shared.infra.http.HttpDestination;
import de.hsh.favs.sharewise.shared.infra.http.InterServiceDispatchCall;
import de.hsh.favs.sharewise.shared.infra.http.ResponseContract;
import de.hsh.favs.sharewise.shared.infra.security.OpaqueCredential;
import java.net.URI;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;

/** Logical-call inputs captured on the operation thread before dispatch. */
final class PreparedCall<T> implements InterServiceDispatchCall<T> {
    private final HttpDestination endpoint;
    private final InterServiceCall call;
    private final URI target;
    private final Optional<byte[]> body;
    private final Optional<OpaqueCredential> delegatedIam;
    private final ResponseContract<T> contract;
    private final AtomicInteger attempts = new AtomicInteger();

    PreparedCall(
            HttpDestination endpoint,
            InterServiceCall call,
            URI target,
            Optional<byte[]> body,
            Optional<OpaqueCredential> delegatedIam,
            ResponseContract<T> contract) {
        this.endpoint = endpoint;
        this.call = call;
        this.target = target;
        this.body = body;
        this.delegatedIam = delegatedIam;
        this.contract = contract;
    }

    @Override
    public HttpDestination destination() {
        return endpoint;
    }

    HttpDestination endpoint() {
        return endpoint;
    }

    static <T> PreparedCall<T> require(InterServiceDispatchCall<T> call) {
        if (call instanceof PreparedCall<T> prepared) {
            return prepared;
        }
        throw new IllegalArgumentException("dispatch call is not a prepared outbound call");
    }

    @Override
    public InterServiceCall call() {
        return call;
    }

    URI target() {
        return target;
    }

    Optional<byte[]> body() {
        return body;
    }

    Optional<OpaqueCredential> delegatedIam() {
        return delegatedIam;
    }

    ResponseContract<T> contract() {
        return contract;
    }

    int recordAttempt() {
        return attempts.incrementAndGet();
    }

    @Override
    public int attempts() {
        return attempts.get();
    }

    @Override
    public String toString() {
        return "PreparedCall[" + endpoint.id().name() + " " + call.method() + " " + call.path() + "]";
    }
}

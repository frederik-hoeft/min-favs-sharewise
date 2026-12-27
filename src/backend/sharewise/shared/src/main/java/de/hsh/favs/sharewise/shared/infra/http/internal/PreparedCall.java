package de.hsh.favs.sharewise.shared.infra.http.internal;

import de.hsh.favs.sharewise.shared.infra.http.InterServiceCall;
import de.hsh.favs.sharewise.shared.infra.http.HttpDestination;
import de.hsh.favs.sharewise.shared.infra.http.ResponseContract;
import de.hsh.favs.sharewise.shared.infra.security.OpaqueCredential;
import java.net.URI;
import java.time.Clock;
import java.util.Optional;

/** Immutable logical-call inputs captured on the operation thread before dispatch. */
final class PreparedCall<T> {
    private final HttpDestination endpoint;
    private final InterServiceCall call;
    private final URI target;
    private final Optional<byte[]> body;
    private final Optional<OpaqueCredential> delegatedIam;
    private final ResponseContract<T> contract;
    private final Clock clock;

    PreparedCall(
            HttpDestination endpoint,
            InterServiceCall call,
            URI target,
            Optional<byte[]> body,
            Optional<OpaqueCredential> delegatedIam,
            ResponseContract<T> contract,
            Clock clock) {
        this.endpoint = endpoint;
        this.call = call;
        this.target = target;
        this.body = body;
        this.delegatedIam = delegatedIam;
        this.contract = contract;
        this.clock = clock;
    }

    HttpDestination endpoint() {
        return endpoint;
    }

    InterServiceCall call() {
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

    Clock clock() {
        return clock;
    }

    @Override
    public String toString() {
        return "PreparedCall[" + endpoint.id().name() + " " + call.method() + " " + call.path() + "]";
    }
}

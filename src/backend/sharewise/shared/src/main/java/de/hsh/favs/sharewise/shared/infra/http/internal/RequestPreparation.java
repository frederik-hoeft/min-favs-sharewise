package de.hsh.favs.sharewise.shared.infra.http.internal;

import de.hsh.favs.sharewise.shared.infra.http.DestinationCallAuth;
import de.hsh.favs.sharewise.shared.infra.http.DestinationEndpoint;
import de.hsh.favs.sharewise.shared.infra.web.DelegatedAuthorizationTransport;
import java.net.http.HttpRequest;
import java.util.Objects;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;

/**
 * Per-attempt Service JWT and HTTP request for the destination audience.
 * Delegated IAM proof is captured with the logical call and is not re-resolved.
 */
final class RequestPreparation {
    private final DestinationEndpoint endpoint;
    private final ServiceAudienceSigner signer;

    RequestPreparation(ServiceAudienceSigner signer, DestinationEndpoint endpoint) {
        this.signer = Objects.requireNonNull(signer, "signer");
        this.endpoint = Objects.requireNonNull(endpoint, "endpoint");
    }

    String serviceToken() {
        return signer.sign(endpoint.audience());
    }

    HttpRequest httpRequest(PreparedCall<?> call, String serviceToken) {
        Objects.requireNonNull(call, "call");
        Objects.requireNonNull(serviceToken, "serviceToken");
        HttpRequest.Builder builder = HttpRequest.newBuilder(call.target())
            .timeout(endpoint.resilience().requestTimeout())
            .header(HttpHeaders.AUTHORIZATION, "Bearer " + serviceToken)
            .header(HttpHeaders.ACCEPT, MediaType.APPLICATION_JSON_VALUE + ", " + MediaType.APPLICATION_PROBLEM_JSON_VALUE);
        if (call.body().isPresent()) {
            builder.header(HttpHeaders.CONTENT_TYPE, MediaType.APPLICATION_JSON_VALUE);
            builder.method(call.call().method().name(), HttpRequest.BodyPublishers.ofByteArray(call.body().get()));
        } else {
            builder.method(call.call().method().name(), HttpRequest.BodyPublishers.noBody());
        }
        if (call.call().auth() == DestinationCallAuth.DELEGATED) {
            builder.header(DelegatedAuthorizationTransport.HEADER, "Bearer " + call.delegatedIam().orElseThrow().compact());
        }
        return builder.build();
    }
}

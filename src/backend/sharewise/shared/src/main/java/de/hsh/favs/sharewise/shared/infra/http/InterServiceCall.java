package de.hsh.favs.sharewise.shared.infra.http;

import java.util.Objects;
import java.util.Optional;
import org.springframework.http.HttpMethod;

/** One outbound call to a configured destination. Callers do not supply URLs or auth headers. */
public record InterServiceCall(
    HttpMethod method,
    String path,
    ReplaySafety safety,
    InterServiceCallAuth auth,
    Optional<Object> body
) {
    public InterServiceCall {
        Objects.requireNonNull(method, "method");
        Objects.requireNonNull(path, "path");
        Objects.requireNonNull(safety, "safety");
        Objects.requireNonNull(auth, "auth");
        Objects.requireNonNull(body, "body");
        if (!path.startsWith("/") || path.startsWith("//") || path.contains("\\")
                || path.contains(":") || path.contains("?") || path.contains("#")) {
            throw new IllegalArgumentException("path must be a destination-relative absolute path");
        }
        if (body.isPresent() && method == HttpMethod.GET) {
            throw new IllegalArgumentException("GET calls cannot carry a request body");
        }
        if (safety == ReplaySafety.UNCERTAIN
                && (method == HttpMethod.GET || method == HttpMethod.HEAD)) {
            throw new IllegalArgumentException(
                "uncertain calls cannot use GET or HEAD; the JDK may retry those methods when a keep-alive connection expires");
        }
    }

    public static InterServiceCall get(String path) {
        return new InterServiceCall(HttpMethod.GET, path, ReplaySafety.REPLAY_SAFE,
            InterServiceCallAuth.SERVICE_ONLY, Optional.empty());
    }

    public static InterServiceCall delegatedGet(String path) {
        return new InterServiceCall(HttpMethod.GET, path, ReplaySafety.REPLAY_SAFE,
            InterServiceCallAuth.DELEGATED, Optional.empty());
    }

    public static InterServiceCall uncertain(HttpMethod method, String path) {
        return new InterServiceCall(method, path, ReplaySafety.UNCERTAIN,
            InterServiceCallAuth.SERVICE_ONLY, Optional.empty());
    }

    public static InterServiceCall post(String path, Object body, InterServiceCallAuth auth) {
        return new InterServiceCall(HttpMethod.POST, path, ReplaySafety.UNCERTAIN,
            auth, Optional.of(Objects.requireNonNull(body, "body")));
    }

    public static InterServiceCall replaySafePost(String path, Object body, InterServiceCallAuth auth) {
        return new InterServiceCall(HttpMethod.POST, path, ReplaySafety.REPLAY_SAFE,
            auth, Optional.of(Objects.requireNonNull(body, "body")));
    }
}

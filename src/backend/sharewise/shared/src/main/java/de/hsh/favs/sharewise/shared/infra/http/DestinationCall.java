package de.hsh.favs.sharewise.shared.infra.http;

import java.util.Objects;
import java.util.Optional;
import org.springframework.http.HttpMethod;

/** One outbound call to a configured destination. Callers do not supply URLs or auth headers. */
public record DestinationCall(
    HttpMethod method,
    String path,
    DestinationCallSafety safety,
    DestinationCallAuth auth,
    Optional<Object> body
) {
    public DestinationCall {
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
        if (safety == DestinationCallSafety.UNCERTAIN
                && (method == HttpMethod.GET || method == HttpMethod.HEAD)) {
            throw new IllegalArgumentException(
                "uncertain calls cannot use GET or HEAD; the JDK may retry those methods when a keep-alive connection expires");
        }
    }

    public static DestinationCall get(String path) {
        return new DestinationCall(HttpMethod.GET, path, DestinationCallSafety.REPLAY_SAFE,
            DestinationCallAuth.SERVICE_ONLY, Optional.empty());
    }

    public static DestinationCall delegatedGet(String path) {
        return new DestinationCall(HttpMethod.GET, path, DestinationCallSafety.REPLAY_SAFE,
            DestinationCallAuth.DELEGATED, Optional.empty());
    }

    public static DestinationCall uncertain(HttpMethod method, String path) {
        return new DestinationCall(method, path, DestinationCallSafety.UNCERTAIN,
            DestinationCallAuth.SERVICE_ONLY, Optional.empty());
    }

    public static DestinationCall post(String path, Object body, DestinationCallAuth auth) {
        return new DestinationCall(HttpMethod.POST, path, DestinationCallSafety.UNCERTAIN,
            auth, Optional.of(Objects.requireNonNull(body, "body")));
    }

    public static DestinationCall replaySafePost(String path, Object body, DestinationCallAuth auth) {
        return new DestinationCall(HttpMethod.POST, path, DestinationCallSafety.REPLAY_SAFE,
            auth, Optional.of(Objects.requireNonNull(body, "body")));
    }
}

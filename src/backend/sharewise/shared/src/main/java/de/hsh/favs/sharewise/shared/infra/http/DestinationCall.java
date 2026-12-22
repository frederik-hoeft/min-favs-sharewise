package de.hsh.favs.sharewise.shared.infra.http;

import java.util.Objects;
import org.springframework.http.HttpMethod;

/** One outbound call to a configured destination. Callers do not supply URLs or auth headers. */
public record DestinationCall(HttpMethod method, String path, DestinationCallSafety safety) {
    public DestinationCall {
        Objects.requireNonNull(method, "method");
        Objects.requireNonNull(path, "path");
        Objects.requireNonNull(safety, "safety");
        if (!path.startsWith("/") || path.startsWith("//") || path.contains("\\")
                || path.contains(":") || path.contains("?")) {
            throw new IllegalArgumentException("path must be a destination-relative absolute path");
        }
        if (safety == DestinationCallSafety.REPLAY_SAFE && method != HttpMethod.GET) {
            throw new IllegalArgumentException("Only GET calls may be marked replay-safe");
        }
    }

    public static DestinationCall get(String path) {
        return new DestinationCall(HttpMethod.GET, path, DestinationCallSafety.REPLAY_SAFE);
    }

    public static DestinationCall uncertain(HttpMethod method, String path) {
        return new DestinationCall(method, path, DestinationCallSafety.UNCERTAIN);
    }
}

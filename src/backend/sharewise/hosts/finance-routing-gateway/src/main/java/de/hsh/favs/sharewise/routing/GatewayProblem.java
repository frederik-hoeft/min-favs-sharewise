package de.hsh.favs.sharewise.routing;

import java.nio.charset.StandardCharsets;
import org.springframework.http.MediaType;
import org.springframework.web.servlet.function.ServerResponse;

/**
 * Gateway-originated RFC 9457 {@code ProblemDetail} payload matching P9.6a D6.
 * All fields must be gateway-owned literals; never pass request URIs, headers or secret values.
 */
public record GatewayProblem(int status, String code, String title, String detail) {

    public static final MediaType PROBLEM_JSON_UTF8 = MediaType.parseMediaType("application/problem+json;charset=UTF-8");
    public static final String PROBLEM_JSON_HEADER = "application/problem+json;charset=UTF-8";

    public static GatewayProblem invalidRoutingPath(String detail) {
        return new GatewayProblem(400, "invalid_routing_path", "Invalid routing path", detail);
    }

    public static GatewayProblem routeNotFound(String detail) {
        return new GatewayProblem(404, "route_not_found", "Route not found", detail);
    }

    public static GatewayProblem shardUnavailable() {
        return new GatewayProblem(
                503,
                "finance_shard_unavailable",
                "Finance shard unavailable",
                "The target Finance shard circuit breaker is open.");
    }

    public static GatewayProblem shardOverloaded() {
        return new GatewayProblem(
                503,
                "finance_shard_overloaded",
                "Finance shard overloaded",
                "The target Finance shard bulkhead capacity is exhausted.");
    }

    public static GatewayProblem shardBadGateway() {
        return new GatewayProblem(
                502,
                "finance_shard_bad_gateway",
                "Finance shard connection failed",
                "The gateway could not complete a connection to the target Finance shard.");
    }

    public static GatewayProblem shardTimeout() {
        return new GatewayProblem(
                504,
                "finance_shard_timeout",
                "Finance shard timed out",
                "The target Finance shard did not respond before the configured timeout.");
    }

    public byte[] toJsonBytes() {
        String body = "{\"type\":\"about:blank\",\"title\":\"" + escapeJson(title)
                + "\",\"status\":" + status
                + ",\"detail\":\"" + escapeJson(detail)
                + "\",\"code\":\"" + escapeJson(code) + "\"}";
        return body.getBytes(StandardCharsets.UTF_8);
    }

    public ServerResponse toServerResponse() {
        byte[] bytes = toJsonBytes();
        return ServerResponse.status(status)
                .contentType(PROBLEM_JSON_UTF8)
                .header("Cache-Control", "no-store")
                .contentLength(bytes.length)
                .body(bytes);
    }

    private static String escapeJson(String value) {
        StringBuilder builder = new StringBuilder(value.length());
        for (int index = 0; index < value.length(); index++) {
            char ch = value.charAt(index);
            if (ch == '\\' || ch == '"') {
                builder.append('\\').append(ch);
            } else if (ch < 0x20) {
                builder.append(String.format("\\u%04x", (int) ch));
            } else {
                builder.append(ch);
            }
        }
        return builder.toString();
    }
}

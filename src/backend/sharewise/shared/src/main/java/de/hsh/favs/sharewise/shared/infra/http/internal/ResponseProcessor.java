package de.hsh.favs.sharewise.shared.infra.http.internal;

import de.hsh.favs.sharewise.shared.infra.http.CompletedHttpResponse;
import de.hsh.favs.sharewise.shared.infra.http.DestinationHttpFailure;
import de.hsh.favs.sharewise.shared.infra.http.DestinationId;
import de.hsh.favs.sharewise.shared.infra.http.ResponseContract;
import de.hsh.favs.sharewise.shared.infra.web.ApiProblems;
import de.hsh.favs.sharewise.shared.infra.web.internal.StrictJson;
import de.hsh.favs.sharewise.shared.result.Result;
import java.util.Optional;
import org.springframework.http.InvalidMediaTypeException;
import org.springframework.http.MediaType;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Classifies a completed wire response: success, denial, protocol failure or
 * ordinary upstream status.
 */
final class ResponseProcessor {
    private static final JsonMapper JSON = StrictJson.mapper();

    <T> AttemptOutcome<T> classify(
            DestinationId destination, ResponseContract<T> contract, JdkHttpExchange.WireResponse wire) {
        int status = wire.status();
        Optional<String> problemCode = problemCode(wire);
        if (wire.overflow()) {
            return protocol(destination, status, problemCode);
        }
        if (status >= 200 && status < 300) {
            CompletedHttpResponse response = new CompletedHttpResponse(
                status, mediaType(wire.contentType()), wire.body());
            Result<T, String> parsed = contract.readSuccess(response);
            return switch (parsed) {
                case Result.Ok<T, String>(T value) -> new AttemptOutcome<>(
                    Result.ok(value), AttemptOutcome.BreakerClass.SUCCESS,
                    AttemptOutcome.RetryClass.NOT_RETRYABLE, false);
                case Result.Err<T, String>(String reason) -> new AttemptOutcome<>(
                    Result.err(DestinationHttpFailure.unavailable(destination, reason, status)),
                    AttemptOutcome.BreakerClass.FAILURE,
                    AttemptOutcome.RetryClass.NOT_RETRYABLE, false);
            };
        }
        if (status >= 300 && status < 400) {
            return new AttemptOutcome<>(
                Result.err(statusFailure(destination, "redirect", status, problemCode)),
                AttemptOutcome.BreakerClass.FAILURE,
                AttemptOutcome.RetryClass.NOT_RETRYABLE, false);
        }
        Optional<DestinationHttpFailure.Denied> denied = contract.denial(destination, status, problemCode);
        if (denied.isPresent()) {
            return new AttemptOutcome<>(
                Result.err(denied.get()), AttemptOutcome.BreakerClass.SUCCESS,
                AttemptOutcome.RetryClass.NOT_RETRYABLE, false);
        }
        if (malformedProblem(wire)) {
            return protocol(destination, status, Optional.empty());
        }
        if (status == 502 || status == 503 || status == 504) {
            return new AttemptOutcome<>(
                Result.err(statusFailure(destination, "http_error", status, problemCode)),
                AttemptOutcome.BreakerClass.FAILURE,
                AttemptOutcome.RetryClass.RETRYABLE, false);
        }
        if (status == 401) {
            return new AttemptOutcome<>(
                Result.err(statusFailure(destination, "unauthorized", status, problemCode)),
                AttemptOutcome.BreakerClass.NEUTRAL,
                AttemptOutcome.RetryClass.NOT_RETRYABLE, false);
        }
        if (status >= 400 && status < 500) {
            return new AttemptOutcome<>(
                Result.err(statusFailure(destination, "http_error", status, problemCode)),
                AttemptOutcome.BreakerClass.NEUTRAL,
                AttemptOutcome.RetryClass.NOT_RETRYABLE, false);
        }
        return new AttemptOutcome<>(
            Result.err(statusFailure(destination, "http_error", status, problemCode)),
            AttemptOutcome.BreakerClass.FAILURE,
            AttemptOutcome.RetryClass.NOT_RETRYABLE, false);
    }

    private static <T> AttemptOutcome<T> protocol(
            DestinationId destination, int status, Optional<String> problemCode) {
        DestinationHttpFailure.Unavailable failure = problemCode.isPresent()
            ? DestinationHttpFailure.unavailable(destination, "http_error", status, problemCode.get())
            : DestinationHttpFailure.unavailable(destination, "http_error", status);
        return new AttemptOutcome<>(Result.err(failure), AttemptOutcome.BreakerClass.FAILURE,
            AttemptOutcome.RetryClass.NOT_RETRYABLE, false);
    }

    private static DestinationHttpFailure.Unavailable statusFailure(
            DestinationId destination, String reason, int status, Optional<String> problemCode) {
        if (problemCode.isPresent()) {
            return DestinationHttpFailure.unavailable(destination, reason, status, problemCode.get());
        }
        return DestinationHttpFailure.unavailable(destination, reason, status);
    }

    private static boolean malformedProblem(JdkHttpExchange.WireResponse wire) {
        Optional<String> contentType = wire.contentType();
        if (contentType.isEmpty() || !contentType.get().toLowerCase().contains(MediaType.APPLICATION_PROBLEM_JSON_VALUE)) {
            return false;
        }
        byte[] body = wire.body();
        if (body == null || body.length == 0) {
            return false;
        }
        try {
            JsonNode root = JSON.readTree(body);
            return root == null || !root.isObject();
        } catch (RuntimeException invalid) {
            return true;
        }
    }

    private static Optional<MediaType> mediaType(Optional<String> raw) {
        if (raw.isEmpty()) {
            return Optional.empty();
        }
        String value = raw.get().trim();
        if (value.isEmpty()) {
            return Optional.empty();
        }
        try {
            return Optional.of(MediaType.parseMediaType(value));
        } catch (InvalidMediaTypeException invalid) {
            return Optional.empty();
        }
    }

    private static Optional<String> problemCode(JdkHttpExchange.WireResponse wire) {
        byte[] body = wire.body();
        if (body == null || body.length == 0) {
            return Optional.empty();
        }
        try {
            JsonNode root = JSON.readTree(body);
            if (root == null || !root.isObject()) {
                return Optional.empty();
            }
            JsonNode code = root.get(ApiProblems.CODE_PROPERTY);
            if (code == null || !code.isString()) {
                return Optional.empty();
            }
            String value = code.asString();
            if (value == null || value.isBlank()) {
                return Optional.empty();
            }
            return Optional.of(value);
        } catch (RuntimeException invalid) {
            return Optional.empty();
        }
    }
}

package de.hsh.favs.sharewise.shared.infra.http;

import de.hsh.favs.sharewise.shared.infra.web.internal.StrictJson;
import de.hsh.favs.sharewise.shared.result.Result;
import java.util.Objects;
import java.util.Optional;
import tools.jackson.databind.json.JsonMapper;

/** Strict JSON success mapping with no authority-denial recognition. */
public final class JsonResponseContract<T> implements ResponseContract<T> {
    private static final JsonMapper JSON = StrictJson.mapper();
    private final Class<T> type;

    private JsonResponseContract(Class<T> type) {
        this.type = Objects.requireNonNull(type, "type");
    }

    public static <T> JsonResponseContract<T> of(Class<T> type) {
        return new JsonResponseContract<>(type);
    }

    @Override
    public Result<T, String> readSuccess(byte[] body) {
        if (body == null || body.length == 0) {
            return Result.err("http_error");
        }
        try {
            T parsed = JSON.readValue(body, type);
            if (parsed == null) {
                return Result.err("http_error");
            }
            return Result.ok(parsed);
        } catch (RuntimeException invalid) {
            return Result.err("http_error");
        }
    }

    @Override
    public Optional<DestinationHttpFailure.Denied> denial(
            DestinationId destination, int status, Optional<String> problemCode) {
        return Optional.empty();
    }
}

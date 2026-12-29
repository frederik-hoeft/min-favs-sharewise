package de.hsh.favs.sharewise.shared.infra.http;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import de.hsh.favs.sharewise.shared.result.Result;
import java.nio.charset.StandardCharsets;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;

class JsonResponseContractTests {
    private static final JsonResponseContract<Probe> JSON = JsonResponseContract.of(Probe.class);
    private static final byte[] BODY = "{\"ok\":\"true\"}".getBytes(StandardCharsets.UTF_8);

    @Test
    void mapsHttp200JsonIncludingCharset() {
        Result<Probe, String> parsed = JSON.readSuccess(new CompletedHttpResponse(
            200, Optional.of(MediaType.parseMediaType("application/json;charset=utf-8")), BODY));
        assertEquals("true", parsed.fold(Probe::ok, error -> { throw new AssertionError(error); }));
    }

    @Test
    void rejectsUnexpectedStatusMissingMediaTypeAndNonJson() {
        assertTrue(JSON.readSuccess(new CompletedHttpResponse(
            202, Optional.of(MediaType.APPLICATION_JSON), BODY)).isFailure());
        assertTrue(JSON.readSuccess(new CompletedHttpResponse(
            200, Optional.empty(), BODY)).isFailure());
        assertTrue(JSON.readSuccess(new CompletedHttpResponse(
            200, Optional.of(MediaType.TEXT_PLAIN), BODY)).isFailure());
        assertTrue(JSON.readSuccess(new CompletedHttpResponse(
            200, Optional.of(MediaType.APPLICATION_PROBLEM_JSON), BODY)).isFailure());
        assertTrue(JSON.readSuccess(new CompletedHttpResponse(
            200, Optional.of(MediaType.parseMediaType("*/*")), BODY)).isFailure());
        assertTrue(JSON.readSuccess(new CompletedHttpResponse(
            200, Optional.of(MediaType.parseMediaType("application/*")), BODY)).isFailure());
        assertTrue(JSON.readSuccess(new CompletedHttpResponse(
            200, Optional.of(MediaType.parseMediaType("application/*+json")), BODY)).isFailure());
    }

    private record Probe(String ok) {
    }
}

package de.hsh.favs.sharewise.shared.infra.web.internal;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.nio.ByteBuffer;
import java.time.Instant;
import java.util.Base64;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;

class StrictJsonTests {
    private static final JsonMapper JSON = StrictJson.mapper();

    @Test
    void authorityDtoRejectsEachCoercionUnknownDuplicatesNullsAndNumericEnums() {
        AuthorityResponse valid = JSON.readValue(
            "{\"permitted\":true,\"user\":\"alice\",\"revision\":1}", AuthorityResponse.class);
        assertEquals(new AuthorityResponse(true, "alice", 1), valid);
        assertThrows(JacksonException.class, () -> JSON.readValue(
            "{\"permitted\":\"true\",\"user\":\"alice\",\"revision\":1}", AuthorityResponse.class));
        assertThrows(JacksonException.class, () -> JSON.readValue(
            "{\"permitted\":true,\"user\":42,\"revision\":1}", AuthorityResponse.class));
        assertThrows(JacksonException.class, () -> JSON.readValue(
            "{\"permitted\":true,\"user\":\"alice\",\"revision\":1.5}", AuthorityResponse.class));
        assertThrows(JacksonException.class, () -> JSON.readValue(
            "{\"permitted\":true,\"user\":\"alice\",\"revision\":1,\"extra\":0}", AuthorityResponse.class));
        assertThrows(JacksonException.class, () -> JSON.readValue(
            "{\"permitted\":true,\"permitted\":false,\"user\":\"alice\",\"revision\":1}", AuthorityResponse.class));
        assertThrows(JacksonException.class, () -> JSON.readValue(
            "{\"permitted\":null,\"user\":\"alice\",\"revision\":1}", AuthorityResponse.class));
        assertEquals(new RoleResponse(Role.ADMIN), JSON.readValue("{\"role\":\"ADMIN\"}", RoleResponse.class));
        assertThrows(JacksonException.class, () -> JSON.readValue("{\"role\":1}", RoleResponse.class));
    }

    @Test
    void instantFieldsAcceptIso8601AndRejectNumericTimestamps() {
        Instant at = Instant.parse("2026-12-26T12:00:00Z");
        assertEquals(new Timed(at), JSON.readValue("{\"at\":\"2026-12-26T12:00:00Z\"}", Timed.class));
        assertThrows(JacksonException.class, () -> JSON.readValue("{\"at\":1730000000}", Timed.class));
        assertThrows(JacksonException.class, () -> JSON.readValue("{\"at\":1730000000.5}", Timed.class));
        assertThrows(JacksonException.class, () -> JSON.readValue("{\"at\":\"1730000000\"}", Timed.class));
    }

    @Test
    void uuidFieldsAcceptCanonicalSpellingAndRejectJacksonAliases() {
        UUID id = UUID.fromString("12345678-1234-4123-8123-1234567890ab");
        assertEquals(new Identified(id), JSON.readValue("{\"id\":\"" + id + "\"}", Identified.class));
        assertThrows(JacksonException.class, () -> JSON.readValue(
            "{\"id\":\"" + id.toString().toUpperCase() + "\"}", Identified.class));
        assertThrows(JacksonException.class, () -> JSON.readValue(
            "{\"id\":\"" + id.toString().replace("-", "") + "\"}", Identified.class));
        byte[] bytes = new byte[16];
        ByteBuffer.wrap(bytes).putLong(id.getMostSignificantBits()).putLong(id.getLeastSignificantBits());
        String base64 = Base64.getEncoder().encodeToString(bytes);
        assertThrows(JacksonException.class, () -> JSON.readValue("{\"id\":\"" + base64 + "\"}", Identified.class));
        assertThrows(JacksonException.class, () -> JSON.readValue("{\"id\":1}", Identified.class));
    }

    public record AuthorityResponse(boolean permitted, String user, int revision) { }

    public enum Role { ADMIN, MEMBER }

    public record RoleResponse(Role role) { }

    public record Timed(Instant at) { }

    public record Identified(UUID id) { }
}

package de.hsh.favs.sharewise.shared.infra.web.internal;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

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

    public record AuthorityResponse(boolean permitted, String user, int revision) { }

    public enum Role { ADMIN, MEMBER }

    public record RoleResponse(Role role) { }
}

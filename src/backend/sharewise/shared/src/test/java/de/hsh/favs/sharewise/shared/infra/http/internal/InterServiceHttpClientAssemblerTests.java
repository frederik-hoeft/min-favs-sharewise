package de.hsh.favs.sharewise.shared.infra.http.internal;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import de.hsh.favs.sharewise.shared.infra.http.AttemptHandlerRegistration;
import de.hsh.favs.sharewise.shared.infra.http.DestinationId;
import de.hsh.favs.sharewise.shared.infra.http.HttpDestination;
import de.hsh.favs.sharewise.shared.infra.http.HttpMiddlewareTemplates;
import de.hsh.favs.sharewise.shared.infra.http.InterServiceClientDefinition;
import de.hsh.favs.sharewise.shared.infra.http.InterServiceClientName;
import de.hsh.favs.sharewise.shared.infra.http.LogicalAttemptAdapterRegistration;
import de.hsh.favs.sharewise.shared.infra.http.LogicalHandlerRegistration;
import de.hsh.favs.sharewise.shared.infra.http.MiddlewareContribution;
import de.hsh.favs.sharewise.shared.infra.http.MiddlewareRegistrations;
import de.hsh.favs.sharewise.shared.infra.security.ServiceIdentity;
import java.net.URI;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class InterServiceHttpClientAssemblerTests {
    private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-11-20T12:00:00Z"), ZoneOffset.UTC);
    private static final InterServiceClientName AUTHORITY = InterServiceClientName.of("authority");
    private static final InterServiceClientName DELIVERY = InterServiceClientName.of("delivery");

    @TempDir Path directory;

    @Test
    void groupsRegistrationsByClientAndFlattensContributions() {
        InterServiceClientDefinition authority = definition(AUTHORITY);
        InterServiceClientDefinition delivery = definition(DELIVERY);
        MiddlewareRegistrations authorityRegs = HttpMiddlewareTemplates.authority(AUTHORITY);
        MiddlewareRegistrations deliveryRegs = HttpMiddlewareTemplates.delivery(DELIVERY);
        LogicalHandlerRegistration extra = new LogicalHandlerRegistration(DELIVERY, "trace", 50,
            (destination, binding, next) -> next);
        Map<InterServiceClientName, InterServiceHttpClientAssembler.AssembledClient> assembled =
            InterServiceHttpClientAssembler.assemble(
            List.of(authority, delivery),
            authorityRegs.logical(),
            List.of(authorityRegs.adapter(), deliveryRegs.adapter()),
            authorityRegs.attempts(),
            List.of(new MiddlewareContribution(
                List.of(deliveryRegs.logical().getFirst(), extra), List.of(), deliveryRegs.attempts())));
        assertEquals(2, assembled.size());
        assertEquals(1, assembled.get(AUTHORITY).registrations().logical().size());
        assertEquals(2, assembled.get(DELIVERY).registrations().logical().size());
        assertEquals(2, assembled.get(DELIVERY).registrations().attempts().size());
        assertEquals(3, assembled.get(AUTHORITY).registrations().attempts().size());
    }

    @Test
    void unknownClientAndDuplicateDefinitionFailFast() {
        InterServiceClientDefinition authority = definition(AUTHORITY);
        MiddlewareRegistrations authorityRegs = HttpMiddlewareTemplates.authority(AUTHORITY);
        IllegalStateException unknown = assertThrows(IllegalStateException.class,
            () -> InterServiceHttpClientAssembler.assemble(
                List.of(authority),
                HttpMiddlewareTemplates.delivery(DELIVERY).logical(),
                List.of(authorityRegs.adapter()),
                authorityRegs.attempts(),
                List.of()));
        assertTrue(unknown.getMessage().contains("Unknown HTTP client"));
        IllegalStateException duplicate = assertThrows(IllegalStateException.class,
            () -> InterServiceHttpClientAssembler.assemble(
                List.of(authority, definition(AUTHORITY)),
                List.of(),
                List.of(),
                List.of(),
                List.of()));
        assertTrue(duplicate.getMessage().contains("Duplicate HTTP client definition"));
    }

    @Test
    void twoAdaptersFailFast() {
        MiddlewareRegistrations authorityRegs = HttpMiddlewareTemplates.authority(AUTHORITY);
        IllegalStateException duplicate = assertThrows(IllegalStateException.class,
            () -> InterServiceHttpClientAssembler.assemble(
                List.of(definition(AUTHORITY)),
                authorityRegs.logical(),
                List.of(authorityRegs.adapter(), HttpMiddlewareTemplates.delivery(AUTHORITY).adapter()),
                authorityRegs.attempts(),
                List.of()));
        assertTrue(duplicate.getMessage().contains("adapter"));
    }

    @Test
    void sameRegistrationIdOnTwoClientsIsValid() {
        MiddlewareRegistrations authorityRegs = HttpMiddlewareTemplates.authority(AUTHORITY);
        MiddlewareRegistrations deliveryRegs = HttpMiddlewareTemplates.delivery(DELIVERY);
        Map<InterServiceClientName, InterServiceHttpClientAssembler.AssembledClient> assembled =
            InterServiceHttpClientAssembler.assemble(
                List.of(definition(AUTHORITY), definition(DELIVERY)),
                List.of(),
                List.of(),
                List.of(),
                List.of(
                    HttpMiddlewareTemplates.contribution(authorityRegs),
                    HttpMiddlewareTemplates.contribution(deliveryRegs)));
        assertEquals(HttpMiddlewareTemplates.BULKHEAD_ID, assembled.get(AUTHORITY).registrations().logical().getFirst().id());
        assertEquals(HttpMiddlewareTemplates.BULKHEAD_ID, assembled.get(DELIVERY).registrations().logical().getFirst().id());
    }

    @Test
    void missingAdapterFailsFast() {
        IllegalStateException missing = assertThrows(IllegalStateException.class,
            () -> InterServiceHttpClientAssembler.assemble(
                List.of(definition(AUTHORITY)),
                List.of(),
                List.of(),
                List.of(),
                List.of()));
        assertTrue(missing.getMessage().contains("adapter"));
    }

    private InterServiceClientDefinition definition(InterServiceClientName name) {
        return new InterServiceClientDefinition(
            name,
            List.of(HttpDestination.of(
                new DestinationId(name.value()),
                URI.create("https://example.test"),
                "urn:sharewise:api:" + name.value(),
                false)),
            new ServiceIdentity(name.value(), name.value() + "-main"),
            directory.resolve("trust.pem"),
            CLOCK,
            List.of());
    }
}

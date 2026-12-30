package de.hsh.favs.sharewise.groups.events.wire;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import de.hsh.favs.sharewise.groups.events.GroupCreatedV1;
import de.hsh.favs.sharewise.groups.events.GroupMemberAddedV1;
import de.hsh.favs.sharewise.groups.events.GroupMemberRemovedV1;
import de.hsh.favs.sharewise.identity.events.wire.MalformedFactException;
import de.hsh.favs.sharewise.identity.events.wire.WireFact;
import de.hsh.favs.sharewise.testsupport.messaging.GoldenFactVectors;
import de.hsh.favs.sharewise.testsupport.messaging.GoldenFactVectors.Vector;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

/** P93A-T14: the Group facts round-trip losslessly and the golden vectors hold. */
class GroupFactWireTests {

    private static final Instant AT = Instant.parse("2026-12-27T08:00:00Z");

    static List<Vector> vectors() {
        return GoldenFactVectors.forOwner("groups");
    }

    @Test
    void roundTripsAllThreeTypes() {
        GroupCreatedV1 created = new GroupCreatedV1(UUID.randomUUID(), UUID.randomUUID(), AT);
        GroupMemberAddedV1 added = new GroupMemberAddedV1(UUID.randomUUID(), UUID.randomUUID(),
            UUID.randomUUID(), Long.MAX_VALUE, AT);
        GroupMemberRemovedV1 removed = new GroupMemberRemovedV1(UUID.randomUUID(), UUID.randomUUID(),
            UUID.randomUUID(), Integer.MAX_VALUE + 1L, AT);

        assertEquals(created, GroupFactWire.decode(GroupFactWire.encode(created)));
        assertEquals(added, GroupFactWire.decode(GroupFactWire.encode(added)));
        assertEquals(removed, GroupFactWire.decode(GroupFactWire.encode(removed)));
        assertEquals("groups.member-added.v1", GroupFactWire.encode(added).type());
        assertEquals(added.eventId().toString(), GroupFactWire.encode(added).messageId());
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("vectors")
    void goldenVector(Vector vector) {
        WireFact fact = new WireFact(vector.type(), vector.messageId(), vector.contentType(), vector.body(),
            vector.headers());
        if (vector.valid()) {
            assertArrayEquals(vector.body(), reencode(GroupFactWire.decode(fact)).body());
        } else {
            assertThrows(MalformedFactException.class, () -> GroupFactWire.decode(fact));
        }
    }

    @Test
    void typedDecodersRejectOtherTypes() {
        WireFact created = GroupFactWire.encode(new GroupCreatedV1(UUID.randomUUID(), UUID.randomUUID(), AT));

        assertThrows(MalformedFactException.class, () -> GroupFactWire.decodeMemberAdded(created));
        assertThrows(MalformedFactException.class, () -> GroupFactWire.decodeMemberRemoved(created));
    }

    private static WireFact reencode(Record fact) {
        return switch (fact) {
            case GroupCreatedV1 created -> GroupFactWire.encode(created);
            case GroupMemberAddedV1 added -> GroupFactWire.encode(added);
            case GroupMemberRemovedV1 removed -> GroupFactWire.encode(removed);
            default -> throw new AssertionError(fact);
        };
    }
}

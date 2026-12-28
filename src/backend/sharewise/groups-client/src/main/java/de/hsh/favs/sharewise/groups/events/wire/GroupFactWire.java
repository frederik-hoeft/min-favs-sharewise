package de.hsh.favs.sharewise.groups.events.wire;

import de.hsh.favs.sharewise.groups.events.GroupCreatedV1;
import de.hsh.favs.sharewise.groups.events.GroupMemberAddedV1;
import de.hsh.favs.sharewise.groups.events.GroupMemberRemovedV1;
import de.hsh.favs.sharewise.identity.events.wire.FactJson;
import de.hsh.favs.sharewise.identity.events.wire.MalformedFactException;
import de.hsh.favs.sharewise.identity.events.wire.WireFact;
import java.util.Set;
import java.util.UUID;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * Wire codecs for {@code groups.group-created.v1}, {@code groups.member-added.v1} and
 * {@code groups.member-removed.v1} (P9.3a, D2).
 */
public final class GroupFactWire {

    public static final String GROUP_CREATED = "groups.group-created.v1";
    public static final String MEMBER_ADDED = "groups.member-added.v1";
    public static final String MEMBER_REMOVED = "groups.member-removed.v1";

    private static final Set<String> CREATED_FIELDS = Set.of("eventId", "groupId", "occurredAt");
    private static final Set<String> MEMBERSHIP_FIELDS =
        Set.of("eventId", "groupId", "userId", "membershipRevision", "occurredAt");

    private GroupFactWire() {
    }

    public static WireFact encode(GroupCreatedV1 event) {
        ObjectNode body = FactJson.body(event.eventId());
        body.put("groupId", event.groupId().toString());
        return FactJson.encode(GROUP_CREATED, event.eventId(), body, event.occurredAt());
    }

    public static WireFact encode(GroupMemberAddedV1 event) {
        return FactJson.encode(MEMBER_ADDED, event.eventId(),
            membership(event.eventId(), event.groupId(), event.userId(), event.membershipRevision()),
            event.occurredAt());
    }

    public static WireFact encode(GroupMemberRemovedV1 event) {
        return FactJson.encode(MEMBER_REMOVED, event.eventId(),
            membership(event.eventId(), event.groupId(), event.userId(), event.membershipRevision()),
            event.occurredAt());
    }

    /**
     * Decodes any supported Group fact by its logical type.
     *
     * @return a {@link GroupCreatedV1}, {@link GroupMemberAddedV1} or {@link GroupMemberRemovedV1}
     * @throws MalformedFactException for an unsupported type or a contract violation
     */
    public static Record decode(WireFact fact) {
        return switch (fact.type()) {
            case GROUP_CREATED -> decodeGroupCreated(fact);
            case MEMBER_ADDED -> decodeMemberAdded(fact);
            case MEMBER_REMOVED -> decodeMemberRemoved(fact);
            default -> throw new MalformedFactException("unsupported type " + fact.type());
        };
    }

    public static GroupCreatedV1 decodeGroupCreated(WireFact fact) {
        JsonNode body = FactJson.decode(fact, GROUP_CREATED, CREATED_FIELDS);
        return new GroupCreatedV1(FactJson.uuid(body, "eventId"), FactJson.uuid(body, "groupId"),
            FactJson.instant(body, "occurredAt"));
    }

    public static GroupMemberAddedV1 decodeMemberAdded(WireFact fact) {
        JsonNode body = FactJson.decode(fact, MEMBER_ADDED, MEMBERSHIP_FIELDS);
        return new GroupMemberAddedV1(FactJson.uuid(body, "eventId"), FactJson.uuid(body, "groupId"),
            FactJson.uuid(body, "userId"), FactJson.positiveLong(body, "membershipRevision"),
            FactJson.instant(body, "occurredAt"));
    }

    public static GroupMemberRemovedV1 decodeMemberRemoved(WireFact fact) {
        JsonNode body = FactJson.decode(fact, MEMBER_REMOVED, MEMBERSHIP_FIELDS);
        return new GroupMemberRemovedV1(FactJson.uuid(body, "eventId"), FactJson.uuid(body, "groupId"),
            FactJson.uuid(body, "userId"), FactJson.positiveLong(body, "membershipRevision"),
            FactJson.instant(body, "occurredAt"));
    }

    private static ObjectNode membership(UUID eventId, UUID groupId,
            UUID userId, long revision) {
        ObjectNode body = FactJson.body(eventId);
        body.put("groupId", groupId.toString());
        body.put("userId", userId.toString());
        body.put("membershipRevision", revision);
        return body;
    }
}

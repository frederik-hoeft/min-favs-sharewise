package de.hsh.favs.sharewise.messaging;

import java.time.Instant;
import java.util.Objects;

/**
 * Decoded, validated Group fact commands matching {@code groups-client} V1 events (D1, D2).
 */
public sealed interface GroupFact
        permits GroupFact.GroupCreatedFact, GroupFact.MemberAddedFact, GroupFact.MemberRemovedFact {

    String TYPE_GROUP_CREATED_V1 = "groups.group-created.v1";
    String TYPE_MEMBER_ADDED_V1 = "groups.member-added.v1";
    String TYPE_MEMBER_REMOVED_V1 = "groups.member-removed.v1";

    String logicalType();

    String projectionSubPath();

    String eventId();

    String groupId();

    Instant occurredAt();

    record GroupCreatedFact(String eventId, String groupId, Instant occurredAt) implements GroupFact {

        public GroupCreatedFact {
            validateCommon(eventId, groupId, occurredAt);
        }

        @Override
        public String logicalType() {
            return TYPE_GROUP_CREATED_V1;
        }

        @Override
        public String projectionSubPath() {
            return "group-created";
        }
    }

    record MemberAddedFact(
            String eventId,
            String groupId,
            String userId,
            long membershipRevision,
            Instant occurredAt) implements GroupFact {

        public MemberAddedFact {
            validateMembership(eventId, groupId, userId, membershipRevision, occurredAt);
        }

        @Override
        public String logicalType() {
            return TYPE_MEMBER_ADDED_V1;
        }

        @Override
        public String projectionSubPath() {
            return "member-added";
        }
    }

    record MemberRemovedFact(
            String eventId,
            String groupId,
            String userId,
            long membershipRevision,
            Instant occurredAt) implements GroupFact {

        public MemberRemovedFact {
            validateMembership(eventId, groupId, userId, membershipRevision, occurredAt);
        }

        @Override
        public String logicalType() {
            return TYPE_MEMBER_REMOVED_V1;
        }

        @Override
        public String projectionSubPath() {
            return "member-removed";
        }
    }

    private static void validateCommon(String eventId, String groupId, Instant occurredAt) {
        if (!CanonicalIds.isCanonicalUuid(eventId)) {
            throw new IllegalArgumentException("eventId must be a canonical lowercase UUID");
        }
        if (!CanonicalIds.isCanonicalUuidV7(groupId)) {
            throw new IllegalArgumentException("groupId must be a canonical lowercase RFC 9562 UUIDv7");
        }
        Objects.requireNonNull(occurredAt, "occurredAt");
    }

    private static void validateMembership(
            String eventId,
            String groupId,
            String userId,
            long membershipRevision,
            Instant occurredAt) {
        validateCommon(eventId, groupId, occurredAt);
        if (!CanonicalIds.isCanonicalUuid(userId)) {
            throw new IllegalArgumentException("userId must be a canonical lowercase UUID");
        }
        if (membershipRevision < 1L) {
            throw new IllegalArgumentException("membershipRevision must be >= 1");
        }
    }
}

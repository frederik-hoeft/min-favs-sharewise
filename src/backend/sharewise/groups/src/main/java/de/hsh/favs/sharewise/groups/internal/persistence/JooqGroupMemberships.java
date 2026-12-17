package de.hsh.favs.sharewise.groups.internal.persistence;

import static de.hsh.favs.sharewise.groups.internal.persistence.generated.Tables.GROUPS_;
import static de.hsh.favs.sharewise.groups.internal.persistence.generated.Tables.GROUP_MEMBERS;

import de.hsh.favs.sharewise.groups.internal.application.GroupWriteFailure;
import de.hsh.favs.sharewise.shared.result.Result;
import de.hsh.favs.sharewise.groups.internal.application.access.LockedGroup;
import de.hsh.favs.sharewise.groups.internal.application.membership.GroupMember;
import de.hsh.favs.sharewise.groups.internal.application.membership.GroupMembershipPort;
import de.hsh.favs.sharewise.groups.internal.application.membership.MembershipChangeContext;
import de.hsh.favs.sharewise.groups.GroupRole;
import de.hsh.favs.sharewise.groups.internal.persistence.generated.tables.GroupMembers;
import de.hsh.favs.sharewise.shared.infra.persistence.jooq.JooqAccess;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import org.jooq.Condition;
import org.jooq.Field;
import org.jooq.Record1;
import org.jooq.impl.DSL;
import org.springframework.context.annotation.Scope;
import org.springframework.stereotype.Repository;

/**
 * Membership persistence under the group-root mutation protocol. Membership inserts and deletes
 * advance the group's membership revision in the same segment; see {@link GroupMembershipPort}.
 */
@Repository
@Scope("operation")
class JooqGroupMemberships implements GroupMembershipPort {
    private final JooqAccess database;

    JooqGroupMemberships(JooqAccess database) {
        this.database = Objects.requireNonNull(database, "database");
    }

    @Override
    public Optional<GroupMember> memberForUser(LockedGroup group, UUID userId) {
        return GroupMembershipRead.execute(() -> database.dsl().select(GROUP_MEMBERS.ID, GROUP_MEMBERS.USER_ID, GROUP_MEMBERS.ROLE,
                GROUP_MEMBERS.JOINED_AT).from(GROUP_MEMBERS)
            .where(GROUP_MEMBERS.GROUP_ID.eq(group.id()).and(GROUP_MEMBERS.USER_ID.eq(userId)))
            .fetchOptional(row -> GroupProjections.member(row, GROUP_MEMBERS)));
    }

    @Override
    public Optional<MembershipChangeContext> changeContext(LockedGroup group, UUID userId, UUID membershipId) {
        GroupMembers caller = GROUP_MEMBERS.as("caller");
        GroupMembers target = GROUP_MEMBERS.as("target");
        GroupMembers other = GROUP_MEMBERS.as("other_member");
        Condition otherInGroup = other.GROUP_ID.eq(group.id()).and(other.ID.ne(target.ID));
        Field<Boolean> otherMembers = DSL.field(DSL.exists(DSL.selectOne().from(other).where(otherInGroup)));
        Field<Boolean> otherAdmins = DSL.field(DSL.exists(DSL.selectOne().from(other)
            .where(otherInGroup.and(other.ROLE.eq(GroupProjections.toDatabase(GroupRole.ADMIN))))));
        return database.dsl().select(caller.ID, caller.USER_ID, caller.ROLE, caller.JOINED_AT,
                target.ID, target.USER_ID, target.ROLE, target.JOINED_AT, otherMembers, otherAdmins)
            .from(caller).leftJoin(target).on(target.GROUP_ID.eq(group.id()).and(target.ID.eq(membershipId))
                .and(caller.ROLE.eq(GroupProjections.toDatabase(GroupRole.ADMIN)).or(target.ID.eq(caller.ID))))
            .where(caller.GROUP_ID.eq(group.id()).and(caller.USER_ID.eq(userId)))
            .fetchOptional(row -> new MembershipChangeContext(GroupProjections.member(row, caller),
                Optional.ofNullable(row.get(target.ID)).map(id -> GroupProjections.member(row, target)),
                row.get(otherMembers), row.get(otherAdmins)));
    }

    @Override
    public void setRole(LockedGroup group, UUID membershipId, GroupRole role) {
        requireChanged(database.dsl().update(GROUP_MEMBERS).set(GROUP_MEMBERS.ROLE, GroupProjections.toDatabase(role))
            .where(GROUP_MEMBERS.GROUP_ID.eq(group.id()).and(GROUP_MEMBERS.ID.eq(membershipId))).execute());
    }

    @Override
    public Result<Long, GroupWriteFailure> addMember(LockedGroup group, UUID userId) {
        return JooqMembershipInsertion.insert(database.dsl(), group.id(), userId, GroupRole.MEMBER)
            .map(added -> advanceMembershipRevision(group));
    }

    @Override
    public long removeMember(LockedGroup group, UUID membershipId) {
        requireChanged(database.dsl().deleteFrom(GROUP_MEMBERS)
            .where(GROUP_MEMBERS.GROUP_ID.eq(group.id()).and(GROUP_MEMBERS.ID.eq(membershipId))).execute());
        return advanceMembershipRevision(group);
    }

    /** The only write of {@code membership_revision}; runs after the membership row change. */
    private long advanceMembershipRevision(LockedGroup group) {
        return database.dsl().update(GROUPS_)
            .set(GROUPS_.MEMBERSHIP_REVISION, GROUPS_.MEMBERSHIP_REVISION.plus(1L))
            .where(GROUPS_.ID.eq(group.id()))
            .returningResult(GROUPS_.MEMBERSHIP_REVISION)
            .fetchOptional(Record1::value1)
            .orElseThrow(() -> new IllegalStateException("Expected the locked group to exist"));
    }

    private static void requireChanged(int changed) {
        if (changed != 1) {
            throw new IllegalStateException("Expected one current membership under the group root lock");
        }
    }

}

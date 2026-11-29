package de.hsh.favs.sharewise.groups.internal.persistence;

import static de.hsh.favs.sharewise.groups.internal.persistence.generated.Tables.GROUP_MEMBERS;
import static de.hsh.favs.sharewise.groups.internal.persistence.generated.Tables.USERS;

import de.hsh.favs.sharewise.groups.GroupRole;
import de.hsh.favs.sharewise.groups.internal.application.GroupWriteFailure;
import de.hsh.favs.sharewise.groups.internal.application.MissingCallerProjection;
import de.hsh.favs.sharewise.groups.internal.application.membership.MembershipInsertion;
import de.hsh.favs.sharewise.shared.result.Result;
import java.util.Objects;
import java.util.UUID;
import org.jooq.DSLContext;
import org.jooq.impl.DSL;

/** Shared conditional membership write; only absence of the referenced user is recoverable. */
final class JooqMembershipInsertion {
    private JooqMembershipInsertion() {
    }

    static Result<MembershipInsertion, GroupWriteFailure> insert(
            DSLContext db, UUID groupId, UUID userId, GroupRole role) {
        Objects.requireNonNull(groupId, "groupId");
        Objects.requireNonNull(userId, "userId");
        int changed = db.insertInto(GROUP_MEMBERS, GROUP_MEMBERS.GROUP_ID, GROUP_MEMBERS.USER_ID, GROUP_MEMBERS.ROLE)
            .select(db.select(DSL.val(groupId), USERS.ID,
                DSL.val(GroupProjections.toDatabase(role), GROUP_MEMBERS.ROLE.getDataType()))
                .from(USERS).where(USERS.ID.eq(userId)))
            .execute();
        return switch (changed) {
            case 0 -> Result.err(new MissingCallerProjection(userId));
            case 1 -> Result.ok(MembershipInsertion.ADDED);
            default -> throw new IllegalStateException("Expected at most one membership insertion");
        };
    }
}

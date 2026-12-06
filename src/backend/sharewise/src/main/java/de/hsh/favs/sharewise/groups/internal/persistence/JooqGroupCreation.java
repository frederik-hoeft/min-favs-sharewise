package de.hsh.favs.sharewise.groups.internal.persistence;

import static de.hsh.favs.sharewise.groups.internal.persistence.generated.Tables.GROUPS_;

import de.hsh.favs.sharewise.groups.internal.application.GroupWriteFailure;
import de.hsh.favs.sharewise.shared.result.Result;
import de.hsh.favs.sharewise.groups.internal.application.group.CreatedGroup;
import de.hsh.favs.sharewise.groups.internal.application.group.GroupCreationPort;
import de.hsh.favs.sharewise.groups.internal.application.group.GroupDetails;
import de.hsh.favs.sharewise.groups.internal.domain.GroupDescription;
import de.hsh.favs.sharewise.groups.internal.domain.GroupMetadata;
import de.hsh.favs.sharewise.groups.GroupRole;
import de.hsh.favs.sharewise.groups.internal.persistence.generated.tables.records.GroupsRecord;
import de.hsh.favs.sharewise.shared.infra.persistence.jooq.JooqAccess;
import java.util.Objects;
import java.util.UUID;
import org.jooq.DSLContext;
import org.springframework.context.annotation.Scope;
import org.springframework.stereotype.Repository;

/**
 * Inserts a group and its creator's {@code admin} membership in the caller's segment. The
 * conditional membership insert reports a missing projection; the caller rolls back the segment.
 * The returned membership revision is the column default stored with the group, not a constant.
 */
@Repository
@Scope("operation")
class JooqGroupCreation implements GroupCreationPort {

    private final JooqAccess database;

    JooqGroupCreation(JooqAccess database) {
        this.database = Objects.requireNonNull(database, "database");
    }

    @Override
    public Result<CreatedGroup, GroupWriteFailure> createWithAdministrator(UUID creatorId, GroupMetadata metadata) {
        Objects.requireNonNull(creatorId, "creatorId");
        Objects.requireNonNull(metadata, "metadata");
        DSLContext db = database.dsl();
        GroupsRecord group = db.insertInto(GROUPS_)
                .set(GROUPS_.NAME, metadata.name().value())
                .set(GROUPS_.DESCRIPTION, metadata.description().map(GroupDescription::value).orElse(null))
                .returning(GROUPS_.ID, GROUPS_.NAME, GROUPS_.DESCRIPTION, GROUPS_.CREATED_AT, GROUPS_.VERSION,
                        GROUPS_.MEMBERSHIP_REVISION)
                .fetchSingle();
        return JooqMembershipInsertion.insert(db, group.getId(), creatorId, GroupRole.ADMIN)
            .map(added -> new CreatedGroup(new GroupDetails(group.getId(), group.getName(), group.getDescription(),
                group.getCreatedAt().toInstant(), group.getVersion(), 1, GroupRole.ADMIN), group.getMembershipRevision()));
    }
}

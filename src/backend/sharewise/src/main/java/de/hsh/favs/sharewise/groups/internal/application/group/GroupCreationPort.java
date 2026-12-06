package de.hsh.favs.sharewise.groups.internal.application.group;

import de.hsh.favs.sharewise.groups.internal.application.GroupWriteFailure;
import de.hsh.favs.sharewise.shared.result.Result;
import de.hsh.favs.sharewise.groups.internal.domain.GroupMetadata;
import java.util.UUID;

/** Persists new groups. */
public interface GroupCreationPort {

    /**
     * Inserts a group and the creator's {@code admin} membership in the current segment.
     * A missing caller projection is a typed failure; the caller must roll back the segment.
     * Creation does not advance the membership revision: the new group's initial revision is the
     * owner membership's revision.
     */
    Result<CreatedGroup, GroupWriteFailure> createWithAdministrator(UUID creatorId, GroupMetadata metadata);
}

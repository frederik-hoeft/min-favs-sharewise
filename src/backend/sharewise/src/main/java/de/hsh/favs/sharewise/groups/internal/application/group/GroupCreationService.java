package de.hsh.favs.sharewise.groups.internal.application.group;

import de.hsh.favs.sharewise.groups.internal.application.GroupFailure;
import de.hsh.favs.sharewise.groups.internal.application.access.UserProjectionReconciler;
import de.hsh.favs.sharewise.groups.internal.domain.GroupMetadata;
import de.hsh.favs.sharewise.identity.IdentityContext;
import de.hsh.favs.sharewise.groups.internal.domain.MetadataViolation;
import de.hsh.favs.sharewise.shared.result.Result;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import org.springframework.context.annotation.Scope;
import org.springframework.stereotype.Component;

/** Creates a group whose only member and administrator is the authenticated caller. */
@Component
@Scope("operation")
public class GroupCreationService {

    private final UserProjectionReconciler reconciler;
    private final IdentityContext identity;
    private final GroupCreationPort groups;

    GroupCreationService(IdentityContext identity, UserProjectionReconciler reconciler, GroupCreationPort groups) {
        this.identity = Objects.requireNonNull(identity, "identity");
        this.reconciler = Objects.requireNonNull(reconciler, "reconciler");
        this.groups = Objects.requireNonNull(groups, "groups");
    }

    public Result<GroupDetails, GroupFailure> create(CreateGroupCommand command) {
        Objects.requireNonNull(command, "command");
        UUID userId = identity.requireUserId();
        Result<GroupMetadata, List<MetadataViolation>> metadata = GroupMetadata.parse(command.name(), command.description());
        return switch (metadata) {
            case Result.Err<GroupMetadata, List<MetadataViolation>>(List<MetadataViolation> violations) ->
                Result.err(new GroupFailure.InvalidMetadata(violations));
            case Result.Ok<GroupMetadata, List<MetadataViolation>>(GroupMetadata valid) -> reconciler.executeWrite(() ->
                groups.createWithAdministrator(userId, valid));
        };
    }
}

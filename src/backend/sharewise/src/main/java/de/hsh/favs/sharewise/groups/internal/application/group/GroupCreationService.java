package de.hsh.favs.sharewise.groups.internal.application.group;

import de.hsh.favs.sharewise.groups.internal.application.GroupEventPublisher;
import de.hsh.favs.sharewise.groups.internal.application.GroupFailure;
import de.hsh.favs.sharewise.groups.internal.application.GroupWriteFailure;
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

/**
 * Creates a group whose only member and administrator is the authenticated caller, and publishes
 * the creation and owner membership facts in the same segment.
 */
@Component
@Scope("operation")
public class GroupCreationService {

    private final UserProjectionReconciler reconciler;
    private final IdentityContext identity;
    private final GroupCreationPort groups;
    private final GroupEventPublisher events;

    GroupCreationService(IdentityContext identity, UserProjectionReconciler reconciler, GroupCreationPort groups,
            GroupEventPublisher events) {
        this.identity = Objects.requireNonNull(identity, "identity");
        this.reconciler = Objects.requireNonNull(reconciler, "reconciler");
        this.groups = Objects.requireNonNull(groups, "groups");
        this.events = Objects.requireNonNull(events, "events");
    }

    public Result<GroupDetails, GroupFailure> create(CreateGroupCommand command) {
        Objects.requireNonNull(command, "command");
        UUID userId = identity.requireUserId();
        Result<GroupMetadata, List<MetadataViolation>> metadata = GroupMetadata.parse(command.name(), command.description());
        return switch (metadata) {
            case Result.Err<GroupMetadata, List<MetadataViolation>>(List<MetadataViolation> violations) ->
                Result.err(new GroupFailure.InvalidMetadata(violations));
            case Result.Ok<GroupMetadata, List<MetadataViolation>>(GroupMetadata valid) -> reconciler.executeWrite(() ->
                createWithAdministrator(userId, valid));
        };
    }

    private Result<GroupDetails, GroupWriteFailure> createWithAdministrator(UUID creatorId, GroupMetadata metadata) {
        return groups.createWithAdministrator(creatorId, metadata).map(created -> {
            UUID groupId = created.details().id();
            events.groupCreated(groupId);
            events.memberAdded(groupId, creatorId, created.membershipRevision());
            return created.details();
        });
    }
}

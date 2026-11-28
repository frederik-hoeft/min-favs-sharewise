package de.hsh.favs.sharewise.groups.internal.application;

import de.hsh.favs.sharewise.groups.internal.domain.MetadataViolation;
import java.util.List;
import de.hsh.favs.sharewise.shared.validation.ValidationErrors;

/** Expected, typed outcomes that end a Group operation without committing a business mutation. */
public sealed interface GroupFailure extends GroupWriteFailure {

    /** The submitted metadata violates one or more field rules. */
    record InvalidMetadata(List<MetadataViolation> violations) implements GroupFailure {
        public InvalidMetadata {
            violations = List.copyOf(violations);
            if (violations.isEmpty()) {
                throw new IllegalArgumentException("violations must not be empty");
            }
        }
    }

    /** IAM found the caller's account/session ineligible during reconciliation. */
    record IdentityIneligible() implements GroupFailure { }

    /** IAM could not establish the caller's eligibility during reconciliation. */
    record IdentityUnavailable() implements GroupFailure { }

    /** The group does not exist or the caller is not a member; both are indistinguishable. */
    record GroupNotFound() implements GroupFailure { }

    /** The caller is a member but the operation requires the {@code admin} role. */
    record AdministratorRequired() implements GroupFailure { }

    /** The caller's expected group version is not the current version. */
    record VersionConflict() implements GroupFailure { }

    record MemberNotFound() implements GroupFailure { }
    record LastMember() implements GroupFailure { }
    record LastAdministrator() implements GroupFailure { }
    record SelfRoleChange() implements GroupFailure { }
    record InvalidInvitation(ValidationErrors errors) implements GroupFailure { }
    record InvitationNotFound() implements GroupFailure { }
    record InvitationUnavailable() implements GroupFailure { }
}

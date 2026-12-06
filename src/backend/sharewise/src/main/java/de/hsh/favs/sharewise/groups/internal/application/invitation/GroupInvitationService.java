package de.hsh.favs.sharewise.groups.internal.application.invitation;

import de.hsh.favs.sharewise.groups.internal.application.GroupEventPublisher;
import de.hsh.favs.sharewise.groups.internal.application.GroupFailure;
import de.hsh.favs.sharewise.groups.internal.application.GroupWriteFailure;
import de.hsh.favs.sharewise.groups.internal.application.access.UserProjectionReconciler;
import de.hsh.favs.sharewise.groups.internal.application.access.LockedGroup;
import de.hsh.favs.sharewise.groups.internal.application.membership.GroupAccess;
import de.hsh.favs.sharewise.groups.internal.application.membership.GroupMembershipPort;
import de.hsh.favs.sharewise.identity.IdentityContext;
import de.hsh.favs.sharewise.shared.infra.security.ApplicationToken;
import de.hsh.favs.sharewise.shared.infra.security.ApplicationTokenGenerator.GeneratedToken;
import de.hsh.favs.sharewise.shared.infra.security.ApplicationTokenGenerator;
import de.hsh.favs.sharewise.shared.infra.security.ApplicationTokenParser;
import de.hsh.favs.sharewise.shared.infra.transactions.Transactions;
import de.hsh.favs.sharewise.shared.result.Result;
import de.hsh.favs.sharewise.shared.validation.ValidationError;
import de.hsh.favs.sharewise.shared.validation.ValidationErrors;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;
import org.springframework.context.annotation.Scope;
import org.springframework.stereotype.Component;

/** Owns the invitation lifecycle; credentials never authorize administration. */
@Component
@Scope("operation")
public class GroupInvitationService {
    // Keep the HTTP timestamp within a portable ISO calendar range and PostgreSQL's supported range.
    private static final Instant MAX_EXPIRY = Instant.parse("9999-12-31T23:59:59.999999Z");

    private final UserProjectionReconciler reconciler;
    private final IdentityContext identity;
    private final GroupAccess access;
    private final GroupMembershipPort members;
    private final GroupInvitationPort invitations;
    private final ApplicationTokenGenerator generator;
    private final ApplicationTokenParser parser;
    private final GroupEventPublisher events;
    private final Transactions transactions;

    GroupInvitationService(IdentityContext identity, UserProjectionReconciler reconciler, GroupAccess access,
            GroupMembershipPort members, GroupInvitationPort invitations, ApplicationTokenGenerator generator,
            ApplicationTokenParser parser, GroupEventPublisher events, Transactions transactions) {
        this.identity = Objects.requireNonNull(identity);
        this.reconciler = Objects.requireNonNull(reconciler);
        this.access = Objects.requireNonNull(access);
        this.members = Objects.requireNonNull(members);
        this.invitations = Objects.requireNonNull(invitations);
        this.generator = Objects.requireNonNull(generator);
        this.parser = Objects.requireNonNull(parser);
        this.events = Objects.requireNonNull(events);
        this.transactions = Objects.requireNonNull(transactions);
    }

    public Result<List<InvitationSummary>, GroupFailure> list(UUID groupId) {
        UUID userId = identity.requireUserId();
        Objects.requireNonNull(groupId);
        return transactions.executeRead(() -> Result.<InvitationListing, GroupFailure>fromOptional(
            invitations.listForMember(groupId, userId), GroupFailure.GroupNotFound::new)
            .flatMap(listing -> listing.callerRole().isAdministrator() ? Result.ok(listing.invitations())
                : Result.err(new GroupFailure.AdministratorRequired())));
    }

    public Result<CreatedInvitation, GroupFailure> create(CreateInvitationCommand command) {
        Objects.requireNonNull(command);
        UUID userId = identity.requireUserId();
        return transactions.executeWrite(() -> asAdministrator(command.groupId(), userId,
            group -> createLocked(group, command)));
    }

    public Result<InvitationRevocationStatus, GroupFailure> revoke(UUID groupId, UUID selector) {
        Objects.requireNonNull(selector);
        UUID userId = identity.requireUserId();
        return transactions.executeWrite(() -> asAdministrator(groupId, userId, group ->
            invitations.revoke(group, selector) ? Result.ok(InvitationRevocationStatus.REVOKED)
                : Result.err(new GroupFailure.InvitationNotFound())));
    }

    public Result<InvitationPreview, GroupFailure> preview(String bearer) {
        identity.requireUserId();
        Optional<ApplicationToken> presented = parser.parse(bearer);
        if (presented.isEmpty()) {
            return unavailable();
        }
        return transactions.executeRead(() -> validatePresentedInvitation(presented.get())
            .map(context -> new InvitationPreview(context.groupName())));
    }

    public Result<InvitationRedemption, GroupFailure> redeem(String bearer) {
        UUID userId = identity.requireUserId();
        Optional<ApplicationToken> presented = parser.parse(bearer);
        if (presented.isEmpty()) {
            return unavailable();
        }
        return reconciler.executeWrite(() -> redeem(userId, presented.get()));
    }

    private <T> Result<T, GroupFailure> asAdministrator(UUID groupId, UUID userId,
            Function<LockedGroup, Result<T, GroupFailure>> action) {
        Objects.requireNonNull(groupId);
        return access.lockForMember(groupId, userId)
            .flatMap(GroupAccess.Access::requireAdministrator).flatMap(locked -> action.apply(locked.group()));
    }

    private Result<CreatedInvitation, GroupFailure> createLocked(LockedGroup group, CreateInvitationCommand command) {
        InvitationIssuanceMaterial material = invitations.issuanceMaterial(group);
        Instant now = material.createdAt();
        // PostgreSQL timestamptz has microsecond precision. Validate the exact persisted value.
        Instant expiry = command.expiresAt() == null ? null : command.expiresAt().truncatedTo(ChronoUnit.MICROS);
        Integer limit = command.maxUses();
        List<ValidationError> errors = new ArrayList<>();
        if (expiry != null && (!expiry.isAfter(now) || expiry.isAfter(MAX_EXPIRY))) {
            errors.add(new ValidationError("expiresAt", "invalid", "Select a future expiration within the supported calendar range."));
        }
        if (limit != null && limit < 1) {
            errors.add(new ValidationError("maxUses", "invalid", "The maximum number of uses must be positive."));
        }
        if (!errors.isEmpty()) {
            return Result.err(new GroupFailure.InvalidInvitation(new ValidationErrors(errors)));
        }
        GeneratedToken token = generator.generate(material.selector());
        InvitationSummary created = invitations.insert(group, token.selector(), token.verifierHash(), now, expiry, limit);
        return Result.ok(new CreatedInvitation(created, token));
    }

    private Result<InvitationRedemption, GroupWriteFailure> redeem(UUID userId, ApplicationToken token) {
        // Screen invalid credentials without entering the group synchronization boundary.
        // The pre-lock snapshot cannot authorize a write; revalidate after acquiring the lock.
        return validatePresentedInvitation(token)
            .<GroupWriteFailure>mapError(failure -> failure)
            .flatMap(verified -> Result.fromOptional(invitations.lockGroupForRedemption(token.selector()),
                GroupFailure.InvitationUnavailable::new))
            .flatMap(group -> redeemLocked(group, userId, token));
    }

    private Result<InvitationPreviewContext, GroupFailure> validatePresentedInvitation(ApplicationToken token) {
        return Result.<InvitationPreviewContext, GroupFailure>fromOptional(invitations.previewContext(token.selector()),
            GroupFailure.InvitationUnavailable::new).flatMap(context ->
                valid(context.invitation(), context.evaluatedAt(), token) ? Result.ok(context) : unavailable());
    }

    private Result<InvitationRedemption, GroupWriteFailure> redeemLocked(LockedGroup group, UUID userId, ApplicationToken token) {
        Optional<InvitationRedemptionContext> current = invitations.redemptionContext(group, token.selector(), userId);
        if (current.isEmpty()) {
            return Result.err(new GroupFailure.InvitationUnavailable());
        }
        InvitationRedemptionContext context = current.get();
        if (!valid(context.invitation(), context.evaluatedAt(), token)) {
            return Result.err(new GroupFailure.InvitationUnavailable());
        }
        if (context.alreadyMember()) {
            return Result.ok(new InvitationRedemption(group.id(), InvitationRedemption.Outcome.ALREADY_MEMBER));
        }
        return members.addMember(group, userId).map(revision -> {
            invitations.consume(group, token.selector());
            events.memberAdded(group.id(), userId, revision);
            return new InvitationRedemption(group.id(), InvitationRedemption.Outcome.JOINED);
        });
    }

    private static boolean valid(StoredInvitation invitation, Instant evaluatedAt, ApplicationToken token) {
        return invitation.matches(token) && invitation.summary().availableAt(evaluatedAt);
    }

    private static <T> Result<T, GroupFailure> unavailable() {
        return Result.err(new GroupFailure.InvitationUnavailable());
    }
}

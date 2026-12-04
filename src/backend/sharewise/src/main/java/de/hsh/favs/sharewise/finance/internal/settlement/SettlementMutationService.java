package de.hsh.favs.sharewise.finance.internal.settlement;

import de.hsh.favs.sharewise.finance.internal.actor.FinancialActorStore;
import de.hsh.favs.sharewise.finance.internal.actor.MembershipState;
import de.hsh.favs.sharewise.finance.internal.group.FinancialGroupState;
import de.hsh.favs.sharewise.finance.internal.group.FinancialRevision;
import de.hsh.favs.sharewise.finance.internal.history.ChangeKind;
import de.hsh.favs.sharewise.finance.internal.history.FinancialHistoryStore;
import de.hsh.favs.sharewise.finance.internal.history.SettlementChange;
import de.hsh.favs.sharewise.finance.internal.history.SettlementVersion;
import de.hsh.favs.sharewise.finance.internal.mutation.ActorEligibility;
import de.hsh.favs.sharewise.finance.internal.mutation.CommittedMutation;
import de.hsh.favs.sharewise.finance.internal.mutation.MonetaryFailure;
import de.hsh.favs.sharewise.finance.internal.mutation.MonetaryMutationProtocol;
import de.hsh.favs.sharewise.finance.internal.mutation.MonetaryMutationProtocol.LockedGroup;
import de.hsh.favs.sharewise.finance.internal.mutation.MonetaryMutationProtocol.PendingChange;
import de.hsh.favs.sharewise.shared.infra.identifiers.UuidV7Generator;
import de.hsh.favs.sharewise.shared.result.Result;
import java.util.HashSet;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.context.annotation.Scope;
import org.springframework.stereotype.Component;

/** Records and corrects reports of external transfers; only active parties can mutate a report. */
@Component
@Scope("operation")
public class SettlementMutationService {
    private final MonetaryMutationProtocol protocol;
    private final FinancialActorStore actors;
    private final FinancialHistoryStore history;
    private final UuidV7Generator keys;

    public SettlementMutationService(MonetaryMutationProtocol protocol, FinancialActorStore actors,
            FinancialHistoryStore history, UuidV7Generator keys) {
        this.protocol = Objects.requireNonNull(protocol, "protocol");
        this.actors = Objects.requireNonNull(actors, "actors");
        this.history = Objects.requireNonNull(history, "history");
        this.keys = Objects.requireNonNull(keys, "keys");
    }

    public Result<CommittedMutation, MonetaryFailure> create(SettlementCommands.Create command) {
        return protocol.mutate(command.groupId(), () -> SettlementTerms.create(command), this::creation);
    }

    public Result<CommittedMutation, MonetaryFailure> correct(SettlementCommands.Correct command) {
        return protocol.mutate(command.groupId(), () -> SettlementTerms.correct(command), (group, terms) ->
            editableVersion(group, command.key(), terms.expectedRevision()).map(latest -> revision ->
                new SettlementChange(latest.correctedAt(revision, terms.amount()), ChangeKind.UPDATE)));
    }

    public Result<CommittedMutation, MonetaryFailure> remove(SettlementCommands.Remove command) {
        return protocol.mutate(command.groupId(), () -> SettlementTerms.removal(command),
            (group, expected) -> editableVersion(group, command.key(), expected).map(latest -> revision ->
                new SettlementChange(latest.tombstoneAt(revision), ChangeKind.DELETE)));
    }

    private Result<PendingChange, MonetaryFailure> creation(LockedGroup group, SettlementTerms.Creation terms) {
        if (group.root().state() == FinancialGroupState.ARCHIVED) {
            return Result.err(new MonetaryFailure.GroupArchived());
        }
        Set<UUID> parties = Set.of(terms.senderId(), terms.recipientId());
        Set<UUID> required = new HashSet<>(parties);
        required.add(group.caller());
        Map<UUID, MembershipState> states = actors.findStates(group.root().id(), required);
        Optional<MonetaryFailure> caller = ActorEligibility.activeCallerFailure(states.get(group.caller()));
        if (caller.isPresent()) {
            return Result.err(caller.get());
        }
        if (!parties.contains(group.caller())) {
            return Result.err(new MonetaryFailure.SettlementPartyRequired());
        }
        if (!states.keySet().containsAll(parties)) {
            return Result.err(new MonetaryFailure.ActorNotReady());
        }
        UUID key = keys.generate();
        return Result.ok(revision -> new SettlementChange(new SettlementVersion(group.root().id(), key, revision,
            terms.senderId(), terms.recipientId(), terms.amount(), false), ChangeKind.CREATE));
    }

    private Result<SettlementVersion, MonetaryFailure> editableVersion(LockedGroup group, UUID key,
            FinancialRevision expected) {
        if (group.root().state() == FinancialGroupState.ARCHIVED) {
            return Result.err(new MonetaryFailure.GroupArchived());
        }
        Optional<MonetaryFailure> caller = ActorEligibility.activeCallerFailure(
            actors.findStates(group.root().id(), Set.of(group.caller())).get(group.caller()));
        if (caller.isPresent()) {
            return Result.err(caller.get());
        }
        Optional<SettlementVersion> latest = history.latestSettlementVersion(group.root().id(), key);
        if (latest.isEmpty() || latest.get().deleted()) {
            return Result.err(new MonetaryFailure.SettlementNotFound());
        }
        SettlementVersion version = latest.get();
        if (!version.isParty(group.caller())) {
            return Result.err(new MonetaryFailure.SettlementPartyRequired());
        }
        if (!version.revision().equals(expected)) {
            return Result.err(new MonetaryFailure.SettlementVersionConflict());
        }
        return Result.ok(version);
    }
}

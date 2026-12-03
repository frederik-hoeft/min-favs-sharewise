package de.hsh.favs.sharewise.finance.internal.testing;

import de.hsh.favs.sharewise.finance.internal.actor.FinancialActor;
import de.hsh.favs.sharewise.finance.internal.actor.FinancialActorStore;
import de.hsh.favs.sharewise.finance.internal.actor.MembershipState;
import de.hsh.favs.sharewise.finance.internal.group.FinancialGroup;
import de.hsh.favs.sharewise.finance.internal.group.FinancialGroupLookup;
import de.hsh.favs.sharewise.finance.internal.group.FinancialGroupState;
import de.hsh.favs.sharewise.finance.internal.group.FinancialGroupStore;
import de.hsh.favs.sharewise.finance.internal.group.FinancialRevision;
import de.hsh.favs.sharewise.finance.internal.history.ChangeKind;
import de.hsh.favs.sharewise.finance.internal.history.ExpenseChange;
import de.hsh.favs.sharewise.finance.internal.history.ExpenseVersion;
import de.hsh.favs.sharewise.finance.internal.history.FinancialChange;
import de.hsh.favs.sharewise.finance.internal.history.FinancialHistoryStore;
import de.hsh.favs.sharewise.finance.internal.query.ActorReference;
import de.hsh.favs.sharewise.finance.internal.query.FinancialReadStore;
import de.hsh.favs.sharewise.finance.internal.query.FinancialSnapshot;
import de.hsh.favs.sharewise.finance.internal.query.SnapshotRead;
import de.hsh.favs.sharewise.shared.infra.identifiers.UuidComparators;
import de.hsh.favs.sharewise.shared.infra.transactions.TransactionDecision;
import de.hsh.favs.sharewise.shared.infra.transactions.TransactionOutcome;
import de.hsh.favs.sharewise.shared.infra.transactions.Transactions;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Supplier;

/**
 * Test-only in-memory Finance stores and segment owner sharing one call journal. A segment keeps
 * its changes only if it commits; any other disposition or a callback failure restores the state
 * at segment start, like a physical rollback. As in {@code SpringTransactions}, requesting a
 * commit of a segment marked rollback-only fails with {@link IllegalStateException} and rolls
 * the segment back. The stores enforce the root-lock protocol: they require an active segment,
 * and actor, revision and history access requires the group's root lock from the same segment.
 * Revision advancement and history appends reject the same snapshots and key lifecycle
 * violations as their adapters, with untranslated exceptions. Reads require an active segment but
 * no root lock, like their adapter; the fake has no lifecycle journal, so a snapshot carries the root's
 * current state. PostgreSQL locking, snapshot and constraint semantics are covered by the E2E and
 * Integration suites.
 */
public final class RecordingFinanceStores {

    /** A journal entry of the history store, recorded for every appended change. */
    public record ChangeRecord(UUID groupId, FinancialRevision revision, ChangeKind kind, UUID actorId, UUID key) {
    }

    private final List<String> journal = new ArrayList<>();
    private final Map<UUID, FinancialGroup> roots = new HashMap<>();
    private final Map<ActorKey, FinancialActor> actors = new HashMap<>();
    private final List<ExpenseVersion> versions = new ArrayList<>();
    private final List<ChangeRecord> changeRecords = new ArrayList<>();
    private final Set<UUID> locked = new HashSet<>();
    private boolean active;
    private boolean rollbackOnly;
    private String failingCall;
    private RuntimeException failure;

    private final Transactions transactions = new Transactions() {
        @Override
        public <T> T execute(Supplier<TransactionOutcome<T>> operation) {
            Objects.requireNonNull(operation, "operation");
            if (active) {
                throw new IllegalStateException("nested segment");
            }
            Map<UUID, FinancialGroup> rootsAtStart = Map.copyOf(roots);
            Map<ActorKey, FinancialActor> actorsAtStart = Map.copyOf(actors);
            List<ExpenseVersion> versionsAtStart = List.copyOf(versions);
            List<ChangeRecord> changeRecordsAtStart = List.copyOf(changeRecords);
            active = true;
            rollbackOnly = false;
            journal.add("begin");
            boolean committed = false;
            try {
                TransactionOutcome<T> outcome = Objects.requireNonNull(operation.get(), "outcome");
                if (rollbackOnly && outcome.decision() == TransactionDecision.COMMIT) {
                    // Mirrors SpringTransactions: the segment fails and rolls back instead of downgrading.
                    throw new IllegalStateException("Cannot commit a rollback-only transaction segment");
                }
                journal.add(outcome.decision().name());
                committed = outcome.decision() == TransactionDecision.COMMIT;
                return outcome.result();
            } catch (RuntimeException | Error callbackFailure) {
                journal.add("failed");
                throw callbackFailure;
            } finally {
                if (!committed) {
                    roots.clear();
                    roots.putAll(rootsAtStart);
                    actors.clear();
                    actors.putAll(actorsAtStart);
                    versions.clear();
                    versions.addAll(versionsAtStart);
                    changeRecords.clear();
                    changeRecords.addAll(changeRecordsAtStart);
                }
                locked.clear();
                active = false;
            }
        }

        @Override
        public void markRollbackOnly() {
            requireActive();
            rollbackOnly = true;
        }

        @Override
        public boolean isRollbackOnly() {
            requireActive();
            return rollbackOnly;
        }
    };

    private final FinancialGroupStore groups = new FinancialGroupStore() {
        @Override
        public FinancialGroup ensureAndLock(UUID groupId) {
            call("groups.ensureAndLock");
            locked.add(groupId);
            return roots.computeIfAbsent(groupId,
                    id -> new FinancialGroup(id, FinancialGroupState.PROVISIONING, new FinancialRevision(0)));
        }

        @Override
        public FinancialGroupLookup lockExisting(UUID groupId) {
            call("groups.lockExisting");
            Optional<FinancialGroup> root = Optional.ofNullable(roots.get(groupId));
            root.ifPresent(present -> locked.add(present.id()));
            return new FinancialGroupLookup(root);
        }

        @Override
        public FinancialGroup activate(FinancialGroup snapshot) {
            call("groups.activate");
            requireLocked(snapshot.id());
            if (snapshot.state() != FinancialGroupState.PROVISIONING
                    || roots.get(snapshot.id()).state() != FinancialGroupState.PROVISIONING) {
                throw new IllegalStateException("not provisioning");
            }
            FinancialGroup open = new FinancialGroup(snapshot.id(), FinancialGroupState.OPEN, snapshot.currentRevision());
            roots.put(open.id(), open);
            return open;
        }

        @Override
        public FinancialGroup advanceRevision(FinancialGroup snapshot) {
            call("groups.advanceRevision");
            requireLocked(snapshot.id());
            if (snapshot.state() == FinancialGroupState.PROVISIONING || !snapshot.equals(roots.get(snapshot.id()))) {
                throw new IllegalArgumentException("provisioning or mismatched snapshot");
            }
            FinancialGroup advanced = new FinancialGroup(snapshot.id(), snapshot.state(),
                    snapshot.currentRevision().next());
            roots.put(advanced.id(), advanced);
            return advanced;
        }
    };

    private final FinancialActorStore actorStore = new FinancialActorStore() {
        @Override
        public Optional<FinancialActor> find(UUID groupId, UUID userId) {
            call("actors.find");
            requireLocked(groupId);
            return Optional.ofNullable(actors.get(new ActorKey(groupId, userId)));
        }

        @Override
        public Map<UUID, MembershipState> findStates(UUID groupId, Set<UUID> userIds) {
            call("actors.findStates");
            requireLocked(groupId);
            Map<UUID, MembershipState> states = new HashMap<>();
            for (UUID userId : Set.copyOf(userIds)) {
                actor(groupId, userId).ifPresent(actor -> states.put(userId, actor.state()));
            }
            return Map.copyOf(states);
        }

        @Override
        public void insert(FinancialActor actor) {
            call("actors.insert");
            requireLocked(actor.groupId());
            if (!roots.containsKey(actor.groupId())) {
                throw new IllegalStateException("missing root");
            }
            if (actors.putIfAbsent(ActorKey.of(actor), actor) != null) {
                throw new IllegalStateException("duplicate actor");
            }
        }

        @Override
        public void supersede(FinancialActor current, FinancialActor next) {
            call("actors.supersede");
            requireLocked(current.groupId());
            if (!current.sameIdentity(next) || next.upstreamRevision() <= current.upstreamRevision()) {
                throw new IllegalArgumentException("invalid supersede");
            }
            if (!actors.replace(ActorKey.of(current), current, next)) {
                throw new IllegalStateException("stored actor differs");
            }
        }
    };

    private final FinancialHistoryStore history = new FinancialHistoryStore() {
        @Override
        public Optional<ExpenseVersion> latestExpenseVersion(UUID groupId, UUID key) {
            call("history.latestExpenseVersion");
            requireLocked(groupId);
            return latest(groupId, key);
        }

        @Override
        public void append(FinancialGroup advanced, UUID actorId, FinancialChange change) {
            call("history.append");
            Objects.requireNonNull(actorId, "actorId");
            requireLocked(advanced.id());
            switch (change) {
                case ExpenseChange(ExpenseVersion version, ChangeKind kind) -> {
                    if (advanced.state() == FinancialGroupState.PROVISIONING
                            || !version.groupId().equals(advanced.id())
                            || !version.revision().equals(advanced.currentRevision())
                            || !advanced.equals(roots.get(advanced.id()))) {
                        throw new IllegalArgumentException("change does not match the advanced root");
                    }
                    Optional<ExpenseVersion> latest = latest(version.groupId(), version.key());
                    boolean follows = latest.isPresent() && !latest.get().deleted();
                    if (kind == ChangeKind.CREATE ? latest.isPresent() : !follows) {
                        throw new IllegalStateException("key lifecycle violated: " + kind + " " + version.key());
                    }
                    versions.add(version);
                    changeRecords.add(new ChangeRecord(version.groupId(), version.revision(), kind, actorId,
                            version.key()));
                }
            }
        }
    };

    private final FinancialReadStore reads = new FinancialReadStore() {
        @Override
        public SnapshotRead<List<ActorReference>> currentActors(UUID groupId) {
            call("reads.currentActors");
            Objects.requireNonNull(groupId, "groupId");
            FinancialGroupLookup root = new FinancialGroupLookup(Optional.ofNullable(roots.get(groupId)));
            return new SnapshotRead<>(root, root.group()
                    .filter(group -> group.state() != FinancialGroupState.PROVISIONING)
                    .map(group -> new SnapshotRead.Resolved<>(
                            new FinancialSnapshot(group.id(), group.currentRevision(), group.state()),
                            actorsOf(groupId))));
        }
    };

    public Transactions transactions() {
        return transactions;
    }

    public FinancialGroupStore groups() {
        return groups;
    }

    public FinancialActorStore actors() {
        return actorStore;
    }

    public FinancialHistoryStore history() {
        return history;
    }

    public FinancialReadStore reads() {
        return reads;
    }

    /** Calls and segment dispositions in order since construction or the last reset. */
    public List<String> journal() {
        return List.copyOf(journal);
    }

    public void resetJournal() {
        journal.clear();
    }

    /** Fails the next invocation of the named store call after recording it, then disarms. */
    public void failOn(String call, RuntimeException toThrow) {
        failingCall = Objects.requireNonNull(call, "call");
        failure = Objects.requireNonNull(toThrow, "toThrow");
    }

    public void seedRoot(FinancialGroup root) {
        roots.put(root.id(), root);
    }

    public void seedActor(FinancialActor actor) {
        if (!roots.containsKey(actor.groupId())) {
            throw new IllegalStateException("missing root");
        }
        actors.put(ActorKey.of(actor), actor);
    }

    /** Seeds a committed version and its journal entry, recorded for the payer; the root is not changed. */
    public void seedVersion(ExpenseVersion version, ChangeKind kind) {
        if (!roots.containsKey(version.groupId())) {
            throw new IllegalStateException("missing root");
        }
        versions.add(new ExpenseChange(version, kind).version());
        changeRecords.add(new ChangeRecord(version.groupId(), version.revision(), kind, version.payerId(),
                version.key()));
    }

    public Optional<FinancialGroup> root(UUID groupId) {
        return Optional.ofNullable(roots.get(groupId));
    }

    public Optional<FinancialActor> actor(UUID groupId, UUID userId) {
        return Optional.ofNullable(actors.get(new ActorKey(groupId, userId)));
    }

    public int actorCount() {
        return actors.size();
    }

    /** All committed expense versions in append order. */
    public List<ExpenseVersion> versions() {
        return List.copyOf(versions);
    }

    /** All committed journal entries in append order. */
    public List<ChangeRecord> changeRecords() {
        return List.copyOf(changeRecords);
    }

    private Optional<ExpenseVersion> latest(UUID groupId, UUID key) {
        Optional<ExpenseVersion> latest = Optional.empty();
        for (ExpenseVersion version : versions) {
            if (version.groupId().equals(groupId) && version.key().equals(key)
                    && latest.map(found -> found.revision().compareTo(version.revision()) < 0).orElse(true)) {
                latest = Optional.of(version);
            }
        }
        return latest;
    }

    private List<ActorReference> actorsOf(UUID groupId) {
        List<ActorReference> references = new ArrayList<>();
        for (FinancialActor actor : actors.values()) {
            if (actor.groupId().equals(groupId)) {
                references.add(new ActorReference(actor.userId(), actor.state()));
            }
        }
        references.sort(Comparator.comparing(ActorReference::userId, UuidComparators.CANONICAL));
        return List.copyOf(references);
    }

    private void call(String name) {
        requireActive();
        journal.add(name);
        if (name.equals(failingCall)) {
            RuntimeException thrown = failure;
            failingCall = null;
            failure = null;
            throw thrown;
        }
    }

    private void requireActive() {
        if (!active) {
            throw new IllegalStateException("No active segment");
        }
    }

    private void requireLocked(UUID groupId) {
        if (!locked.contains(groupId)) {
            throw new IllegalStateException("Root lock not held for " + groupId);
        }
    }

    private record ActorKey(UUID groupId, UUID userId) {
        static ActorKey of(FinancialActor actor) {
            return new ActorKey(actor.groupId(), actor.userId());
        }
    }
}

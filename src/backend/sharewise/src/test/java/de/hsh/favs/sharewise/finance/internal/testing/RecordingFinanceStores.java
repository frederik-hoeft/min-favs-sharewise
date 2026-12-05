package de.hsh.favs.sharewise.finance.internal.testing;

import de.hsh.favs.sharewise.finance.internal.accounting.Allocation;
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
import de.hsh.favs.sharewise.finance.internal.history.FinancialLedgerStore;
import de.hsh.favs.sharewise.finance.internal.history.LifecycleChange;
import de.hsh.favs.sharewise.finance.internal.history.MonetaryChange;
import de.hsh.favs.sharewise.finance.internal.history.SettlementChange;
import de.hsh.favs.sharewise.finance.internal.history.SettlementVersion;
import de.hsh.favs.sharewise.finance.internal.query.ActorReference;
import de.hsh.favs.sharewise.finance.internal.query.ActorSets;
import de.hsh.favs.sharewise.finance.internal.query.BalanceReader;
import de.hsh.favs.sharewise.finance.internal.query.Balances;
import de.hsh.favs.sharewise.finance.internal.query.ChangeMetadata;
import de.hsh.favs.sharewise.finance.internal.query.ExpenseDetail;
import de.hsh.favs.sharewise.finance.internal.query.ExpenseJournalEntry;
import de.hsh.favs.sharewise.finance.internal.query.ExpenseList;
import de.hsh.favs.sharewise.finance.internal.query.ExpenseReader;
import de.hsh.favs.sharewise.finance.internal.query.ExpenseSummary;
import de.hsh.favs.sharewise.finance.internal.query.FinancialActorReader;
import de.hsh.favs.sharewise.finance.internal.query.FinancialSnapshot;
import de.hsh.favs.sharewise.finance.internal.query.FinancialView;
import de.hsh.favs.sharewise.finance.internal.query.Journal;
import de.hsh.favs.sharewise.finance.internal.query.JournalEntry;
import de.hsh.favs.sharewise.finance.internal.query.JournalReader;
import de.hsh.favs.sharewise.finance.internal.query.RevisionBound;
import de.hsh.favs.sharewise.finance.internal.query.SettlementDetail;
import de.hsh.favs.sharewise.finance.internal.query.SettlementJournalEntry;
import de.hsh.favs.sharewise.finance.internal.query.SettlementList;
import de.hsh.favs.sharewise.finance.internal.query.SettlementPayload;
import de.hsh.favs.sharewise.finance.internal.query.SettlementReader;
import de.hsh.favs.sharewise.finance.internal.query.SettlementSummary;
import de.hsh.favs.sharewise.finance.internal.query.SnapshotRead;
import de.hsh.favs.sharewise.shared.infra.identifiers.UuidComparators;
import de.hsh.favs.sharewise.shared.infra.transactions.TransactionDecision;
import de.hsh.favs.sharewise.shared.infra.transactions.TransactionOutcome;
import de.hsh.favs.sharewise.shared.infra.transactions.Transactions;
import java.time.Instant;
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
import java.util.function.Function;
import java.util.function.Predicate;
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
 * no root lock, like their adapter, and select effective versions by the same rule; lifecycle entries
 * are recorded apart ({@link #lifecycleRecords()}) and not projected by the fake's journal, so a
 * snapshot carries the root's current state and the journal holds monetary entries only, which must
 * still form the complete prefix; it has no clock, so every journal entry is
 * recorded at {@link #RECORDED_AT}. PostgreSQL locking, snapshot and constraint semantics are covered
 * by the E2E and Integration suites.
 */
public final class RecordingFinanceStores {

    /** A journal entry of the history store, recorded for every appended change. */
    public record ChangeRecord(UUID groupId, FinancialRevision revision, ChangeKind kind, UUID actorId, UUID key,
            boolean settlement) {
        public ChangeRecord(UUID groupId, FinancialRevision revision, ChangeKind kind, UUID actorId, UUID key) {
            this(groupId, revision, kind, actorId, key, false);
        }
    }

    /** A lifecycle journal entry, kept apart from the monetary journal that the fake's reads project. */
    public record LifecycleRecord(UUID groupId, FinancialRevision revision, FinancialGroupState newState, UUID actorId) {
    }

    /** The recording time of every journal entry; the fake has no clock. */
    public static final Instant RECORDED_AT = Instant.parse("2026-01-01T00:00:00Z");

    private record BalanceKey(UUID groupId, FinancialRevision revision, UUID callerId) {}

    private final Map<BalanceKey, Balances> balanceProjections = new HashMap<>();
    private final List<String> journal = new ArrayList<>();
    private final Map<UUID, FinancialGroup> roots = new HashMap<>();
    private final Map<ActorKey, FinancialActor> actors = new HashMap<>();
    private final List<ExpenseVersion> versions = new ArrayList<>();
    private final List<SettlementVersion> settlements = new ArrayList<>();
    private final List<ChangeRecord> changeRecords = new ArrayList<>();
    private final List<LifecycleRecord> lifecycleRecords = new ArrayList<>();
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
            List<SettlementVersion> settlementsAtStart = List.copyOf(settlements);
            List<ChangeRecord> changeRecordsAtStart = List.copyOf(changeRecords);
            List<LifecycleRecord> lifecycleRecordsAtStart = List.copyOf(lifecycleRecords);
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
                    settlements.clear();
                    settlements.addAll(settlementsAtStart);
                    changeRecords.clear();
                    changeRecords.addAll(changeRecordsAtStart);
                    lifecycleRecords.clear();
                    lifecycleRecords.addAll(lifecycleRecordsAtStart);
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

        @Override
        public FinancialGroup transition(FinancialGroup advanced, FinancialGroupState newState) {
            call("groups.transition");
            requireLocked(advanced.id());
            if (advanced.state() == FinancialGroupState.PROVISIONING || newState == FinancialGroupState.PROVISIONING
                    || advanced.state() == newState) {
                throw new IllegalArgumentException("provisioning or unchanged lifecycle state");
            }
            if (!advanced.equals(roots.get(advanced.id()))) {
                throw new IllegalStateException("stored root differs");
            }
            FinancialGroup changed = new FinancialGroup(advanced.id(), newState, advanced.currentRevision());
            roots.put(changed.id(), changed);
            return changed;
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

    private final FinancialLedgerStore history = new FinancialLedgerStore() {
        @Override
        public Optional<ExpenseVersion> latestExpenseVersion(UUID groupId, UUID key) {
            call("history.latestExpenseVersion");
            requireLocked(groupId);
            return latest(groupId, key);
        }

        @Override
        public Optional<SettlementVersion> latestSettlementVersion(UUID groupId, UUID key) {
            call("history.latestSettlementVersion");
            requireLocked(groupId);
            return latestSettlement(groupId, key);
        }

        @Override
        public void append(FinancialGroup advanced, UUID actorId, FinancialChange change) {
            call("history.append");
            Objects.requireNonNull(actorId, "actorId");
            requireLocked(advanced.id());
            switch (change) {
                case MonetaryChange monetary -> appendMonetary(advanced, actorId, monetary);
                case LifecycleChange lifecycle -> appendLifecycle(advanced, actorId, lifecycle);
            }
        }
    };

    private void appendLifecycle(FinancialGroup advanced, UUID actorId, LifecycleChange change) {
        if (!change.groupId().equals(advanced.id()) || !change.revision().equals(advanced.currentRevision())
                || advanced.state() != change.newState()) {
            throw new IllegalArgumentException("change does not match the transitioned root");
        }
        if (!advanced.equals(roots.get(advanced.id()))) {
            throw new IllegalStateException("stored root differs from the recorded lifecycle state");
        }
        requireFreeRevision(change.groupId(), change.revision());
        lifecycleRecords.add(new LifecycleRecord(change.groupId(), change.revision(), change.newState(), actorId));
    }

    private void requireFreeRevision(UUID groupId, FinancialRevision revision) {
        if (changeRecords.stream().anyMatch(record -> record.groupId().equals(groupId) && record.revision().equals(revision))
                || lifecycleRecords.stream().anyMatch(record -> record.groupId().equals(groupId)
                    && record.revision().equals(revision))) {
            throw new IllegalStateException("revision already occupied");
        }
    }

    private void appendMonetary(FinancialGroup advanced, UUID actorId, MonetaryChange change) {
        if (advanced.state() == FinancialGroupState.PROVISIONING
                || !change.groupId().equals(advanced.id())
                || !change.revision().equals(advanced.currentRevision())
                || !advanced.equals(roots.get(advanced.id()))) {
            throw new IllegalArgumentException("change does not match the advanced root");
        }
        requireFreeRevision(change.groupId(), change.revision());
        switch (change) {
            case ExpenseChange(ExpenseVersion version, ChangeKind kind) -> {
                Optional<ExpenseVersion> latest = latest(version.groupId(), version.key());
                requireLifecycle(change, latest.map(ExpenseVersion::revision), latest.map(ExpenseVersion::deleted));
                versions.add(version);
                changeRecords.add(new ChangeRecord(version.groupId(), version.revision(), kind, actorId, version.key()));
            }
            case SettlementChange(SettlementVersion version, ChangeKind kind) -> {
                Optional<SettlementVersion> latest = latestSettlement(version.groupId(), version.key());
                requireLifecycle(change, latest.map(SettlementVersion::revision), latest.map(SettlementVersion::deleted));
                settlements.add(version);
                changeRecords.add(new ChangeRecord(version.groupId(), version.revision(), kind, actorId, version.key(), true));
            }
        }
    }

    private static void requireLifecycle(MonetaryChange change, Optional<FinancialRevision> latest,
            Optional<Boolean> deleted) {
        boolean follows = latest.isPresent() && !deleted.orElseThrow() && latest.get().compareTo(change.revision()) < 0;
        if (change.kind() == ChangeKind.CREATE ? latest.isPresent() : !follows) {
            throw new IllegalStateException("key lifecycle violated: " + change.kind() + " " + change.key());
        }
    }

    private final FinancialActorReader actorReader = new FinancialActorReader() {
        @Override
        public SnapshotRead<List<ActorReference>> currentActors(UUID groupId) {
            call("reads.currentActors");
            Objects.requireNonNull(groupId, "groupId");
            return resolve(groupId, RevisionBound.current(), snapshot -> actorsOf(groupId));
        }
    };

    private final BalanceReader balanceReader = (groupId, bound, callerId) -> {
        call("reads.balances");
        return resolve(groupId, bound, snapshot -> Objects.requireNonNull(balanceProjections.get(
            new BalanceKey(groupId, snapshot.revision(), callerId)), "Missing seeded balance projection"));
    };

    private final ExpenseReader expenseReader = new ExpenseReader() {
        @Override
        public SnapshotRead<ExpenseList> expenses(UUID groupId, RevisionBound bound, UUID callerId) {
            call("reads.expenses");
            Objects.requireNonNull(groupId, "groupId");
            Objects.requireNonNull(callerId, "callerId");
            return resolve(groupId, bound, snapshot -> {
                List<ExpenseSummary> items = new ArrayList<>();
                List<UUID> referenced = new ArrayList<>();
                for (ExpenseVersion version : effective(groupId, snapshot.revision())) {
                    ExpenseSummary summary = summary(version);
                    items.add(summary);
                    referenced.add(summary.payerId());
                    referenced.add(summary.change().actorId());
                }
                items.sort(Comparator.comparing((ExpenseSummary item) -> item.change().revision()).reversed());
                return new ExpenseList(items, ActorSets.select(actorsOf(groupId), referenced, callerId));
            });
        }

        @Override
        public SnapshotRead<Optional<ExpenseDetail>> expense(UUID groupId, UUID key, RevisionBound bound,
                UUID callerId) {
            call("reads.expense");
            Objects.requireNonNull(groupId, "groupId");
            Objects.requireNonNull(key, "key");
            Objects.requireNonNull(callerId, "callerId");
            return resolve(groupId, bound, snapshot -> effective(groupId, snapshot.revision()).stream()
                    .filter(version -> version.key().equals(key))
                    .findFirst()
                    .map(version -> {
                        ExpenseSummary summary = summary(version);
                        List<UUID> referenced = new ArrayList<>(List.of(summary.payerId(), summary.change().actorId()));
                        for (Allocation share : version.shares()) {
                            referenced.add(share.participantId());
                        }
                        return new ExpenseDetail(summary, version.shares(),
                                ActorSets.select(actorsOf(groupId), referenced, callerId));
                    }));
        }
    };

    private final SettlementReader settlementReader = new SettlementReader() {
        @Override
        public SnapshotRead<SettlementList> settlements(UUID groupId, RevisionBound bound, UUID callerId) {
            call("reads.settlements");
            return resolve(groupId, bound, snapshot -> settlementList(groupId, snapshot.revision(), callerId, Optional.empty()));
        }

        @Override
        public SnapshotRead<Optional<SettlementDetail>> settlement(UUID groupId, UUID key, RevisionBound bound, UUID callerId) {
            call("reads.settlement");
            return resolve(groupId, bound, snapshot -> {
                SettlementList list = settlementList(groupId, snapshot.revision(), callerId, Optional.of(key));
                return list.items().stream().findFirst().map(item -> new SettlementDetail(item, list.actors()));
            });
        }
    };

    private final JournalReader journalReader = new JournalReader() {
        @Override
        public SnapshotRead<Journal> journal(UUID groupId, RevisionBound bound) {
            call("reads.journal");
            Objects.requireNonNull(groupId, "groupId");
            return resolve(groupId, bound, snapshot ->
                    journalOf(groupId, snapshot.revision(), record -> true).requireCompleteAt(snapshot.revision()));
        }

        @Override
        public SnapshotRead<Journal> expenseHistory(UUID groupId, UUID key, RevisionBound bound) {
            call("reads.expenseHistory");
            Objects.requireNonNull(groupId, "groupId");
            Objects.requireNonNull(key, "key");
            return resolve(groupId, bound, snapshot -> journalOf(groupId, snapshot.revision(),
                record -> !record.settlement() && record.key().equals(key)));
        }

        @Override
        public SnapshotRead<Journal> settlementHistory(UUID groupId, UUID key, RevisionBound bound) {
            call("reads.settlementHistory");
            Objects.requireNonNull(groupId, "groupId");
            Objects.requireNonNull(key, "key");
            return resolve(groupId, bound, snapshot -> journalOf(groupId, snapshot.revision(),
                record -> record.settlement() && record.key().equals(key)));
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

    public FinancialLedgerStore history() {
        return history;
    }

    public FinancialActorReader actorReader() {
        return actorReader;
    }

    public BalanceReader balanceReader() {
        return balanceReader;
    }

    public ExpenseReader expenseReader() {
        return expenseReader;
    }

    public SettlementReader settlementReader() {
        return settlementReader;
    }

    public JournalReader journalReader() {
        return journalReader;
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

    /** Seed an explicit expected projection for the resolved coordinate and caller; no accounting fake. */
    public void seedBalances(UUID groupId, FinancialRevision revision, UUID callerId, Balances balances) {
        balanceProjections.put(new BalanceKey(groupId, revision, callerId), Objects.requireNonNull(balances));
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

    /** All committed lifecycle journal entries in append order. */
    public List<LifecycleRecord> lifecycleRecords() {
        return List.copyOf(lifecycleRecords);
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

    public List<SettlementVersion> settlements() {
        return List.copyOf(settlements);
    }

    public void seedSettlement(SettlementVersion version, ChangeKind kind, UUID actorId) {
        if (!roots.containsKey(version.groupId())) {
            throw new IllegalStateException("missing root");
        }
        settlements.add(new SettlementChange(version, kind).version());
        changeRecords.add(new ChangeRecord(version.groupId(), version.revision(), kind, actorId, version.key(), true));
    }

    private Optional<SettlementVersion> latestSettlement(UUID groupId, UUID key) {
        return settlements.stream().filter(version -> version.groupId().equals(groupId) && version.key().equals(key))
                .max(Comparator.comparing(SettlementVersion::revision));
    }

    /** Resolves like the adapter: a projection only for a ready root and a bound within its head. */
    private <T> SnapshotRead<T> resolve(UUID groupId, RevisionBound bound, Function<FinancialSnapshot, T> projection) {
        Objects.requireNonNull(bound, "bound");
        FinancialGroupLookup root = new FinancialGroupLookup(Optional.ofNullable(roots.get(groupId)));
        return new SnapshotRead<>(root, root.group()
                .filter(group -> group.state() != FinancialGroupState.PROVISIONING)
                .filter(group -> !bound.exceeds(group.currentRevision()))
                .map(group -> {
                    FinancialSnapshot snapshot = new FinancialSnapshot(group.id(),
                            bound.maximum().orElse(group.currentRevision()), group.state());
                    return new FinancialView<>(snapshot, projection.apply(snapshot));
                }));
    }

    /** Per key the version with the greatest revision at or before the given one, unless it is a removal. */
    private List<ExpenseVersion> effective(UUID groupId, FinancialRevision revision) {
        Map<UUID, ExpenseVersion> selected = new HashMap<>();
        for (ExpenseVersion version : versions) {
            if (version.groupId().equals(groupId) && version.revision().compareTo(revision) <= 0) {
                selected.merge(version.key(), version,
                        (left, right) -> left.revision().compareTo(right.revision()) >= 0 ? left : right);
            }
        }
        List<ExpenseVersion> effective = new ArrayList<>();
        for (ExpenseVersion version : selected.values()) {
            if (!version.deleted()) {
                effective.add(version);
            }
        }
        return effective;
    }

    /** The summary of a version with the provenance of its journal entry, recorded at {@link #RECORDED_AT}. */
    private ExpenseSummary summary(ExpenseVersion version) {
        ChangeRecord entry = changeRecords.stream()
                .filter(change -> change.groupId().equals(version.groupId())
                        && change.revision().equals(version.revision()))
                .findFirst()
                .orElseThrow(() -> new IllegalStateException("No journal entry for " + version.key()));
        return new ExpenseSummary(version.key(), new ChangeMetadata(entry.actorId(), entry.revision(), RECORDED_AT),
                version.payerId(), version.name(), version.description(), version.total(), version.splitStrategy(),
                version.shares().size());
    }

    private SettlementList settlementList(UUID groupId, FinancialRevision revision, UUID callerId, Optional<UUID> key) {
        Map<UUID, SettlementVersion> selected = new HashMap<>();
        for (SettlementVersion version : settlements) {
            if (version.groupId().equals(groupId) && version.revision().compareTo(revision) <= 0
                    && (key.isEmpty() || key.get().equals(version.key()))) {
                selected.merge(version.key(), version,
                    (left, right) -> left.revision().compareTo(right.revision()) >= 0 ? left : right);
            }
        }
        List<SettlementSummary> items = selected.values().stream().filter(version -> !version.deleted())
            .map(this::settlementSummary).sorted(Comparator.comparing((SettlementSummary item) -> item.change().revision()).reversed()).toList();
        List<UUID> referenced = items.stream().flatMap(item -> item.referencedActors().stream()).toList();
        return new SettlementList(items, ActorSets.select(actorsOf(groupId), referenced, callerId));
    }

    private SettlementSummary settlementSummary(SettlementVersion version) {
        ChangeRecord entry = changeRecords.stream().filter(record -> record.settlement()
            && record.groupId().equals(version.groupId()) && record.key().equals(version.key())
            && record.revision().equals(version.revision())).findFirst().orElseThrow();
        return new SettlementSummary(new SettlementPayload(version.key(), version.senderId(), version.recipientId(), version.amount()),
            new ChangeMetadata(entry.actorId(), entry.revision(), RECORDED_AT));
    }

    /** The group's entries at or before the revision, of one key if given, newest first, with exact payloads. */
    private Journal journalOf(UUID groupId, FinancialRevision revision, Predicate<ChangeRecord> restriction) {
        List<JournalEntry> entries = new ArrayList<>();
        for (ChangeRecord record : changeRecords) {
            if (record.groupId().equals(groupId) && record.revision().compareTo(revision) <= 0
                    && restriction.test(record)) {
                if (record.settlement()) {
                    SettlementVersion version = settlements.stream().filter(candidate -> candidate.groupId().equals(groupId)
                            && candidate.key().equals(record.key()) && candidate.revision().equals(record.revision()))
                            .findFirst().orElseThrow();
                    entries.add(new SettlementJournalEntry(new ChangeMetadata(record.actorId(), record.revision(), RECORDED_AT),
                        record.kind(), new SettlementPayload(version.key(), version.senderId(), version.recipientId(), version.amount())));
                    continue;
                }
                ExpenseVersion version = versions.stream()
                        .filter(candidate -> candidate.groupId().equals(groupId) && candidate.key().equals(record.key())
                                && candidate.revision().equals(record.revision()))
                        .findFirst()
                        .orElseThrow();
                entries.add(new ExpenseJournalEntry(
                        new ChangeMetadata(record.actorId(), record.revision(), RECORDED_AT), record.kind(),
                        new ExpenseJournalEntry.Payload(version.key(), version.name(), version.payerId(),
                                version.total())));
            }
        }
        entries.sort(Comparator.comparing((JournalEntry entry) -> entry.change().revision()).reversed());
        return new Journal(entries);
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

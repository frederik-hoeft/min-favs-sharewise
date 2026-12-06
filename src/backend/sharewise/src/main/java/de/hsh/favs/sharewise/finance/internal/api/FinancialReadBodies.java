package de.hsh.favs.sharewise.finance.internal.api;

import de.hsh.favs.sharewise.finance.internal.accounting.Allocation;
import de.hsh.favs.sharewise.finance.internal.accounting.Money;
import de.hsh.favs.sharewise.finance.internal.actor.MembershipState;
import de.hsh.favs.sharewise.finance.internal.group.FinancialGroupState;
import de.hsh.favs.sharewise.finance.internal.history.ChangeKind;
import de.hsh.favs.sharewise.finance.internal.history.SplitStrategy;
import de.hsh.favs.sharewise.finance.internal.query.ActorReference;
import de.hsh.favs.sharewise.finance.internal.query.BalancePosition;
import de.hsh.favs.sharewise.finance.internal.query.Balances;
import de.hsh.favs.sharewise.finance.internal.query.ChangeMetadata;
import de.hsh.favs.sharewise.finance.internal.query.ExpenseDetail;
import de.hsh.favs.sharewise.finance.internal.query.ExpenseJournalEntry;
import de.hsh.favs.sharewise.finance.internal.query.ExpenseList;
import de.hsh.favs.sharewise.finance.internal.query.ExpenseSummary;
import de.hsh.favs.sharewise.finance.internal.query.FinancialSnapshot;
import de.hsh.favs.sharewise.finance.internal.query.FinancialView;
import de.hsh.favs.sharewise.finance.internal.query.GroupJournalEntry;
import de.hsh.favs.sharewise.finance.internal.query.Journal;
import de.hsh.favs.sharewise.finance.internal.query.JournalEntry;
import de.hsh.favs.sharewise.finance.internal.query.SettlementDetail;
import de.hsh.favs.sharewise.finance.internal.query.SettlementJournalEntry;
import de.hsh.favs.sharewise.finance.internal.query.SettlementList;
import de.hsh.favs.sharewise.finance.internal.query.SettlementPayload;
import de.hsh.favs.sharewise.finance.internal.query.SettlementSummary;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.UUID;

/**
 * The wire bodies of the Finance read routes, named after the DTOs of the P4 and P5 read contracts:
 * {@code ActorList}, entity list/detail DTOs, {@code BalanceView} and {@code JournalView}. Each envelope
 * carries the snapshot's fields ({@code groupId}, {@code revision}, {@code state}) at its top level.
 *
 * <p>Revisions are canonical 16-digit tokens, constituent amounts JSON integers, aggregate Money decimal strings, enum values lowercase, and
 * {@code createdAt} an ISO 8601 instant in UTC with the {@code Z} designator. An absent description
 * is sent as JSON {@code null}. A journal entry has its change metadata at entry level and exactly one
 * payload, selected by its {@code subject}.
 */
final class FinancialReadBodies {

    private FinancialReadBodies() {
    }

    record ActorListDto(UUID groupId, String revision, String state, List<ActorRefDto> items) {

        static ActorListDto of(FinancialView<List<ActorReference>> view) {
            FinancialSnapshot snapshot = view.snapshot();
            return new ActorListDto(snapshot.groupId(), token(snapshot), stateName(snapshot.state()),
                actorRefs(view.projection()));
        }
    }

    record BalanceViewDto(UUID groupId, String revision, String state, MoneyDto totalExpenses, MoneyDto remaining,
            List<BalancePositionDto> items) {

        static BalanceViewDto of(FinancialView<Balances> view) {
            FinancialSnapshot snapshot = view.snapshot();
            Balances balances = view.projection();
            return new BalanceViewDto(snapshot.groupId(), token(snapshot), stateName(snapshot.state()),
                MoneyDto.of(balances.totalExpenses()), MoneyDto.of(balances.remaining()),
                balances.items().stream().map(BalancePositionDto::of).toList());
        }
    }

    record MoneyDto(String amountMinor) {

        static MoneyDto of(Money money) {
            return new MoneyDto(money.value().toString());
        }
    }

    record BalancePositionDto(UUID userId, String status, MoneyDto balance) {

        static BalancePositionDto of(BalancePosition position) {
            return new BalancePositionDto(position.actor().userId(), statusName(position.actor().status()),
                MoneyDto.of(position.balance()));
        }
    }

    record ExpenseListDto(UUID groupId, String revision, String state, List<ExpenseSummaryDto> items,
            List<ActorRefDto> actors) {

        static ExpenseListDto of(FinancialView<ExpenseList> view) {
            FinancialSnapshot snapshot = view.snapshot();
            ExpenseList list = view.projection();
            return new ExpenseListDto(snapshot.groupId(), token(snapshot), stateName(snapshot.state()),
                list.items().stream().map(ExpenseSummaryDto::of).toList(), actorRefs(list.actors()));
        }
    }

    record ExpenseDetailDto(UUID groupId, String revision, String state, ExpenseDto expense,
            List<ActorRefDto> actors) {

        static ExpenseDetailDto of(FinancialView<ExpenseDetail> view) {
            FinancialSnapshot snapshot = view.snapshot();
            ExpenseDetail detail = view.projection();
            return new ExpenseDetailDto(snapshot.groupId(), token(snapshot), stateName(snapshot.state()),
                ExpenseDto.of(detail), actorRefs(detail.actors()));
        }
    }

    record SettlementListDto(UUID groupId, String revision, String state, List<SettlementDto> items,
            List<ActorRefDto> actors) {
        static SettlementListDto of(FinancialView<SettlementList> view) {
            FinancialSnapshot snapshot = view.snapshot();
            SettlementList list = view.projection();
            return new SettlementListDto(snapshot.groupId(), token(snapshot), stateName(snapshot.state()),
                list.items().stream().map(SettlementDto::of).toList(), actorRefs(list.actors()));
        }
    }

    record SettlementDetailDto(UUID groupId, String revision, String state, SettlementDto settlement,
            List<ActorRefDto> actors) {
        static SettlementDetailDto of(FinancialView<SettlementDetail> view) {
            FinancialSnapshot snapshot = view.snapshot();
            SettlementDetail detail = view.projection();
            return new SettlementDetailDto(snapshot.groupId(), token(snapshot), stateName(snapshot.state()),
                SettlementDto.of(detail.settlement()), actorRefs(detail.actors()));
        }
    }

    record SettlementDto(UUID key, UUID senderId, UUID recipientId, int amountMinor, ChangeMetadataDto change) {
        static SettlementDto of(SettlementSummary summary) {
            SettlementPayload payload = summary.settlement();
            return new SettlementDto(payload.key(), payload.senderId(), payload.recipientId(), payload.amount().value(),
                ChangeMetadataDto.of(summary.change()));
        }
    }

    record JournalViewDto(UUID groupId, String revision, String state, List<JournalEntryDto> items) {

        static JournalViewDto of(FinancialView<Journal> view) {
            FinancialSnapshot snapshot = view.snapshot();
            return new JournalViewDto(snapshot.groupId(), token(snapshot), stateName(snapshot.state()),
                view.projection().entries().stream().map(JournalEntryDto::of).toList());
        }
    }

    record ActorRefDto(UUID userId, String status) {

        static ActorRefDto of(ActorReference actor) {
            return new ActorRefDto(actor.userId(), statusName(actor.status()));
        }
    }

    record ChangeMetadataDto(UUID actorId, String revision, String createdAt) {

        static ChangeMetadataDto of(ChangeMetadata change) {
            return new ChangeMetadataDto(change.actorId(), FinancialRevisionCodec.encode(change.revision()),
                DateTimeFormatter.ISO_INSTANT.format(change.createdAt()));
        }
    }

    /** An effective expense version in a list: its fields without the shares. */
    record ExpenseSummaryDto(UUID key, ChangeMetadataDto change, UUID payerId, String name, String description,
            int totalAmountMinor, String splitStrategy, int participantCount) {

        static ExpenseSummaryDto of(ExpenseSummary expense) {
            return new ExpenseSummaryDto(expense.key(), ChangeMetadataDto.of(expense.change()), expense.payerId(),
                expense.name(), expense.description(), expense.total().value(), strategyName(expense.splitStrategy()),
                expense.participantCount());
        }
    }

    /** The detail's expense: the summary's fields and every stored share. */
    record ExpenseDto(UUID key, ChangeMetadataDto change, UUID payerId, String name, String description,
            int totalAmountMinor, String splitStrategy, int participantCount, List<AllocationDto> allocations) {

        static ExpenseDto of(ExpenseDetail detail) {
            ExpenseSummaryDto summary = ExpenseSummaryDto.of(detail.expense());
            return new ExpenseDto(summary.key(), summary.change(), summary.payerId(), summary.name(),
                summary.description(), summary.totalAmountMinor(), summary.splitStrategy(),
                summary.participantCount(), detail.shares().stream().map(AllocationDto::of).toList());
        }
    }

    record AllocationDto(UUID participantId, int amountMinor) {

        static AllocationDto of(Allocation share) {
            return new AllocationDto(share.participantId(), share.amount().value());
        }
    }

    /** A journal entry; the variants mirror the sealed {@link JournalEntry}, one per subject. */
    sealed interface JournalEntryDto {

        static JournalEntryDto of(JournalEntry entry) {
            return switch (entry) {
                case ExpenseJournalEntry expense -> ExpenseEntryDto.of(expense);
                case SettlementJournalEntry settlement -> SettlementEntryDto.of(settlement);
                case GroupJournalEntry group -> GroupEntryDto.of(group);
            };
        }
    }

    record ExpenseEntryDto(UUID actorId, String revision, String createdAt, String subject, String kind,
            ExpensePayloadDto expense) implements JournalEntryDto {

        static ExpenseEntryDto of(ExpenseJournalEntry entry) {
            ChangeMetadataDto change = ChangeMetadataDto.of(entry.change());
            ExpenseJournalEntry.Payload version = entry.expense();
            return new ExpenseEntryDto(change.actorId(), change.revision(), change.createdAt(), "expense",
                kindName(entry.kind()), new ExpensePayloadDto(version.key(), version.name(), version.payerId(),
                    version.total().value()));
        }
    }

    record ExpensePayloadDto(UUID key, String name, UUID payerId, int totalAmountMinor) {
    }

    record SettlementEntryDto(UUID actorId, String revision, String createdAt, String subject, String kind,
            SettlementPayloadDto settlement) implements JournalEntryDto {

        static SettlementEntryDto of(SettlementJournalEntry entry) {
            ChangeMetadataDto change = ChangeMetadataDto.of(entry.change());
            SettlementPayload version = entry.settlement();
            return new SettlementEntryDto(change.actorId(), change.revision(), change.createdAt(), "settlement",
                kindName(entry.kind()), new SettlementPayloadDto(version.key(), version.senderId(), version.recipientId(),
                    version.amount().value()));
        }
    }

    record SettlementPayloadDto(UUID key, UUID senderId, UUID recipientId, int amountMinor) {
    }

    /** A lifecycle transition; its kind is always {@code update}. */
    record GroupEntryDto(UUID actorId, String revision, String createdAt, String subject, String kind,
            String newState) implements JournalEntryDto {

        static GroupEntryDto of(GroupJournalEntry entry) {
            ChangeMetadataDto change = ChangeMetadataDto.of(entry.change());
            return new GroupEntryDto(change.actorId(), change.revision(), change.createdAt(), "group", "update",
                stateName(entry.newState()));
        }
    }

    private static String token(FinancialSnapshot snapshot) {
        return FinancialRevisionCodec.encode(snapshot.revision());
    }

    private static List<ActorRefDto> actorRefs(List<ActorReference> actors) {
        return actors.stream().map(ActorRefDto::of).toList();
    }

    private static String statusName(MembershipState status) {
        return switch (status) {
            case ACTIVE -> "active";
            case REMOVED -> "inactive";
        };
    }

    private static String stateName(FinancialGroupState state) {
        return switch (state) {
            case OPEN -> "open";
            case CLOSED -> "closed";
            case ARCHIVED -> "archived";
            // Snapshots and lifecycle entries are never provisioning; their types reject it.
            case PROVISIONING -> throw new IllegalStateException("Provisioning is not a financial state");
        };
    }

    private static String strategyName(SplitStrategy strategy) {
        return switch (strategy) {
            case EQUAL -> "equal";
            case FIXED -> "fixed";
        };
    }

    private static String kindName(ChangeKind kind) {
        return switch (kind) {
            case CREATE -> "create";
            case UPDATE -> "update";
            case DELETE -> "delete";
        };
    }
}

import type { FinancialState } from './FinancialState.ts';
import type { ChangeMetadata } from './ChangeMetadata.ts';
import type { ExpenseSummary } from './ExpenseSummary.ts';
import type { Settlement } from './Settlement.ts';

export type EntityChangeKind = 'create' | 'update' | 'delete';
export type ExpenseJournalPayload = Pick<ExpenseSummary, 'key' | 'name' | 'payerId' | 'total'>;
export type SettlementJournalPayload = Pick<Settlement, 'key' | 'senderId' | 'recipientId' | 'amount'>;
export type JournalEntry = ChangeMetadata & (
    { readonly subject: 'expense'; readonly kind: EntityChangeKind; readonly expense: ExpenseJournalPayload } |
    { readonly subject: 'settlement'; readonly kind: EntityChangeKind; readonly settlement: SettlementJournalPayload } |
    { readonly subject: 'group'; readonly kind: 'update'; readonly newState: FinancialState });

export type EntityHistorySelection = { readonly subject: 'expense' | 'settlement'; readonly key: string };

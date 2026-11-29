import type { FinancialState } from './FinancialState.ts';
import type { FinancialRevision } from '../identifiers.ts';

export type JournalEntry = { readonly revision: FinancialRevision; readonly actorId: string; readonly createdAt: string } & (
    { readonly subject: 'expense'; readonly kind: 'create' | 'update' | 'delete'; readonly expenseKey: string; readonly expenseName: string } |
    { readonly subject: 'group'; readonly kind: 'update'; readonly newState: FinancialState });

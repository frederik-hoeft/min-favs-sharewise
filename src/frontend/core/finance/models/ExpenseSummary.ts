import type { SplitConfiguration } from './SplitConfiguration.ts';
import type { FinancialRevision } from '../identifiers.ts';
import type { ExpenseAmount } from '../expense-amount.ts';

export interface ExpenseSummary {
    readonly key: string;
    readonly revision: FinancialRevision;
    readonly payerId: string;
    readonly name: string;
    readonly description: string | null;
    readonly total: ExpenseAmount;
    readonly splitStrategy: SplitConfiguration['strategy'];
    readonly participantCount: number;
}

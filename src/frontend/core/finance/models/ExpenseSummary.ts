import type { SplitConfiguration } from './SplitConfiguration.ts';
import type { VersionedFinancialEntity } from './ChangeMetadata.ts';
import type { ExpenseAmount } from '../expense-amount.ts';

export interface ExpenseSummary extends VersionedFinancialEntity {
    readonly payerId: string;
    readonly name: string;
    readonly description: string | null;
    readonly total: ExpenseAmount;
    readonly splitStrategy: SplitConfiguration['strategy'];
    readonly participantCount: number;
}

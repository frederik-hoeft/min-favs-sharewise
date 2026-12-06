import type { ExpenseAmount } from '../expense-amount.ts';

export interface Allocation {
    readonly participantId: string;
    readonly amount: ExpenseAmount;
}

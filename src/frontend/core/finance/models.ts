import type { FinancialRevision } from './identifiers.ts';
import type { Money } from './money.ts';
import type { Allocation, SplitConfiguration } from './splitting.ts';

export type FinancialState = 'open' | 'closed' | 'archived';
export type ActorStatus = 'active' | 'inactive';
export interface FinancialReadContext {
    readonly groupId: string;
    readonly maxRevision?: FinancialRevision;
}
export interface Snapshot {
    readonly groupId: string;
    readonly revision: FinancialRevision;
    readonly state: FinancialState;
}
export interface ActorRef {
    readonly userId: string;
    readonly status: ActorStatus;
}
export interface ActorList extends Snapshot { readonly items: readonly ActorRef[] }
export interface ExpenseSummary {
    readonly key: string;
    readonly revision: FinancialRevision;
    readonly payerId: string;
    readonly name: string;
    readonly description: string | null;
    readonly total: Money;
    readonly splitStrategy: SplitConfiguration['strategy'];
    readonly participantCount: number;
}
export interface ExpenseList extends Snapshot {
    readonly items: readonly ExpenseSummary[];
    readonly actors: readonly ActorRef[];
}
export interface ExpenseDetail extends Snapshot {
    readonly expense: ExpenseSummary & { readonly allocations: readonly Allocation[] };
    readonly actors: readonly ActorRef[];
}
export type ExpenseInput = {
    readonly name: string;
    readonly description: string | null;
    readonly total: Money;
    readonly participantIds: readonly string[];
    readonly split: SplitConfiguration;
};
export type CorrectExpenseInput = ExpenseInput & { readonly expectedRevision: FinancialRevision };
export interface ExpenseMutationResult {
    readonly groupId: string;
    readonly key: string;
    readonly revision: FinancialRevision;
}
export interface BalanceView extends Snapshot {
    readonly totalExpenses: Money;
    readonly remaining: Money;
    readonly items: readonly (ActorRef & { readonly balance: Money })[];
}
export type JournalEntry = { readonly revision: FinancialRevision; readonly actorId: string; readonly createdAt: string } & (
    { readonly subject: 'expense'; readonly kind: 'create' | 'update' | 'delete'; readonly expenseKey: string; readonly expenseName: string } |
    { readonly subject: 'group'; readonly kind: 'update'; readonly newState: FinancialState });
export interface JournalView extends Snapshot { readonly items: readonly JournalEntry[] }

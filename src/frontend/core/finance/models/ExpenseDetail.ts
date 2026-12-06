import type { Snapshot } from './Snapshot.ts';
import type { ActorRef } from './ActorRef.ts';
import type { ExpenseSummary } from './ExpenseSummary.ts';
import type { Allocation } from './Allocation.ts';

export interface ExpenseDetail extends Snapshot {
    readonly expense: ExpenseSummary & { readonly allocations: readonly Allocation[] };
    readonly actors: readonly ActorRef[];
}
